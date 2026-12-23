# Shizuku UserService and AIDL IPC
-keep class com.rootfiles.app.shell.ShellService { <init>(...); }
-keep class com.rootfiles.app.shell.IShellService** { *; }
-keep class com.rootfiles.app.shell.IRemoteProcess** { *; }
-keep class rikka.shizuku.** { *; }

# Native JNI bridge for libarchive
-keep class me.zhanghai.android.libarchive.** { *; }

# Material colour loader invoked via reflection in ThemeManager
-keep class com.google.android.material.color.ResourcesLoaderUtils { *; }

# Reflection-based providers/algorithms in sshj, smbj, and BouncyCastle
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.** { *; }

# Optional desktop/JVM dependencies referenced by sshj, smbj, and commons-compress
-dontwarn com.jcraft.jzlib.**
-dontwarn net.i2p.crypto.eddsa.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.bouncycastle.pqc.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn java.lang.management.**
-dontwarn javax.el.**
-dontwarn javax.naming.**
-dontwarn javax.security.auth.login.**
-dontwarn javax.security.sasl.**
-dontwarn org.ietf.jgss.**
