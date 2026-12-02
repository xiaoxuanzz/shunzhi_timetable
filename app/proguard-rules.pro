# 顺职课表 —— R8 规则
#
# 原则：默认全量混淆 + 优化，只放开"系统会反射调用"的东西。
# token 的安全不依赖这里（密钥在 Keystore 硬件层），
# 混淆的作用是抬高拆包改包、伪造客户端的门槛。

# ---- 保留四大组件（系统按类名反射实例化）----
-keep class cn.edu.sdpt.kebiao.KebiaoApp
-keep class cn.edu.sdpt.kebiao.ui.** extends android.app.Activity
-keep class cn.edu.sdpt.kebiao.ui.** extends androidx.fragment.app.Fragment
-keep class cn.edu.sdpt.kebiao.notify.** extends android.content.BroadcastReceiver
-keep class cn.edu.sdpt.kebiao.notify.SyncWorker extends androidx.work.Worker

# ---- 自定义 View：需要 (Context, AttributeSet) 构造给 XML 用 ----
-keepclasseswithmembernames class * {
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keepclasseswithmembernames class * {
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# ---- 枚举 values/valueOf 会被反射 ----
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ---- JNI / native 回调 ----
-dontwarn java.lang.invoke.StringConcatFactory

# ---- OkHttp / AndroidX 自带的 consumer rules 已足够，这里只压噪音 ----
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**

# ----  release 去掉日志，避免 token 相关信息被 logcat 捞走 ----
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# ---- 行号保留，崩溃可读但不暴露源码结构 ----
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
