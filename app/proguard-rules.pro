-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn kotlinx.coroutines.debug.**
-dontwarn org.slf4j.**

-keepclassmembers enum app.player.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

-keep class app.player.core.database.*Entity { *; }
-dontwarn androidx.room.paging.**

-keep class io.github.anilbeesetti.nextlib.media3ext.ffdecoder.** { *; }
-keep class androidx.media3.decoder.av1.Libdav1dVideoRenderer { *; }
-keep class androidx.media3.decoder.av1.Dav1dLibrary { *; }
-keep class androidx.media3.decoder.av1.Dav1dDecoder { *; }

-keepclasseswithmembernames class * {
    native <methods>;
}

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-keepattributes SourceFile,LineNumberTable

-renamesourcefileattribute SourceFile

-keep class app.player.media.dsp.PitchShiftNative { *; }

-keep class androidx.media3.decoder.VideoDecoderOutputBuffer { *; }
-keep class androidx.media3.decoder.DecoderOutputBuffer { *; }
-keep class androidx.media3.decoder.Buffer { *; }
