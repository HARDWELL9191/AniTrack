# Called from native code (mpv's and libass' bridges).
-keep class is.xyz.mpv.MPVLib { *; }
-keep class io.github.peerless2012.ass.** { *; }
# The subtitle library reads two of Media3's fields by name.
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor { *; }
# Media3 finds the audio decoder by its name.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { public <init>(...); }
# The AI model runner is called from native code.
-keep class ai.onnxruntime.** { *; }
