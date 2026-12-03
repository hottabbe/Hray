# Size-optimized field builds only (-PhrayMinify=true). The normal debug variant
# is not minified, so instrumentation keeps stable class and method names.

# libXray is a Go mobile JNI library: every class and native entry point is
# resolved from native code, so names and members must survive R8.
-keep class libXray.** { *; }
-keep class go.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Android instantiates these from the manifest and WorkManager instantiates the
# worker by the class name persisted in its database.
-keep class dev.xrayvpn.HrayApplication { *; }
-keep class dev.xrayvpn.MainActivity { *; }
-keep class dev.xrayvpn.vpn.TunnelService { *; }
-keep class dev.xrayvpn.storage.SubscriptionRefreshWorker { *; }
-keep class dev.xrayvpn.update.UpdateCheckWorker { *; }

# Compose lambdas are invoked through generated FunctionN implementations, but
# composable declarations themselves are called directly; keep the annotations
# so the runtime can still identify them after shrinking.
-keepclassmembers,allowoptimization class * {
    @androidx.compose.runtime.Composable <methods>;
}

# Keep source line information for readable field crash reports.
-keepattributes SourceFile,LineNumberTable
