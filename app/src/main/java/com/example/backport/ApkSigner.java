package com.example.backport;

import android.content.Context;
import android.os.Build;

import com.android.apksig.ApkSigner.Builder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Creates a per-device signing identity and signs rebuilt APKs with it. */
public final class ApkSigner {
    private static final String KEY_FILE = "backport-signing-key.pk8";
    private static final String CERT_FILE = "backport-signing-cert.der";
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Object LOCK = new Object();

    private ApkSigner() {
    }

    public static void sign(Context context, File unsignedApk, File signedApk)
            throws Exception {
        SigningIdentity identity = SigningIdentity.loadOrCreate(context);
        List<X509Certificate> certificates = Collections.singletonList(identity.certificate);
        com.android.apksig.ApkSigner.SignerConfig signerConfig =
                new com.android.apksig.ApkSigner.SignerConfig.Builder(
                        "Backport", identity.privateKey, certificates).build();

        com.android.apksig.ApkSigner signer = new Builder(
                Collections.singletonList(signerConfig))
                .setInputApk(unsignedApk)
                .setOutputApk(signedApk)
                .setMinSdkVersion(Build.VERSION_CODES.JELLY_BEAN_MR2)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(false)
                .setV4SigningEnabled(false)
                .setOtherSignersSignaturesPreserved(false)
                .build();
        signer.sign();
    }

    private static final class SigningIdentity {
        final PrivateKey privateKey;
        final X509Certificate certificate;

        SigningIdentity(PrivateKey privateKey, X509Certificate certificate) {
            this.privateKey = privateKey;
            this.certificate = certificate;
        }

        static SigningIdentity loadOrCreate(Context context) throws Exception {
            synchronized (LOCK) {
                File directory = context.getFilesDir();
                File keyFile = new File(directory, KEY_FILE);
                File certFile = new File(directory, CERT_FILE);
                if (keyFile.isFile() && certFile.isFile()) {
                    try {
                        return load(keyFile, certFile);
                    } catch (GeneralSecurityException ignored) {
                        // A partial/corrupt old identity should not make the app
                        // unusable. Generate a fresh identity instead.
                    }
                }

                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048, new SecureRandom());
                KeyPair pair = generator.generateKeyPair();
                byte[] certificateBytes = SelfSignedCertificate.create(pair);
                writeAtomically(keyFile, pair.getPrivate().getEncoded());
                writeAtomically(certFile, certificateBytes);
                X509Certificate certificate = parseCertificate(certificateBytes);
                return new SigningIdentity(pair.getPrivate(), certificate);
            }
        }

        private static SigningIdentity load(File keyFile, File certFile)
                throws GeneralSecurityException, IOException {
            byte[] keyBytes = readAll(keyFile);
            byte[] certBytes = readAll(certFile);
            KeyFactory keyFactory = KeyFactory.getInstance("RSA");
            PrivateKey privateKey = keyFactory.generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
            return new SigningIdentity(privateKey, parseCertificate(certBytes));
        }

        private static X509Certificate parseCertificate(byte[] bytes)
                throws GeneralSecurityException {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            return (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(bytes));
        }

        private static byte[] readAll(File file) throws IOException {
            try (InputStream input = new FileInputStream(file);
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                return output.toByteArray();
            }
        }

