# Regras R8 do release. AndroidX, Material e Coroutines já trazem as suas.

# OpenCV: classes Java chamadas via JNI pela lib nativa; não renomear/remover.
-keep class org.opencv.** { *; }
-dontwarn org.opencv.**

# libarchive (CBR/RAR4/RAR5, CB7/7z, CBT/TAR) — classes/exceções acessadas via JNI
-keep class me.zhanghai.android.libarchive.** { *; }

# SubsamplingScaleImageView instancia os decoders por reflexão (Class.newInstance)
-keep class * implements com.davemorrissey.labs.subscaleview.decoder.ImageDecoder { <init>(...); }
-keep class * implements com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder { <init>(...); }
