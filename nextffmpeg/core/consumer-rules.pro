# JNI entry points are resolved by class and method name.
-keep class dev.nextplayer.ffmpeg.FfmpegNative { *; }
-keep class dev.nextplayer.ffmpeg.FfmpegAssNative { *; }
-keep class dev.nextplayer.ffmpeg.FfmpegLibrary { *; }

# ffmpeg_jni.cpp looks up these members of VideoDecoderOutputBuffer by name
# with FindClass / GetMethodID / GetFieldID.
-keep class androidx.media3.decoder.VideoDecoderOutputBuffer {
    long decoderPrivate;
    java.nio.ByteBuffer data;
    void init(long, int, java.nio.ByteBuffer);
    void initForPrivateFrame(int, int);
    boolean initForYuvFrame(int, int, int, int, int);
}

# extractor_jni.cpp reads the extractor's input through these two methods,
# looked up by name on the AVIOContext callbacks (GetObjectClass / GetMethodID).
-keep class dev.nextplayer.ffmpeg.FfmpegExtractorIo { *; }
