# Called by name from Python.
-keep class app.unchain.engine.ytdlp.YtDlpCall { public *; }

# JNI.
-keep class fr.acinq.secp256k1.** { *; }

# Stack traces stay readable in the diagnostic log; nothing is obfuscated for secrecy.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
