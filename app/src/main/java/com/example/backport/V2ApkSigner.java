package com.example.backport;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;

/**
 * Writes an APK Signature Scheme v2 block using only APIs available on Android 4.3.
 * The v1 JAR signature is created first, then this block is inserted immediately
 * before the ZIP central directory without changing any ZIP entry bytes.
 */
final class V2ApkSigner {
    private static final int APK_SIGNATURE_SCHEME_V2_BLOCK_ID = 0x7109871a;
    private static final int RSA_PKCS1_V1_5_WITH_SHA256 = 0x0103;
    private static final int CHUNK_SIZE = 1024 * 1024;
    private static final int EOCD_SIZE = 22;
    private static final int EOCD_SIGNATURE = 0x06054b50;
    private static final byte[] APK_SIGNING_BLOCK_MAGIC = new byte[]{
            0x41, 0x50, 0x4b, 0x20, 0x53, 0x69, 0x67, 0x20,
            0x42, 0x6c, 0x6f, 0x63, 0x6b, 0x20, 0x34, 0x32
    };

    private V2ApkSigner() {
    }

    static void sign(File inputApk, File outputApk, PrivateKey privateKey,
                     X509Certificate certificate) throws Exception {
        ZipLayout layout = readZipLayout(inputApk);
        byte[] modifiedEocd = layout.eocd.clone();
        // The block length does not depend on the digest bytes. Determine it
        // first so the changed central-directory offset can be included in the
        // content digest, as required by APK Signature Scheme v2.
        byte[] sizeProbe = makeSigningBlock(new byte[32], privateKey, certificate);
        long newCentralDirectoryOffset = layout.centralDirectoryOffset + sizeProbe.length;
        if (newCentralDirectoryOffset > 0xffffffffL) {
            throw new IOException("APK is too large for a v2 ZIP offset");
        }
        // For the digest, the EOCD's central-directory offset is treated as
        // pointing to the start of the signing block (the original offset).
        // Only the EOCD written to the final ZIP points past the block.
        byte[] contentDigest = computeContentDigest(inputApk, layout, modifiedEocd,
                layout.centralDirectoryOffset);
        byte[] signingBlock = makeSigningBlock(contentDigest, privateKey, certificate);
        if (signingBlock.length != sizeProbe.length) {
            throw new IOException("V2 signing block size changed unexpectedly");
        }
        writeUInt32LittleEndian(modifiedEocd, 16, newCentralDirectoryOffset);

        File temporary = outputApk;
        boolean replaceInput = inputApk.getCanonicalPath().equals(outputApk.getCanonicalPath());
        if (replaceInput) {
            temporary = new File(outputApk.getPath() + ".v2-temp");
        }
        try (RandomAccessFile input = new RandomAccessFile(inputApk, "r");
             FileOutputStream output = new FileOutputStream(temporary)) {
            copyRange(input, output, 0, layout.centralDirectoryOffset);
            output.write(signingBlock);
            copyRange(input, output, layout.centralDirectoryOffset,
                    layout.eocdOffset - layout.centralDirectoryOffset);
            output.write(modifiedEocd);
        } catch (Exception error) {
            deleteOutput(temporary);
            throw error;
        }
        if (replaceInput && !temporary.renameTo(outputApk)) {
            deleteOutput(temporary);
            throw new IOException("Could not replace signed APK");
        }
    }

    private static byte[] computeContentDigest(File inputApk, ZipLayout layout,
                                                byte[] modifiedEocd,
                                                long centralDirectoryOffset) throws Exception {
        ByteArrayOutputStream chunkDigests = new ByteArrayOutputStream();
        int chunkCount = 0;
        try (RandomAccessFile input = new RandomAccessFile(inputApk, "r")) {
            chunkCount += digestRange(input, 0, centralDirectoryOffset, chunkDigests);
            chunkCount += digestRange(input, centralDirectoryOffset,
                    layout.eocdOffset - centralDirectoryOffset, chunkDigests);
        }
        chunkCount += digestBytes(modifiedEocd, chunkDigests);

        MessageDigest topLevel = MessageDigest.getInstance("SHA-256");
        topLevel.update((byte) 0x5a);
        writeUInt32LittleEndian(topLevel, chunkCount);
        topLevel.update(chunkDigests.toByteArray());
        return topLevel.digest();
    }

