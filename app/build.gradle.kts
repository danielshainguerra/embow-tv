import java.io.File
import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.embow.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.embow.tv"
        minSdk = 23
        targetSdk = 34

        versionCode = 1
        versionName = "1.0.0"

        // Never ship the template placeholders again: an APK built without
        // these variables called a nonexistent Supabase host and the pairing
        // screen sat on an empty white box (found live, 2026-12-27). CI
        // provides both variables from the repository secrets.
        val supabaseUrl = System.getenv("SUPABASE_URL")?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "SUPABASE_URL is not set. Export SUPABASE_URL and SUPABASE_ANON_KEY " +
                    "(the EMBOW project's public client config) before building; " +
                    "building with placeholder values is refused."
            )
        val supabaseAnonKey = System.getenv("SUPABASE_ANON_KEY")?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "SUPABASE_ANON_KEY is not set. Export SUPABASE_URL and SUPABASE_ANON_KEY " +
                    "(the EMBOW project's public client config) before building; " +
                    "building with placeholder values is refused."
            )

        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
    }

    signingConfigs {
        create("release") {
            // 1) Local option (keystore.properties)
            val keystorePropertiesFile = rootProject.file("keystore.properties")

            if (keystorePropertiesFile.exists()) {
                val props = Properties()
                FileInputStream(keystorePropertiesFile).use { props.load(it) }

                // keystore.properties should contain:
                // storeFile=release.jks
                // storePassword=...
                // keyAlias=...
                // keyPassword=...
                val storeFilePath = (props["storeFile"] as? String).orEmpty()

                if (storeFilePath.isNotBlank()) {
                    storeFile = file(storeFilePath)
                    storePassword = (props["storePassword"] as? String).orEmpty()
                    keyAlias = (props["keyAlias"] as? String).orEmpty()
                    keyPassword = (props["keyPassword"] as? String).orEmpty()
                }
            } else {
                // 2) CI option (env vars)
                val keystorePath = System.getenv("KEYSTORE_PATH")
                    ?: System.getenv("KEYSTORE_FILE") // legacy/alternate name

                if (!keystorePath.isNullOrBlank()) {
                    storeFile = File(keystorePath)
                    storePassword = System.getenv("KEYSTORE_PASSWORD").orEmpty()
                    keyAlias = System.getenv("KEY_ALIAS").orEmpty()
                    keyPassword = System.getenv("KEY_PASSWORD").orEmpty()
                }
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            signingConfig = signingConfigs.getByName("release")
        }

        getByName("debug") {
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
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.leanback:leanback:1.0.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    implementation("androidx.media3:media3-exoplayer:1.2.0")
    implementation("androidx.media3:media3-ui:1.2.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.2.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")

    implementation("com.google.zxing:core:3.5.2")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
}
