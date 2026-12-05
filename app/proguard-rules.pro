# Yujian app keeps all models reflective access minimal; rules are a safety net for release builds.
-keepattributes SourceFile,LineNumberTable
-keep class com.yujian.drive.** { *; }
-dontwarn org.tensorflow.lite.**
