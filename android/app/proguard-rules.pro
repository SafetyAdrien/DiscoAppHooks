# JNA + UniFFI: classes are looked up reflectively from native code
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class uniffi.discohook_core.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
