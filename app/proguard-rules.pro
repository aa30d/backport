# Google apksig is used directly by the runtime patching flow. Keep its
# implementation classes because the signer engine dispatches through internal
# package classes and optional security providers on older Android releases.
-keep class com.android.apksig.** { *; }
-dontwarn com.android.apksig.**
