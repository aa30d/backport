package com.example.backport;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A host-JDK smoke test for the Android-compatible v1/CMS signer. */
public final class V1SignerSmokeTest {
    private V1SignerSmokeTest() {
    }

    public static void main(String[] args) throws Exception {
        File directory = Files.createTempDirectory("backport-v1-smoke").toFile();
        File keystore = new File(directory, "smoke.jks");
        File input = args.length == 0
                ? new File(directory, "unsigned.apk") : new File(args[0]);
        File output = args.length > 1
                ? new File(args[1]) : new File(directory, "signed.apk");
        File v1Output = new File(output.getPath() + ".v1");
        try {
            runKeytool(keystore);
            KeyStore store = KeyStore.getInstance("JKS");
            try (InputStream stream = Files.newInputStream(keystore.toPath())) {
                store.load(stream, "changeit".toCharArray());
            }
            PrivateKey privateKey = (PrivateKey) store.getKey("backport",
                    "changeit".toCharArray());
            X509Certificate certificate = (X509Certificate) store.getCertificate("backport");
            if (args.length == 0) {
                createUnsignedApk(input);
            } else {
                File rewritten = new File(directory, "rewritten.apk");
                ApkArchivePatcher.rewriteForTest(input, rewritten, 18);
                input = rewritten;
            }
            V1ApkSigner.sign(input, v1Output, privateKey, certificate, 18);
            if (args.length > 0) {
                V2ApkSigner.sign(v1Output, output, privateKey, certificate);
            } else {
                if (!v1Output.renameTo(output)) {
                    throw new IOException("Could not move v1 smoke-test output");
                }
            }
            verifyWithJarSigner(output);
            System.out.println("V1 signer smoke test passed");
        } finally {
            delete(directory);
        }
    }

    private static void runKeytool(File keystore) throws Exception {
        Process process = new ProcessBuilder(
                "keytool", "-genkeypair", "-noprompt",
                "-keystore", keystore.getAbsolutePath(),
                "-storetype", "JKS",
                "-storepass", "changeit",
                "-keypass", "changeit",
                "-alias", "backport",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "3650",
                "-dname", "CN=Backport Smoke")
                .redirectErrorStream(true)
                .start();
        if (process.waitFor() != 0) {
            throw new IOException("keytool could not create a test identity");
        }
    }

    private static void createUnsignedApk(File output) throws IOException {
        try (FileOutputStream file = new FileOutputStream(output);
             ZipOutputStream zip = new ZipOutputStream(file)) {
            put(zip, "AndroidManifest.xml", "binary manifest fixture".getBytes(StandardCharsets.UTF_8));
            put(zip, "classes.dex", "dex fixture".getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    private static void verifyWithJarSigner(File apk) throws Exception {
        Process process = new ProcessBuilder("jarsigner", "-verify", "-certs",
                apk.getAbsolutePath()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0 || !output.contains("jar verified")) {
            throw new AssertionError("jarsigner rejected the generated APK:\n" + output);
        }
    }

    private static void delete(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    delete(child);
                }
            }
        }
        file.delete();
    }
}
