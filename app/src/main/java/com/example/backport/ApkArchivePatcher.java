package com.example.backport;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Rebuilds an APK ZIP while changing only its binary AndroidManifest.xml. */
public final class ApkArchivePatcher {
    private static final String MANIFEST = "AndroidManifest.xml";
    private static final int BUFFER_SIZE = 16 * 1024;

    private ApkArchivePatcher() {
    }

    public static File patchAndSign(Context context, File inputApk, int minSdk)
            throws Exception {
        File outputDirectory = new File(context.getCacheDir(), "patched");
        if (!outputDirectory.exists() && !outputDirectory.mkdirs()) {
            throw new IOException("Could not create the output folder");
        }

        String baseName = stripApkExtension(inputApk.getName());
        String safeBaseName = baseName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safeBaseName.length() == 0) {
            safeBaseName = "app";
        }
        File unsigned = File.createTempFile("backport-", ".unsigned.apk", outputDirectory);
        File signed = new File(outputDirectory,
                safeBaseName + "-backport-" + System.currentTimeMillis() + ".apk");
        try {
            rewriteArchive(inputApk, unsigned, minSdk);
            ApkSigner.sign(context, unsigned, signed, minSdk);
            return signed;
        } finally {
            // The unsigned archive is only an intermediate and must not be shared.
            if (unsigned.exists() && !unsigned.delete()) {
                unsigned.deleteOnExit();
            }
        }
    }

    private static String stripApkExtension(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".apk") ? name.substring(0, name.length() - 4) : name;
    }

    /** Host-test hook; production callers use patchAndSign below. */
    static void rewriteForTest(File inputApk, File outputApk, int minSdk)
            throws IOException {
        rewriteArchive(inputApk, outputApk, minSdk);
    }

    private static void rewriteArchive(File inputApk, File outputApk, int minSdk)
            throws IOException {
        boolean foundManifest = false;
        byte[] buffer = new byte[BUFFER_SIZE];
        try (ZipFile zip = new ZipFile(inputApk);
             FileOutputStream outputStream = new FileOutputStream(outputApk);
             ZipOutputStream output = new ZipOutputStream(outputStream)) {
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (isOldSignature(name)) {
                    continue;
                }

                ZipEntry replacement = new ZipEntry(name);
                if (entry.getComment() != null) {
                    replacement.setComment(entry.getComment());
                }
                if (entry.getTime() >= 0) {
                    replacement.setTime(entry.getTime());
                }
                if (entry.getExtra() != null) {
                    replacement.setExtra(entry.getExtra());
                }

                if (MANIFEST.equals(name)) {
                    foundManifest = true;
                    byte[] originalManifest = readAll(zip.getInputStream(entry));
                    byte[] patchedManifest = BinaryXmlManifestPatcher.patch(originalManifest, minSdk);
                    CRC32 crc = new CRC32();
                    crc.update(patchedManifest);
                    replacement.setMethod(ZipEntry.STORED);
                    replacement.setSize(patchedManifest.length);
                    replacement.setCompressedSize(patchedManifest.length);
                    replacement.setCrc(crc.getValue());
                    output.putNextEntry(replacement);
                    output.write(patchedManifest);
                    output.closeEntry();
                    continue;
                }

                // Keeping already-stored entries stored avoids making resources.arsc
                // needlessly larger. The original CRC and size remain valid because
                // their bytes are copied unchanged.
                if (entry.getMethod() == ZipEntry.STORED
                        && entry.getSize() >= 0 && entry.getCrc() >= 0) {
                    replacement.setMethod(ZipEntry.STORED);
                    replacement.setSize(entry.getSize());
                    replacement.setCompressedSize(entry.getCompressedSize() >= 0
                            ? entry.getCompressedSize() : entry.getSize());
                    replacement.setCrc(entry.getCrc());
                } else {
                    replacement.setMethod(ZipEntry.DEFLATED);
                }
                output.putNextEntry(replacement);
                try (InputStream input = zip.getInputStream(entry)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                }
                output.closeEntry();
            }
            if (!foundManifest) {
                throw new IOException("APK has no AndroidManifest.xml");
            }
        } catch (IOException e) {
            if (outputApk.exists() && !outputApk.delete()) {
                outputApk.deleteOnExit();
            }
            throw e;
        }
    }

    private static boolean isOldSignature(String name) {
        String upper = name.toUpperCase(Locale.US);
        if (!upper.startsWith("META-INF/")) {
            return false;
        }
        return upper.equals("META-INF/MANIFEST.MF")
                || upper.endsWith(".SF")
                || upper.endsWith(".RSA")
                || upper.endsWith(".DSA")
                || upper.endsWith(".EC")
                || upper.endsWith(".SIG");
    }

    private static byte[] readAll(InputStream input) throws IOException {
        try (InputStream source = input;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = source.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }
}
