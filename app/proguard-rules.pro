# Keep Kotlinx Serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.stopalert.app.data.network.**$$serializer { *; }
-keepclassmembers class com.stopalert.app.data.network.** {
    *** Companion;
}
-keepclasseswithmembers class com.stopalert.app.data.network.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# MapLibre native JNI classes
-keep class org.maplibre.android.** { *; }
-dontwarn org.maplibre.android.**
