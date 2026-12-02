# Moshi / Retrofit models are accessed reflectively.
-keep class net.lockink.bridge.chaster.** { *; }
-keepclassmembers class * { @com.squareup.moshi.* <fields>; }
-dontwarn okhttp3.**
-dontwarn okio.**
