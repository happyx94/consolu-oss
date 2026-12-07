# Consolu — lane net R8 rules for libs/jsch-2.28.8.jar + libs/bcprov-jdk18on-1.86.jar (+ core/net, core/ssh, core/cf).
# Merged by tools/build_apk.sh (app-core). No -ignorewarnings here on purpose: a new missing class must fail the build.
#
# Why: JSch instantiates every algorithm from a class-name string in its config
# (Class.forName(name).getDeclaredConstructor().newInstance()), so R8 can't see those uses.
# core/ssh pins the exact algorithm lists it offers (SshAlgorithms.kt); each one maps to a class kept below.
# On Android the multi-release jar's base (Java 8) classes are dexed, so JSch picks its BouncyCastle
# *lightweight* implementations (com.jcraft.jsch.bc.*) for X25519, Ed25519, ML-KEM-768, sntrup761 and
# chacha20-poly1305. No JCA provider is registered (Android's built-in "BC" provider is left alone).

# JCE-backed ciphers, MACs, hashes, signatures, DH/ECDH, RNG, PBKDF (all small; keep the package's no-arg ctors).
-keep class com.jcraft.jsch.jce.** { <init>(); }

# BouncyCastle-lightweight algorithm classes selected on Android (base classes of the multi-release jar).
-keep class com.jcraft.jsch.bc.XDH,
            com.jcraft.jsch.bc.MLKEM768,
            com.jcraft.jsch.bc.SNTRUP761,
            com.jcraft.jsch.bc.ChaCha20Poly1305,
            com.jcraft.jsch.bc.SignatureEd25519,
            com.jcraft.jsch.bc.KeyPairGenEdDSA { <init>(); }

# Key exchange methods offered by core/ssh.
-keep class com.jcraft.jsch.DH25519MLKEM768,
            com.jcraft.jsch.DH25519SNTRUP761,
            com.jcraft.jsch.DH25519,
            com.jcraft.jsch.DHEC256,
            com.jcraft.jsch.DHEC384,
            com.jcraft.jsch.DHEC521,
            com.jcraft.jsch.DHGEX256,
            com.jcraft.jsch.DHG16,
            com.jcraft.jsch.DHG18,
            com.jcraft.jsch.DHG14256 { <init>(); }

# User authentication methods.
-keep class com.jcraft.jsch.UserAuthNone,
            com.jcraft.jsch.UserAuthPassword,
            com.jcraft.jsch.UserAuthKeyboardInteractive,
            com.jcraft.jsch.UserAuthPublicKey { <init>(); }

# bcrypt KDF for passphrase-protected OpenSSH-format keys; "none" cipher used during the first kex.
-keep class com.jcraft.jsch.jbcrypt.JBCrypt,
            com.jcraft.jsch.CipherNone { <init>(); }

# core/ssh SshSelfTest (on-device algorithm check) calls these package-private statics by reflection.
-keepclassmembers class com.jcraft.jsch.Session {
    static boolean checkCipher(java.lang.String);
    static boolean checkMac(java.lang.String);
    static boolean checkKex(com.jcraft.jsch.Session, java.lang.String);
}

# Optional JSch integrations we never use (agent connectors, loggers, Unix sockets, GSSAPI) and
# compile-only annotations referenced from BouncyCastle.
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.slf4j.**
-dontwarn org.newsclub.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.naming.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn javax.crypto.KEM**
-dontwarn java.lang.foreign.**
