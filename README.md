# Backport

Backport is a small Android utility for making an APK installable on an older
Android release. Pick an APK, choose the minimum API level, and tap **Patch
APK**. The app edits `AndroidManifest.xml` directly in Android's binary XML
format; it does not decompile or re-serialize the manifest as text XML. The
rebuilt APK is signed with a per-device key and can then be installed or shared.

The app has no UI framework dependencies and supports Android 4.3 (API 18) and
newer. It uses Google's `com.android.tools.build:apksig` library to produce
standard v1 and v2 APK signatures. Core-library desugaring and the AndroidX
multidex runtime keep the signing path compatible with API 18. English and
Persian translations are included. The device API level is selected by default.

## Build

The GitHub Actions workflow in `.github/workflows/android.yml` builds both
variants and publishes two artifacts:

- `backport-debug-apk`
- `backport-release-apk`

It uses Java 17 and Gradle 8.10. For a local build, run `gradle assembleDebug`
with an Android SDK that has API 35 installed. The release build uses the
standard debug signing key locally unless a release keystore is supplied with
these Gradle properties:

```text
releaseStoreFile
releaseStorePassword
releaseKeyAlias
releaseKeyPassword
```

### Notes

- Android's normal installation rules still apply. On newer Android versions,
  the user may need to allow installs from this source.
- APKs that rely on APIs unavailable at the selected minimum version may still
  fail at runtime; changing the manifest only changes installation eligibility.
- The generated signing identity is kept in the app's private storage so repeat
  patches on the same device use the same signer.
