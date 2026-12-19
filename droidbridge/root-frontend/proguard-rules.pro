# Muse Phone Agent v4 volume discipline: R8 full-mode safe keeps.
# Kotlinx serialization: keep generated serializers and @Serializable classes.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.droidbridge.**$$serializer { *; }
-keepclassmembers class com.droidbridge.** {
    *** Companion;
}
-keepclasseswithmembers class com.droidbridge.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# Compose / AndroidX entry points are kept by consumer rules; keep app entry.
-keep class com.droidbridge.root.MainActivity { *; }
-keep class com.droidbridge.root.RootApplication { *; }
