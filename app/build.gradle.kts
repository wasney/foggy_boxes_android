plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersionName = "1.1.0"
val appVersionCode = 5

val envKeystorePath = System.getenv("FOGGY_BOXES_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val envStorePassword = System.getenv("FOGGY_BOXES_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val envKeyAlias = System.getenv("FOGGY_BOXES_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val envKeyPassword = System.getenv("FOGGY_BOXES_KEY_PASSWORD")?.takeIf { it.isNotBlank() }

val bundledKeystoreFile = project.file("foggy_boxes.jks")
val activeKeystoreFile = when {
    envKeystorePath != null && file(envKeystorePath).exists() -> file(envKeystorePath)
    bundledKeystoreFile.exists() -> bundledKeystoreFile
    else -> null
}

val activeStorePassword = envStorePassword ?: "foggyboxes"
val activeKeyAlias = envKeyAlias ?: "foggyboxes"
val activeKeyPassword = envKeyPassword ?: "foggyboxes"

android {
    namespace = "com.wasney.foggyboxes"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wasney.foggyboxes"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        buildConfigField("String", "GITHUB_OWNER", "\"wasney\"")
        buildConfigField("String", "GITHUB_REPO", "\"foggy_boxes_android\"")
    }

    signingConfigs {
        if (activeKeystoreFile != null) {
            create("release") {
                storeFile = activeKeystoreFile
                storePassword = activeStorePassword
                keyAlias = activeKeyAlias
                keyPassword = activeKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (activeKeystoreFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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
        buildConfig = true
    }

    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val suffix = if (variant.buildType.name == "debug") "-debug" else ""
            outputImpl.outputFileName = "FoggyBoxes-v${variant.versionName}${suffix}.apk"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.android.gms:play-services-nearby:19.5.1")
    implementation("io.github.webrtc-sdk:android:144.7559.09")
}
