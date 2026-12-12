# MeshChat release (R8) rules. Debug builds do not use this file.
-keep class com.bitzlink.** { *; }
-keepclassmembers class com.bitzlink.** { *; }
# Tor JNI: libtor.so is loaded by name, keep its entry points.
-keepclasseswithmembernames class * {
    native <methods>;
}
# zxing (QR code, still referenced by the app).
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.barcodescanner.** { *; }
# Keep the public-room secrets class (referenced by name from code).
-keep class com.bitzlink.PublicRoomSecrets { *; }
# Keep Android entry points.
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
