# Keep Kotlinx Serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.dlsautopilot.**$$serializer { *; }
-keepclassmembers class com.dlsautopilot.** { *** Companion; }
-keepclasseswithmembers class com.dlsautopilot.** { kotlinx.serialization.KSerializer serializer(...); }

# Keep Room entities/DAOs and Android components
-keep class com.dlsautopilot.data.** { *; }

# Keep OpenCV JNI classes
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# Keep ML Kit bundled OCR
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
