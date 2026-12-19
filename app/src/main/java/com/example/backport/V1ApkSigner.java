package com.example.backport;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Writes the old JAR/APK v1 signature without apksig's desktop-only PKCS#7
 * encoder. Android does not expose the sun.security PKCS#7 classes used by some
 * apksig versions, so this small encoder produces the standards-based detached
 * CMS block directly using Android's normal RSA and certificate APIs.
 */
final class V1ApkSigner {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final String META_INF = "META-INF/";
    private static final String SIGNER_NAME = "BACKPORT";

    private V1ApkSigner() {
    }

    static void sign(File inputApk, File outputApk, PrivateKey privateKey,
                     X509Certificate certificate, int minSdkVersion) throws Exception {
        String digestAlgorithm = minSdkVersion < 18 ? "SHA-1" : "SHA-256";
        String digestHeader = minSdkVersion < 18 ? "SHA1-Digest" : "SHA-256-Digest";
        List<EntryDigest> digests = new ArrayList<EntryDigest>();
        boolean foundManifest = false;
        byte[] buffer = new byte[BUFFER_SIZE];

        try (ZipFile zip = new ZipFile(inputApk);
             FileOutputStream fileOutput = new FileOutputStream(outputApk);
             CountingOutputStream countedOutput = new CountingOutputStream(fileOutput);
             ZipOutputStream output = new ZipOutputStream(countedOutput)) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (isOldSignature(name)) {
                    continue;
                }
                validateEntryName(name);
                if ("AndroidManifest.xml".equals(name)) {
                    foundManifest = true;
                }

                ZipEntry replacement = new ZipEntry(name);
                if (entry.getComment() != null) {
                    replacement.setComment(entry.getComment());
                }
                if (entry.getTime() >= 0) {
                    replacement.setTime(entry.getTime());
                }
                byte[] originalExtra = entry.getExtra();
                if (originalExtra != null) {
                    replacement.setExtra(originalExtra);
                }
                boolean directory = entry.isDirectory() || name.endsWith("/");
                if (directory) {
                    output.putNextEntry(replacement);
                    output.closeEntry();
                    continue;
                }

                MessageDigest digest = MessageDigest.getInstance(digestAlgorithm);
                if (entry.getMethod() == ZipEntry.STORED
                        && entry.getSize() >= 0 && entry.getCrc() >= 0) {
                    replacement.setMethod(ZipEntry.STORED);
                    replacement.setSize(entry.getSize());
                    replacement.setCompressedSize(entry.getCompressedSize() >= 0
                            ? entry.getCompressedSize() : entry.getSize());
                    replacement.setCrc(entry.getCrc());
                    replacement.setExtra(alignmentExtra(countedOutput.getCount(), name,
                            originalExtra));
                } else {
                    replacement.setMethod(ZipEntry.DEFLATED);
                }
                output.putNextEntry(replacement);
                try (InputStream input = zip.getInputStream(entry)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        digest.update(buffer, 0, read);
                        output.write(buffer, 0, read);
                    }
                }
                output.closeEntry();
                digests.add(new EntryDigest(name, digest.digest()));
            }

            if (!foundManifest) {
                throw new IOException("APK has no AndroidManifest.xml");
            }

            byte[] manifest = makeManifest(digests, digestHeader);
            byte[] signatureFile = makeSignatureFile(manifest, digests, digestAlgorithm,
                    digestHeader);
            byte[] signatureBlock = makeSignatureBlock(signatureFile, privateKey, certificate,
                    minSdkVersion);
            writeEntry(output, META_INF + "MANIFEST.MF", manifest);
            writeEntry(output, META_INF + SIGNER_NAME + ".SF", signatureFile);
            writeEntry(output, META_INF + SIGNER_NAME + ".RSA", signatureBlock);
        } catch (IOException e) {
            deleteOutput(outputApk);
            throw e;
        }
    }

    private static byte[] makeManifest(List<EntryDigest> entries, String digestHeader)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        header(output, "Manifest-Version", "1.0");
        header(output, "Created-By", "Backport");
        output.write('\r');
        output.write('\n');
        for (EntryDigest entry : entries) {
            header(output, "Name", entry.name);
            header(output, digestHeader, base64(entry.digest));
            output.write('\r');
            output.write('\n');
        }
        return output.toByteArray();
    }

    private static byte[] makeSignatureFile(byte[] manifest, List<EntryDigest> entries,
                                             String digestAlgorithm, String digestHeader)
            throws Exception {
        int mainSectionEnd = findMainSectionEnd(manifest);
        byte[] mainSection = Arrays.copyOf(manifest, mainSectionEnd);
        String digestName = "SHA-256".equals(digestAlgorithm)
                ? "SHA-256-Digest" : "SHA1-Digest";
        String mainDigestName = "SHA-256".equals(digestAlgorithm)
                ? "SHA-256-Digest-Manifest-Main-Attributes"
                : "SHA1-Digest-Manifest-Main-Attributes";

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        header(output, "Signature-Version", "1.0");
        header(output, "Created-By", "Backport");
        header(output, "X-Android-APK-Signed", "2");
        header(output, digestName + "-Manifest", base64(digest(digestAlgorithm, manifest)));
        header(output, mainDigestName, base64(digest(digestAlgorithm, mainSection)));
        output.write('\r');
        output.write('\n');

        for (EntryDigest entry : entries) {
            byte[] section = makeManifestSection(entry, digestHeader);
            header(output, "Name", entry.name);
            header(output, digestHeader, base64(digest(digestAlgorithm, section)));
            output.write('\r');
            output.write('\n');
        }
        return output.toByteArray();
    }

    private static byte[] makeManifestSection(EntryDigest entry, String digestHeader)
            throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        header(output, "Name", entry.name);
        header(output, digestHeader, base64(entry.digest));
        output.write('\r');
        output.write('\n');
        return output.toByteArray();
    }

    private static byte[] makeSignatureBlock(byte[] signatureFile, PrivateKey privateKey,
                                              X509Certificate certificate, int minSdkVersion)
            throws Exception {
        String digestAlgorithm = minSdkVersion < 18 ? "SHA-1" : "SHA-256";
        String signatureAlgorithm = minSdkVersion < 18 ? "SHA1withRSA" : "SHA256withRSA";
        String digestOid = minSdkVersion < 18
                ? "1.3.14.3.2.26" : "2.16.840.1.101.3.4.2.1";

        Signature signature = Signature.getInstance(signatureAlgorithm);
        signature.initSign(privateKey);
        signature.update(signatureFile);
        byte[] signatureBytes = signature.sign();

        byte[] certificateBytes;
        byte[] issuer;
        try {
            certificateBytes = certificate.getEncoded();
            issuer = certificate.getIssuerX500Principal().getEncoded();
        } catch (CertificateEncodingException e) {
            throw new IOException("Could not encode signing certificate", e);
        }

        // PKCS#7/CMS SignedData with a detached data content and one
        // IssuerAndSerialNumber signer. This is the format Android's v1
        // verifier and jarsigner use for META-INF/*.RSA blocks.
        byte[] signerInfo = sequence(
                integer(BigInteger.ONE),
                sequence(issuer, integer(certificate.getSerialNumber())),
                algorithmIdentifier(digestOid),
                algorithmIdentifier("1.2.840.113549.1.1.1"),
                octetString(signatureBytes));
        byte[] signedData = sequence(
                integer(BigInteger.ONE),
                set(algorithmIdentifier(digestOid)),
                sequence(objectIdentifier("1.2.840.113549.1.7.1")),
                explicit(0, certificateBytes),
                set(signerInfo));
        return sequence(
                objectIdentifier("1.2.840.113549.1.7.2"),
                explicit(0, signedData));
    }

    private static byte[] digest(String algorithm, byte[] bytes) throws Exception {
        return MessageDigest.getInstance(algorithm).digest(bytes);
    }

    private static int findMainSectionEnd(byte[] manifest) throws IOException {
        for (int i = 0; i + 3 < manifest.length; i++) {
            if (manifest[i] == '\r' && manifest[i + 1] == '\n'
                    && manifest[i + 2] == '\r' && manifest[i + 3] == '\n') {
                return i + 4;
            }
        }
        throw new IOException("Malformed generated manifest");
    }

    private static void header(ByteArrayOutputStream output, String name, String value)
            throws IOException {
        byte[] bytes = (name + ": " + value).getBytes(UTF_8);
        int offset = 0;
        boolean firstLine = true;
        while (offset < bytes.length) {
            if (!firstLine) {
                output.write(' ');
            }
            // A manifest line is at most 72 bytes including CRLF. Continuation
            // lines spend one byte on their leading space.
            int limit = 70;
            int length = Math.min(limit, bytes.length - offset);
            // Do not split a UTF-8 continuation byte between manifest lines.
            while (length > 0 && offset + length < bytes.length
                    && (bytes[offset + length] & 0xc0) == 0x80) {
                length--;
            }
            if (length == 0) {
                throw new IOException("Could not wrap manifest header");
            }
            output.write(bytes, offset, length);
            output.write('\r');
            output.write('\n');
            offset += length;
            firstLine = false;
        }
    }

    private static String base64(byte[] bytes) {
        final char[] alphabet =
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder result = new StringBuilder((bytes.length + 2) / 3 * 4);
        for (int i = 0; i < bytes.length; i += 3) {
            int first = bytes[i] & 0xff;
            int second = i + 1 < bytes.length ? bytes[i + 1] & 0xff : 0;
            int third = i + 2 < bytes.length ? bytes[i + 2] & 0xff : 0;
            result.append(alphabet[first >>> 2]);
            result.append(alphabet[((first & 3) << 4) | (second >>> 4)]);
            result.append(i + 1 < bytes.length
                    ? alphabet[((second & 15) << 2) | (third >>> 6)] : '=');
            result.append(i + 2 < bytes.length ? alphabet[third & 63] : '=');
        }
        return result.toString();
    }

    private static boolean isOldSignature(String name) {
        String upper = name.toUpperCase(Locale.US);
        if (!upper.startsWith(META_INF)) {
            return false;
        }
        return upper.endsWith(".MF")
                || upper.endsWith(".SF")
                || upper.endsWith(".RSA")
                || upper.endsWith(".DSA")
                || upper.endsWith(".EC")
                || upper.endsWith(".SIG");
    }

    private static void validateEntryName(String name) throws IOException {
        for (int i = 0; i < name.length(); i++) {
            char character = name.charAt(i);
            if (character == '\r' || character == '\n' || character == 0) {
                throw new IOException("Unsupported character in ZIP entry name");
            }
        }
    }

    private static void writeEntry(ZipOutputStream output, String name, byte[] bytes)
            throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.DEFLATED);
        output.putNextEntry(entry);
        output.write(bytes);
        output.closeEntry();
    }

    /** Adds a valid ZIP padding field so uncompressed APK entries stay 4-byte aligned. */
    private static byte[] alignmentExtra(long localHeaderOffset, String name,
                                         byte[] originalExtra) {
        int nameLength = name.getBytes(UTF_8).length;
        int originalLength = originalExtra == null ? 0 : originalExtra.length;
        int remainder = (int) ((localHeaderOffset + 30L + nameLength + originalLength) & 3L);
        int dataLength = (4 - remainder) & 3;
        if (dataLength == 0) {
            return originalExtra;
        }
        byte[] extra = new byte[originalLength + 4 + dataLength];
        if (originalLength > 0) {
            System.arraycopy(originalExtra, 0, extra, 0, originalLength);
        }
        int offset = originalLength;
        // Header ID 0 is the ZIP padding field; its payload is intentionally empty data.
        extra[offset] = 0;
        extra[offset + 1] = 0;
        extra[offset + 2] = (byte) dataLength;
        extra[offset + 3] = (byte) (dataLength >>> 8);
        return extra;
    }

    private static void deleteOutput(File file) {
        if (file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    private static byte[] algorithmIdentifier(String oid) {
        return sequence(objectIdentifier(oid), der(0x05, new byte[0]));
    }

    private static byte[] objectIdentifier(String oid) {
        String[] pieces = oid.split("\\.");
        long first = Long.parseLong(pieces[0]);
        long second = Long.parseLong(pieces[1]);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeBase128(body, first * 40L + second);
        for (int i = 2; i < pieces.length; i++) {
            writeBase128(body, Long.parseLong(pieces[i]));
        }
        return der(0x06, body.toByteArray());
    }

    private static void writeBase128(ByteArrayOutputStream output, long value) {
        byte[] encoded = new byte[10];
        int offset = encoded.length;
        encoded[--offset] = (byte) (value & 0x7f);
        value >>>= 7;
        while (value != 0) {
            encoded[--offset] = (byte) ((value & 0x7f) | 0x80);
            value >>>= 7;
        }
        output.write(encoded, offset, encoded.length - offset);
    }

    private static byte[] integer(BigInteger value) {
        return der(0x02, value.toByteArray());
    }

    private static byte[] sequence(byte[]... values) {
        return constructed(0x30, values);
    }

    private static byte[] set(byte[]... values) {
        return constructed(0x31, values);
    }

    private static byte[] explicit(int tagNumber, byte[] value) {
        return der(0xa0 | tagNumber, value);
    }

    private static byte[] octetString(byte[] value) {
        return der(0x04, value);
    }

    private static byte[] constructed(int tag, byte[]... values) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] value : values) {
            content.write(value, 0, value.length);
        }
        return der(tag, content.toByteArray());
    }

    private static byte[] der(int tag, byte[] body) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(body.length + 8);
        output.write(tag);
        writeLength(output, body.length);
        output.write(body, 0, body.length);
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
            output.write((length >>> (i * 8)) & 0xff);
        }
    }

    private static final class EntryDigest {
        final String name;
        final byte[] digest;

        EntryDigest(String name, byte[] digest) {
            this.name = name;
            this.digest = digest;
        }
    }

    private static final class CountingOutputStream extends OutputStream {
        private final OutputStream delegate;
        private long count;

        CountingOutputStream(OutputStream delegate) {
            this.delegate = delegate;
        }

        long getCount() {
            return count;
        }

        @Override
        public void write(int value) throws IOException {
            delegate.write(value);
            count++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            delegate.write(bytes, offset, length);
            count += length;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
