# Görüntülü arama kitaplığı bu sınıfları C++ tarafından adıyla arar
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
-keep class J.** { *; }
-keepclasseswithmembers,includedescriptorclasses class * { native <methods>; }
-dontwarn org.webrtc.**
-dontwarn org.jni_zero.**
