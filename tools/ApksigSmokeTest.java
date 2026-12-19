package com.example.backport;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Exercises the production manifest rewrite and Google apksig signing flow on a host JDK. */
public final class ApksigSmokeTest {
    private ApksigSmokeTest() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: ApksigSmokeTest input.apk output.apk");
        }
        File directory = Files.createTempDirectory("backport-apksig-smoke").toFile();
        try {
            File input = new File(args[0]);
            File rewritten = new File(directory, "rewritten.apk");
            File output = new File(args[1]);
            ApkArchivePatcher.rewriteForTest(input, rewritten, 18);
            ApkSigner.sign(new Context(directory), rewritten, output, 18);
            if (!output.isFile() || output.length() == 0) {
                throw new IOException("Google apksig did not create an output APK");
            }
            System.out.println("Google apksig smoke test passed");
        } finally {
            delete(directory);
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
