# The native side registers this class's external functions by name (RegisterNatives).
-keep class io.ffmedia3.extractor.internal.ExtractorNative { *; }

# The native demuxer calls its byte source back by name: it looks up "read", "seek" and "size"
# with GetMethodID on the class of the object it is handed (ExtractorInputReader and the readers
# of MediaInfoReader), so the interface and its implementations must keep their names in a
# minified build.
-keep interface io.ffmedia3.extractor.NativeReader { *; }
-keep class * implements io.ffmedia3.extractor.NativeReader { *; }
