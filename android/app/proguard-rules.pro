# Keep WebRTC JNI classes (the AAR already ships consumer rules; this is a safe fallback).
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
