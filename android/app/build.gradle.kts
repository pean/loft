plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "io.github.pean.loft"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.github.pean.loft"
        minSdk = 37
        targetSdk = 37
        versionCode = System.getenv("LOFT_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("LOFT_VERSION_NAME") ?: "0.1.0"
    }

    // Release builds are signed with the key in these variables (see mise run android:keystore).
    val keystore = System.getenv("LOFT_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("LOFT_KEYSTORE_PASSWORD")
                keyAlias = "loft"
                keyPassword = System.getenv("LOFT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    // The made-up mail both apps test with, for the debug build's DemoActivity.
    sourceSets.getByName("debug").assets.directories.add("../../fixtures/threads")

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.okhttp)
    implementation(libs.jsoup)
    implementation(libs.commonmark)
    implementation(libs.commonmark.autolink)
    implementation(libs.commonmark.strikethrough)
    implementation(libs.commonmark.tables)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.compose.icons.core)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.coroutines.android)
    implementation(libs.play.services.auth)
    implementation(libs.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
