# Keep the JS bridge surface reachable from WebView.
-keepclassmembers class com.aksara.soil.SoilBridge {
    @android.webkit.JavascriptInterface <methods>;
}
