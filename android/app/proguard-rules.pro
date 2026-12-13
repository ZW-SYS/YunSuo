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
