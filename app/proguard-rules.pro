# R8 is OFF for now (isMinifyEnabled = false). These rules are ready for when it is turned on.
# LiteRT-LM (Diagnostics tab) is called from native code.
-keep class com.google.ai.edge.litertlm.** { *; }
# WorkManager creates workers by class name.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
# Android creates these by name from the manifest (AGP keeps them anyway; listed for clarity).
-keep class in.bynq.bondhu.upi.UpiNotificationListener
