-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.cranecloud.yunsuo.engine.**$$serializer { *; }
-keepclassmembers class com.cranecloud.yunsuo.engine.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
# libtorrent4j 通过 JNI/SWIG 反射调用，整包保留
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**
# commons-compress 只用到 7z，其余可选依赖不存在
-dontwarn org.apache.commons.compress.**
-dontwarn org.brotli.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.tukaani.xz.**
-keep class org.tukaani.xz.** { *; }

# 浏览器 JS 桥
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepattributes JavascriptInterface

# GeckoView：自带 consumer rules 只保留 JNI 相关类；它的子进程、EventDispatcher、Parcelable、反射调用较多，
# 为了 release 混淆后稳定，整包保留（只多几百 KB）
-keep class org.mozilla.gecko.** { *; }
-keep class org.mozilla.geckoview.** { *; }
-keep interface org.mozilla.gecko.** { *; }
-dontwarn org.mozilla.**
# GeckoView 可选依赖（Play 服务 FIDO、媒体）不存在时不报错
-dontwarn com.google.android.gms.**
-dontwarn androidx.media3.**
# 二维码扫描
-keep class com.journeyapps.barcodescanner.** { *; }
-dontwarn com.google.zxing.**
