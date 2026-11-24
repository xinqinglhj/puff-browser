# R8 保底规则：页面 JS 桥必须按原名保留，否则 addJavascriptInterface 调不到
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.felix021.puff.browser.NativeBridge { *; }

# WebView 的回调由系统反射调用
-keep class * extends android.webkit.WebViewClient { *; }
-keep class * extends android.webkit.WebChromeClient { *; }
