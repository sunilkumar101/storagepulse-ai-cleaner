# Keep rules are added per feature.

# R8 merges Media3's small factory classes with unrelated ones and then casts arguments to their
# declared types. One of them, LogSessionId, only exists on Android 12+: opening the compressor
# crashed on Android 8-11. Kept classes are not merged. Check: scripts/check_api_casts.py
-keep,allowobfuscation,allowshrinking class androidx.media3.** { *; }
-keep,allowobfuscation,allowshrinking class androidx.biometric.** { *; }
