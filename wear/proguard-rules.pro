# Tiles and the listener services are started by the system by name.
-keep class dev.autom8.wear.** extends android.app.Service { *; }
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