    private static int digestRange(RandomAccessFile input, long offset, long length,
                                   ByteArrayOutputStream chunkDigests) throws Exception {
        int chunks = 0;
        byte[] buffer = new byte[16 * 1024];
        while (length > 0) {
            int chunkLength = (int) Math.min(CHUNK_SIZE, length);
            MessageDigest chunkDigest = MessageDigest.getInstance("SHA-256");
            chunkDigest.update((byte) 0xa5);
            writeUInt32LittleEndian(chunkDigest, chunkLength);
            input.seek(offset);
            int remaining = chunkLength;
            while (remaining > 0) {
                int read = input.read(buffer, 0, Math.min(buffer.length, remaining));
                if (read < 0) {
                    throw new IOException("Unexpected end of APK while hashing");
                }
                chunkDigest.update(buffer, 0, read);
                offset += read;
                remaining -= read;
            }
            chunkDigests.write(chunkDigest.digest());
            length -= chunkLength;
            chunks++;
        }
        return chunks;
    }

    private static int digestBytes(byte[] bytes, ByteArrayOutputStream chunkDigests)
            throws Exception {
        if (bytes.length == 0) {
            return 0;
        }
        MessageDigest chunkDigest = MessageDigest.getInstance("SHA-256");
        chunkDigest.update((byte) 0xa5);
        writeUInt32LittleEndian(chunkDigest, bytes.length);
        chunkDigest.update(bytes);
        chunkDigests.write(chunkDigest.digest());
        return 1;
    }

    private static byte[] makeSigningBlock(byte[] contentDigest, PrivateKey privateKey,
                                            X509Certificate certificate) throws Exception {
        byte[] certificateBytes;
        try {
            certificateBytes = certificate.getEncoded();
        } catch (CertificateEncodingException error) {
            throw new IOException("Could not encode signing certificate", error);
        }
        byte[] publicKey = certificate.getPublicKey().getEncoded();

        ByteArrayOutputStream digestEntry = new ByteArrayOutputStream();
        digestEntry.write(uint32(RSA_PKCS1_V1_5_WITH_SHA256));
        writeLengthPrefixed(digestEntry, contentDigest);
        ByteArrayOutputStream digests = new ByteArrayOutputStream();
        writeLengthPrefixed(digests, digestEntry.toByteArray());

        ByteArrayOutputStream certificates = new ByteArrayOutputStream();
        writeLengthPrefixed(certificates, certificateBytes);

        ByteArrayOutputStream signedData = new ByteArrayOutputStream();
        writeLengthPrefixed(signedData, digests.toByteArray());
        writeLengthPrefixed(signedData, certificates.toByteArray());
        writeLengthPrefixed(signedData, new byte[0]);
        byte[] signedDataBytes = signedData.toByteArray();

        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(signedDataBytes);
        byte[] signatureBytes = signature.sign();

        ByteArrayOutputStream signatureEntry = new ByteArrayOutputStream();
        signatureEntry.write(uint32(RSA_PKCS1_V1_5_WITH_SHA256));
        writeLengthPrefixed(signatureEntry, signatureBytes);
        ByteArrayOutputStream signatures = new ByteArrayOutputStream();
        writeLengthPrefixed(signatures, signatureEntry.toByteArray());

        ByteArrayOutputStream signer = new ByteArrayOutputStream();
        writeLengthPrefixed(signer, signedDataBytes);
        writeLengthPrefixed(signer, signatures.toByteArray());
        writeLengthPrefixed(signer, publicKey);
        ByteArrayOutputStream signers = new ByteArrayOutputStream();
        writeLengthPrefixed(signers, signer.toByteArray());
        ByteArrayOutputStream scheme = new ByteArrayOutputStream();
        writeLengthPrefixed(scheme, signers.toByteArray());

        byte[] schemeBlock = scheme.toByteArray();
        ByteArrayOutputStream pairValue = new ByteArrayOutputStream();
        pairValue.write(uint32(APK_SIGNATURE_SCHEME_V2_BLOCK_ID));
        pairValue.write(schemeBlock);
        byte[] pairBody = pairValue.toByteArray();
        ByteArrayOutputStream pair = new ByteArrayOutputStream();
        writeLongLittleEndian(pair, pairBody.length);
        pair.write(pairBody);

        long blockSize = pair.size() + 8L + APK_SIGNING_BLOCK_MAGIC.length;
        ByteArrayOutputStream block = new ByteArrayOutputStream();
        writeLongLittleEndian(block, blockSize);
        block.write(pair.toByteArray());
        writeLongLittleEndian(block, blockSize);
        block.write(APK_SIGNING_BLOCK_MAGIC);
        return block.toByteArray();
    }

