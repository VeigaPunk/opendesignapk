# R8 rules for the release build. OkHttp, Coil, kotlinx.serialization, Compose, Media3 and CameraX
# ship their own consumer rules; add a rule here only for a failure seen in a release build.

# Readable stack traces from a shrunk build without exposing source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# kotlinx.serialization keeps generated serializers through its own rules; the DTOs in :core:model
# are referenced reflectively by name only in tests, so nothing else is kept.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
