plugins {
    id("com.android.application") version "9.1.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "dev.rssreader.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "se.kriko.rssreader"
        minSdk = 33
        targetSdk = 37
        val buildNumber = providers.gradleProperty("internalVersionCode").orNull?.toInt()
        require(buildNumber == null || buildNumber in 2..2_100_000_000)
        versionCode = buildNumber ?: 1
        versionName = buildNumber?.let { "0.1.0-internal.$it" } ?: "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    testImplementation("junit:junit:4.13.2")
}
