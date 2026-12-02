# R8 is ON for the remoteOnly release (see app/build.gradle.kts); the withLocalAi flavor is not shrunk.
# Library keep rules (Compose, OkHttp, WorkManager, security-crypto, lifecycle) ship inside the libraries.

# Our own code is small next to the libraries: keep it as it is (names and members), so nothing that is
# looked up by name (ViewModels created by reflection, manifest components, JSON field names) can break.
# The size win comes from shrinking the libraries.
-keep class in.bynq.bondhu.** { *; }

# LiteRT-LM (Diagnostics tab, withLocalAi flavor) is called from native code.
-keep class com.google.ai.edge.litertlm.** { *; }
# WorkManager creates workers by class name.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }

# Tink (used by androidx.security:security-crypto) references compile-time-only annotations that are not shipped.
-dontwarn com.google.errorprone.annotations.**
