# kotlinx-serialization ships its own R8 rules; WorkManager keeps ListenableWorker constructors.
# FlushWorker is instantiated by class name, keep it explicitly as well.
-keep class io.fulmo.analytics.FlushWorker { <init>(...); }
