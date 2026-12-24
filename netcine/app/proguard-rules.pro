# Regras do R8 para o Netcine (só valem com -Pnetcine.r8=true).

# Núcleo em Rust: o JNI procura estes métodos pelo nome exato.
-keep class com.lumen.app.NativeCore { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Google Cast: a classe é citada só no AndroidManifest.
-keep class com.lumen.app.cast.CastOptionsProvider { *; }

# Decodificadores de áudio por software (FFmpeg): carregados por reflexão pelo Media3.
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class org.jellyfin.media3.** { *; }
-keep class androidx.media3.exoplayer.** { *; }

# Motor de torrent (libtorrent4j): as classes do app chamam o JNI e o SWIG.
-keep class org.libtorrent4j.** { *; }

# Dados lidos com org.json e classes do app que aparecem em logs/diagnóstico.
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
-keepnames class com.lumen.app.**

-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
