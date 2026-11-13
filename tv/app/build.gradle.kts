plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The first address the TV tries. It then looks for the server on its own
// network by itself, so this only saves a few seconds. -PserverUrl=http://host:8090
val serverUrl = providers.gradleProperty("serverUrl").getOrElse("http://smotor.local:8090")

// The Makefile stamps each build, so that a TV can tell the server's build is newer.
val buildNumber = providers.gradleProperty("buildNumber").map { it.toInt() }.getOrElse(1)
val buildName = providers.gradleProperty("buildName").getOrElse("dev")

android {
    namespace = "dev.local.smotor"
    compileSdk = 35
    // Must match what tv/Dockerfile.build installs; the SDK in the image is read-only.
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "dev.local.smotor"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = buildName
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
    }

    signingConfigs {
        // Official builds are signed with one fixed key, so that each installs
        // over the previous one. The key is not in the repository: a build made
        // without it gets Android's throwaway debug key and is a separate app.
        val officialKey = rootProject.file("debug.keystore")
        if (officialKey.exists()) {
            getByName("debug") {
                storeFile = officialKey
                storePassword = "android"
                keyAlias = "key"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        // What is installed and released: not debuggable, signed with the same key.
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }
    lint {
        checkReleaseBuilds = false
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.tv:tv-material:1.0.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
