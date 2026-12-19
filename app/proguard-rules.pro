# The signing library is called directly, but it has a few internal implementation
# classes selected by name. Keep its public signing entry points and suppress only
# optional-provider warnings on older Android releases.
-keep class com.android.apksig.ApkSigner { *; }
-keep class com.android.apksig.ApkSigner$SignerConfig { *; }
-dontwarn com.android.apksig.**
