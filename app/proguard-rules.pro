# Release builds are shrunk and optimised, not renamed: code that is found by name (JavaScript bridges, native
# libraries, Lua, reflection in the SDKs below) keeps working, and crash reports stay readable.
-dontobfuscate

# Autom8 itself: JavaScript interfaces, native methods, AIDL services started by class name, Lua bridges.
-keep class dev.autom8.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions,SourceFile,LineNumberTable
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

# Lua (JNI calls back into Java by name).
-keep class party.iroiro.luajava.** { *; }
# Code editor and its TextMate grammars (loaded by reflection and JSON).
-keep class io.github.rosemoe.** { *; }
-keep class org.eclipse.tm4e.** { *; }
-keep class org.joni.** { *; }
-keep class org.jcodings.** { *; }
-keep class com.google.gson.** { *; }
# Anthropic SDK: Jackson and Kotlin reflection.
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keep class kotlin.Metadata { *; }
-keep class kotlin.reflect.** { *; }
# Mail.
-keep class com.sun.mail.** { *; }
-keep class javax.mail.** { *; }
-keep class javax.activation.** { *; }
-keep class com.sun.activation.** { *; }
-keep class myjava.awt.datatransfer.** { *; }
# ML Kit and Play services components are created by name from the manifest.
-keep class com.google.mlkit.** { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
-keep class com.google.android.gms.internal.mlkit_** { *; }
# App Functions: generated inventories are looked up by name.
-keep class androidx.appfunctions.** { *; }
# On-device models (JNI).
-keep class com.google.ai.edge.litert.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class ai.onnxruntime.** { *; }
# Shizuku (binder interfaces by name).
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
# GitHub build: adb client and its TLS.
-keep class io.github.muntashirakon.** { *; }
-keep class org.conscrypt.** { *; }
-keep class org.bouncycastle.** { *; }

-dontwarn **
