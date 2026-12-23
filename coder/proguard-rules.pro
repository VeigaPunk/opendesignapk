# OkHttp, Coil, kotlinx.serialization and Compose ship their own consumer rules; add a rule here only
# for a failure seen in a release build.

# Readable stack traces from a shrunk build without exposing source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
