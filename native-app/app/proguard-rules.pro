# Native port: keep TFLite + ML Kit entry points in release builds.
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.mlkit.** { *; }
