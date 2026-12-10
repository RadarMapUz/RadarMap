# RadarMap R8 / ProGuard rules
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# kotlinx.serialization
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class uz.radarmap.** { *; }
-keep,includedescriptorclasses class uz.radarmap.**$$serializer { *; }
-keepclassmembers class uz.radarmap.** {
    *** Companion;
}

# Tink Ed25519 / AEAD (keep keyset protos, AEAD, Ed25519 signature, internals, and Android Keystore integration)
-keep class com.google.crypto.tink.proto.** { *; }
-keep class com.google.crypto.tink.shaded.protobuf.** { *; }
-keep class com.google.crypto.tink.aead.** { *; }
-keep class com.google.crypto.tink.signature.** { *; }
-keep class com.google.crypto.tink.internal.** { *; }
-keep class com.google.crypto.tink.integration.android.** { *; }
-keep class com.google.crypto.tink.subtle.Ed25519* { *; }
-keep class com.google.crypto.tink.KeyTemplates { *; }
-keep class com.google.crypto.tink.RegistryConfiguration { *; }
-dontwarn com.google.crypto.tink.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**

# MapLibre Native (AAR ships consumer rules; reinforce JNI hooks and @Keep members)
-keepclasseswithmembernames,includedescriptorclasses class org.maplibre.android.** {
    native <methods>;
}
-keep @androidx.annotation.Keep class org.maplibre.** { *; }
-keepclassmembers class org.maplibre.** {
    @androidx.annotation.Keep *;
}
-keep class org.maplibre.android.http.** { *; }
-keep class org.maplibre.android.module.http.** { *; }
-keep class org.maplibre.android.storage.** { *; }
-keep class org.maplibre.android.offline.** { *; }
-keep class org.maplibre.android.maps.NativeMapView { *; }
-keep class org.maplibre.android.maps.Image { *; }
-keep class org.maplibre.android.maps.renderer.** { *; }
-keep class org.maplibre.android.style.sources.** { *; }
-keep class org.maplibre.android.style.layers.** { *; }
-keep class org.maplibre.android.style.expressions.** { *; }
-keep class org.maplibre.android.style.types.** { *; }
-keep class org.maplibre.android.geometry.** { *; }
-keep class org.maplibre.android.camera.CameraPosition { *; }
-keep class org.maplibre.android.snapshotter.MapSnapshotter { *; }
-keep class org.maplibre.android.snapshotter.MapSnapshot { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.android.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Glance AppWidgets & Play In-App Review
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver {
    public <init>();
}
-keep class uz.radarmap.widgets.RadarCommuteWidgetReceiver { *; }
-keep class uz.radarmap.widgets.RadarStatsWidgetReceiver { *; }
-keep class uz.radarmap.widgets.StartTripWidgetReceiver { *; }
-dontwarn com.google.android.play.core.**

# Android Auto (AndroidX Car App Library 1.4.0)
-keep class * extends androidx.car.app.CarAppService { *; }
-keep class uz.radarmap.auto.RadarCarAppService { *; }
-keep class uz.radarmap.auto.RadarCarSession { *; }
-keep @androidx.car.app.annotations.CarProtocol class * { *; }
-dontwarn androidx.car.app.**

# Strip verbose, debug, and info logs from Release bytecode (keep Log.w / Log.e)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
