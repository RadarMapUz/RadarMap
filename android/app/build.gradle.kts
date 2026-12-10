import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val signingProps = Properties().apply {
    listOf("local.properties", "keystore.properties").forEach { fileName ->
        val propsFile = rootProject.file(fileName)
        if (propsFile.isFile) {
            propsFile.inputStream().use { load(it) }
        }
    }
}

fun signingValue(propKey: String, envKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(envKey)?.takeIf { it.isNotBlank() }

val releaseKeystorePath = signingValue("radarmap.keystore.path", "RADARMAP_KEYSTORE_PATH")
val releaseKeystorePassword = signingValue("radarmap.keystore.password", "RADARMAP_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("radarmap.key.alias", "RADARMAP_KEY_ALIAS")
val releaseKeyPassword = signingValue("radarmap.key.password", "RADARMAP_KEY_PASSWORD")
val releaseKeystoreFile = releaseKeystorePath?.let { raw ->
    val candidate = file(raw)
    if (candidate.isAbsolute) candidate else rootProject.file(raw)
}?.takeIf { it.isFile }
val hasReleaseSigning = releaseKeystoreFile != null &&
    !releaseKeystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "uz.radarmap"
    compileSdk = 36

    defaultConfig {
        applicationId = "uz.radarmap.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        // PMTiles требует произвольного доступа (random-access) без сжатия внутри APK.
        noCompress += "pmtiles"
        localeFilters += listOf("ru", "uz")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:crypto"))
    implementation(project(":core:data"))
    implementation(project(":core:network"))
    implementation(project(":core:audio"))
    implementation(project(":core:location"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:map"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:map"))
    implementation(project(":feature:search"))
    implementation(project(":feature:trip"))
    implementation(project(":feature:fines"))
    implementation(project(":feature:settings"))
    implementation(project(":widgets"))
    implementation(project(":auto"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.play.app.update.ktx)

    testImplementation(libs.junit4)
}
