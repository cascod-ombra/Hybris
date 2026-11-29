# Media3 / ExoPlayer: le librerie includono le proprie regole consumer; qui solo gli avvisi.
-dontwarn androidx.media3.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Ktor + kotlinx.serialization (le regole per le classi @Serializable arrivano dalla libreria)
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-dontwarn io.ktor.**
-keepattributes *Annotation*, InnerClasses, Signature
-keep,includedescriptorclasses class com.hybris.app.data.innertube.**$$serializer { *; }
-keepclassmembers class com.hybris.app.data.innertube.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# NewPipeExtractor (riserva audio): Rhino carica classi per riflessione, i pattern "timeago"
# e i messaggi protobuf si trovano per nome.
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.schabi.newpipe.extractor.services.youtube.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn javax.annotation.**
-dontwarn com.google.protobuf.**
