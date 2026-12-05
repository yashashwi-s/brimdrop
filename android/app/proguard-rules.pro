# =============================================================================
# Brimdrop Android Release ProGuard / R8 Rules
# =============================================================================

# Keep generated UniFFI bindings, FFI converters, structures, and JNA direct mappings
-keep class uniffi.brimdrop_ffi.** { *; }
-keep interface uniffi.brimdrop_ffi.** { *; }
-keep enum uniffi.brimdrop_ffi.** { *; }

# Keep JNA runtime classes, Structure subclasses, Callbacks, and native methods
-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * extends com.sun.jna.Structure {
    public *;
    protected *;
    <fields>;
    <methods>;
}
-keepclassmembers class * extends com.sun.jna.Structure {
    public *;
    protected *;
    <fields>;
    <methods>;
}
-keep @com.sun.jna.Structure$FieldOrder class * { *; }

# Keep all JNI / JNA native methods
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Preserve JNA annotations & Kotlin metadata needed by reflection/Structure field ordering
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Keep Android service/worker/receiver components and JNI bridge
-keep class com.brimdrop.android.service.** { *; }
-keep class com.brimdrop.android.bridge.AndroidJniBridge { *; }

# JNA optional AWT/Desktop classes that do not exist on Android
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn com.sun.jna.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
