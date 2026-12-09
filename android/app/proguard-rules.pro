# RadarMap R8 / ProGuard rules
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class uz.radarmap.domain.**$$serializer { *; }
-keep,includedescriptorclasses class uz.radarmap.data.**$$serializer { *; }

# Tink Ed25519 / AEAD
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**

# MapLibre Native
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.android.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Glance & Play In-App Review
-keep class androidx.glance.** { *; }
-dontwarn com.google.android.play.core.**

# Android Auto (AndroidX Car App Library 1.4.0)
-keep class androidx.car.app.** { *; }
-keep class uz.radarmap.auto.** { *; }
-keep @androidx.car.app.annotations.CarProtocol class * { *; }
-dontwarn androidx.car.app.**
