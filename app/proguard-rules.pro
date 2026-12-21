# Keep Kotlinx Serialization runtime & generated serializers (R8 release builds)
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep all @Serializable DTO classes, fields, constructors, and generated serializers
-keep @kotlinx.serialization.Serializable class com.stopalert.app.data.network.** { *; }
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
