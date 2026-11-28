# Regras R8 do release. AndroidX, Material e Coroutines já trazem as suas.

# OpenCV: classes Java chamadas via JNI pela lib nativa; não renomear/remover.
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# SubsamplingScaleImageView instancia os decoders por reflexão (Class.newInstance)
-keep class * implements com.davemorrissey.labs.subscaleview.decoder.ImageDecoder { <init>(...); }
-keep class * implements com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder { <init>(...); }
