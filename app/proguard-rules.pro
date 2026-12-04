# Bez zaciemniania: czytelne błędy, a kod i tak jest publiczny.
-dontobfuscate

# Biblioteki korzystające z refleksji lub kodu natywnego zostają w całości.
-keep class com.sun.mail.** { *; }
-keep class com.sun.activation.** { *; }
-keep class javax.mail.** { *; }
-keep class javax.activation.** { *; }
-keep class myjava.awt.datatransfer.** { *; }
-keep class org.apache.harmony.** { *; }
-keep class org.videolan.** { *; }
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }

# Mosty JavaScript w ukrytych WebView.
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }

# Klasy z desktopowej Javy, których na Androidzie nie ma i które nie są używane.
-dontwarn java.awt.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn javax.security.**
-dontwarn javax.naming.**
-dontwarn jdk.dynalink.**
-dontwarn org.mozilla.**
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.annotations.**
-dontwarn com.google.errorprone.annotations.**
