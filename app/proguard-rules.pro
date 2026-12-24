# Keep JavascriptInterface methods for WebView bridge
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
-keepattributes *Annotation*

# Keep kotlinx.serialization models
-keepattributes Signature, InnerClasses, EnclosingMethod
-keep,includedescriptorclasses class com.multiview.app.data.**$$serializer { *; }
-keepclassmembers class com.multiview.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.multiview.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