    private static ZipLayout readZipLayout(File apk) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(apk, "r")) {
            long fileLength = input.length();
            long firstCandidate = Math.max(0, fileLength - EOCD_SIZE - 0xffffL);
            for (long offset = fileLength - EOCD_SIZE; offset >= firstCandidate; offset--) {
                input.seek(offset);
                if (readUInt32LittleEndian(input) != EOCD_SIGNATURE) {
                    continue;
                }
                input.seek(offset + 20);
                int commentLength = readUInt16LittleEndian(input);
                if (offset + EOCD_SIZE + commentLength != fileLength) {
                    continue;
                }
                input.seek(offset + 12);
                long centralDirectorySize = readUInt32LittleEndian(input);
                long centralDirectoryOffset = readUInt32LittleEndian(input);
                if (centralDirectoryOffset > offset
                        || centralDirectorySize > offset - centralDirectoryOffset) {
                    throw new IOException("Malformed ZIP central directory");
                }
                if (centralDirectoryOffset == 0xffffffffL
                        || centralDirectorySize == 0xffffffffL) {
                    throw new IOException("ZIP64 APKs are not supported");
                }
                byte[] eocd = new byte[(int) (fileLength - offset)];
                input.seek(offset);
                input.readFully(eocd);
                return new ZipLayout(offset, centralDirectoryOffset, eocd);
            }
        }
        throw new IOException("APK has no ZIP end of central directory");
    }

    private static void copyRange(RandomAccessFile input, OutputStream output,
                                  long offset, long length) throws IOException {
        input.seek(offset);
        byte[] buffer = new byte[64 * 1024];
        while (length > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, length));
            if (read < 0) {
                throw new IOException("Unexpected end of APK while copying");
            }
            output.write(buffer, 0, read);
            length -= read;
        }
    }

    private static void writeLengthPrefixed(ByteArrayOutputStream output, byte[] value)
            throws IOException {
        output.write(uint32(value.length));
        output.write(value);
    }

    private static byte[] uint32(int value) {
        byte[] result = new byte[4];
        writeUInt32LittleEndian(result, 0, value & 0xffffffffL);
        return result;
    }

    private static void writeUInt32LittleEndian(MessageDigest output, int value) {
        output.update((byte) value);
        output.update((byte) (value >>> 8));
        output.update((byte) (value >>> 16));
        output.update((byte) (value >>> 24));
    }

    private static void writeUInt32LittleEndian(byte[] output, int offset, long value) {
        output[offset] = (byte) value;
        output[offset + 1] = (byte) (value >>> 8);
        output[offset + 2] = (byte) (value >>> 16);
        output[offset + 3] = (byte) (value >>> 24);
    }

    private static void writeLongLittleEndian(ByteArrayOutputStream output, long value)
            throws IOException {
        for (int i = 0; i < 8; i++) {
            output.write((byte) (value >>> (i * 8)));
        }
    }

    private static long readUInt32LittleEndian(RandomAccessFile input) throws IOException {
        return (input.readUnsignedByte())
                | ((long) input.readUnsignedByte() << 8)
                | ((long) input.readUnsignedByte() << 16)
                | ((long) input.readUnsignedByte() << 24);
    }

    private static int readUInt16LittleEndian(RandomAccessFile input) throws IOException {
        return input.readUnsignedByte() | (input.readUnsignedByte() << 8);
    }

    private static void deleteOutput(File file) {
        if (file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    private static final class ZipLayout {
        final long eocdOffset;
        final long centralDirectoryOffset;
        final byte[] eocd;

        ZipLayout(long eocdOffset, long centralDirectoryOffset, byte[] eocd) {
            this.eocdOffset = eocdOffset;
            this.centralDirectoryOffset = centralDirectoryOffset;
            this.eocd = eocd;
        }
    }
}
