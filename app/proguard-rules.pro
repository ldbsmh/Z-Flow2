# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# 混淆会导致序列化失败
-keep class io.relimus.zflow.bean.MotionEventBean {*;}
# 不混淆需要hook的类
-keep class io.relimus.zflow.xposed.hook.MainHook {*;}
# libxposed 新入口只登记在 META-INF/xposed/java_init.list 里靠反射加载，
# 没有 keep 会被 R8 整个裁掉，release 包 Hook 静默失效。
-keep class io.relimus.zflow.xposed.hook.ZFlowModule {*;}
-keep class io.relimus.zflow.xposed.hook.utils.HookTest {*;}
#避免对AIDL混淆
-keep class * implements android.os.IInterface {*;}

-dontwarn javax.**
