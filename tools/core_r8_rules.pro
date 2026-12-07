# Consolu - app-core R8 rules (merged by tools/build_apk.sh with aapt2's generated keep rules (manifest components,
# layout-referenced views, onClick handlers) and lane net's libs/keep-rules.pro when present).
# Lane-specific rules go in that lane's file, not here.

# Readable stack traces in QA logcats; set CONSOLU_OBFUSCATE=1 to obfuscate (mapping saved next to the APK).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Compile-only annotations (org.jetbrains.annotations, javax.annotation) referenced by kotlin-stdlib / libs.
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn kotlin.annotations.jvm.**

# Kotlin: enum valueOf/values via reflection (EnumEntries), keep enum methods used by JSON codecs.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Android Keystore / JCA providers are looked up by name in the framework; nothing of ours to keep for them.
# View constructors used from XML are covered by aapt2's rules.

# 0.2 conn-fix B2 (applied by C03, unconditionally — harmless without obfuscation, required with CONSOLU_OBFUSCATE=1):
# SshChannels.NoReplyRequests (D5) reads/zeros JSch Channel.connectTimeout by reflection so window-change goes out
# want-reply=false (RFC 4254 §6.7). Without the field it silently falls back to JSch's want-reply=true.
-keepclassmembers class com.jcraft.jsch.Channel { int connectTimeout; }
