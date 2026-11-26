# Keep WebView JavaScript bridge methods intact under minification
-keepattributes *Annotation*,Signature,SourceFile,LineNumberTable
-keepclassmembers class krazy.books.reader.ui.reader.viewers.WebViewJsInterface {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.artifex.mupdf.** { *; }
-keep class net.sf.sevenzipjbinding.** { *; }
-keep class com.github.axet.djvulibre.** { *; }