        private static void writeAtomically(File destination, byte[] bytes) throws IOException {
            File temporary = new File(destination.getPath() + ".new");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
                output.flush();
            }
            if (destination.exists() && !destination.delete()) {
                throw new IOException("Could not replace signing identity");
            }
            if (!temporary.renameTo(destination)) {
                throw new IOException("Could not save signing identity");
            }
        }
    }

    /** Minimal DER X.509 certificate encoder; avoids shipping a certificate library. */
    private static final class SelfSignedCertificate {
        private static final byte[] SHA256_WITH_RSA =
                algorithmIdentifier(new int[]{1, 2, 840, 113549, 1, 1, 11});
        private static final byte[] RSA_ENCRYPTION =
                algorithmIdentifier(new int[]{1, 2, 840, 113549, 1, 1, 1});

        private SelfSignedCertificate() {
        }

        static byte[] create(KeyPair keyPair) throws GeneralSecurityException {
            RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
            SecureRandom random = new SecureRandom();
            BigInteger serial = new BigInteger(64, random).abs();
            if (serial.signum() == 0) {
                serial = BigInteger.ONE;
            }

            Date notBefore = new Date(System.currentTimeMillis() - 24L * 60L * 60L * 1000L);
            Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            calendar.setTime(new Date());
            calendar.add(Calendar.YEAR, 30);
            Date notAfter = calendar.getTime();

            byte[] name = distinguishedName("Backport");
            byte[] rsaPublicKey = sequence(
                    integer(publicKey.getModulus()),
                    integer(publicKey.getPublicExponent()));
            byte[] publicKeyInfo = sequence(
                    RSA_ENCRYPTION,
                    bitString(rsaPublicKey));
            byte[] validity = sequence(
                    generalizedTime(notBefore),
                    generalizedTime(notAfter));
            byte[] tbsCertificate = sequence(
                    explicit(0, integer(BigInteger.valueOf(2))),
                    integer(serial),
                    SHA256_WITH_RSA,
                    name,
                    validity,
                    name,
                    publicKeyInfo);

            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initSign(keyPair.getPrivate());
            signature.update(tbsCertificate);
            return sequence(
                    tbsCertificate,
                    SHA256_WITH_RSA,
                    bitString(signature.sign()));
        }

        private static byte[] distinguishedName(String commonName) {
            byte[] commonNameAttribute = sequence(
                    objectIdentifier(new int[]{2, 5, 4, 3}),
                    tagged(0x0c, commonName.getBytes(UTF_8)));
            return sequence(set(commonNameAttribute));
        }

        private static byte[] generalizedTime(Date date) {
            SimpleDateFormat format = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            return tagged(0x18, format.format(date).getBytes(ASCII));
        }

        private static byte[] algorithmIdentifier(int[] oid) {
            return sequence(objectIdentifier(oid), tagged(0x05, new byte[0]));
        }

        private static byte[] objectIdentifier(int[] parts) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            output.write(parts[0] * 40 + parts[1]);
            for (int i = 2; i < parts.length; i++) {
                int value = parts[i];
                int stackSize = 1;
                int temporary = value;
                while ((temporary >>>= 7) != 0) {
                    stackSize++;
                }
                byte[] stack = new byte[stackSize];
                for (int j = stackSize - 1; j >= 0; j--) {
                    stack[j] = (byte) (value & 0x7f);
                    if (j != stackSize - 1) {
                        stack[j] |= 0x80;
                    }
                    value >>>= 7;
                }
                output.write(stack, 0, stack.length);
            }
            return tagged(0x06, output.toByteArray());
        }

        private static byte[] integer(BigInteger value) {
            return tagged(0x02, value.toByteArray());
        }

        private static byte[] sequence(byte[]... values) {
            return constructed(0x30, values);
        }

        private static byte[] set(byte[] value) {
            return tagged(0x31, value);
        }

        private static byte[] explicit(int tagNumber, byte[] value) {
            return tagged(0xa0 | tagNumber, value);
        }

        private static byte[] bitString(byte[] value) {
            byte[] content = new byte[value.length + 1];
            System.arraycopy(value, 0, content, 1, value.length);
            return tagged(0x03, content);
        }

        private static byte[] constructed(int tag, byte[]... values) {
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            for (byte[] value : values) {
                content.write(value, 0, value.length);
            }
            return tagged(tag, content.toByteArray());
        }

        private static byte[] tagged(int tag, byte[] content) {
            ByteArrayOutputStream output = new ByteArrayOutputStream(content.length + 8);
            output.write(tag);
            writeLength(output, content.length);
            output.write(content, 0, content.length);
            return output.toByteArray();
        }

        private static void writeLength(ByteArrayOutputStream output, int length) {
            if (length < 128) {
                output.write(length);
                return;
            }
            int bytes = 0;
            int value = length;
            while (value != 0) {
                bytes++;
                value >>>= 8;
            }
            output.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) {
                output.write((length >>> (8 * i)) & 0xff);
            }
        }

        private static final Charset UTF_8 = Charset.forName("UTF-8");
    }
}
