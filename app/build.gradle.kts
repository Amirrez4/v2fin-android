import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun propOrEnv(key: String, default: String = ""): String {
    return (localProps.getProperty(key) ?: System.getenv(key) ?: default).replace("\"", "\\\"")
}

android {
    namespace = "com.v2fin.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.v2fin.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "2.3.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        buildConfigField("String", "APP_VERSION", "\"2.3.1\"")
        val bootstrapKeyHex = (
            localProps.getProperty("V2FIN_BOOTSTRAP_KEY_HEX")
                ?: System.getenv("V2FIN_BOOTSTRAP_KEY_HEX")
                ?: ""
            ).trim()
        buildConfigField("String", "BOOTSTRAP_KEY_HEX", "\"$bootstrapKeyHex\"")
    }

    signingConfigs {
        create("v2fin") {
            val ksPath = propOrEnv("V2FIN_KEYSTORE_PATH", System.getProperty("user.home") + "/.android/v2fin-upload.jks")
            val ksPass = propOrEnv("V2FIN_KEYSTORE_PASS")
            val kAlias = propOrEnv("V2FIN_KEY_ALIAS", "v2fin")
            val kPass = propOrEnv("V2FIN_KEY_PASS")
            val ksFile = file(ksPath)
            if (ksFile.exists() && ksPass.isNotBlank() && kPass.isNotBlank()) {
                storeFile = ksFile
                storePassword = ksPass
                keyAlias = kAlias
                keyPassword = kPass
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("direct") {
            dimension = "distribution"
            val apiBase = propOrEnv("V2FIN_API_BASE_URL", "https://tarazyar.top")
            val portalBase = propOrEnv("V2FIN_PORTAL_BASE_URL", "https://tarazyar.top/portal")
            val tgBot = propOrEnv("V2FIN_TELEGRAM_BOT", "v2Fin_bot")
            buildConfigField("String", "FLAVOR_NAME", "\"direct\"")
            buildConfigField("boolean", "ENABLE_DEFAULT_DIAGNOSTICS", "true")
            buildConfigField("String", "DEFAULT_API_BASE_URL", "\"$apiBase\"")
            buildConfigField("String", "PORTAL_BASE_URL", "\"$portalBase\"")
            buildConfigField("String", "TELEGRAM_BOT_USERNAME", "\"$tgBot\"")
        }
        create("foss") {
            dimension = "distribution"
            applicationIdSuffix = ".foss"
            versionNameSuffix = "-foss"
            // F-Droid compliant: opt-in diagnostics default OFF, no private endpoints committed
            val apiBase = propOrEnv("V2FIN_FOSS_API_BASE_URL", "https://api.example.invalid")
            val portalBase = propOrEnv("V2FIN_FOSS_PORTAL_BASE_URL", "https://example.invalid/portal")
            val tgBot = propOrEnv("V2FIN_FOSS_TELEGRAM_BOT", "")
            buildConfigField("String", "FLAVOR_NAME", "\"foss\"")
            buildConfigField("boolean", "ENABLE_DEFAULT_DIAGNOSTICS", "false")
            buildConfigField("String", "DEFAULT_API_BASE_URL", "\"$apiBase\"")
            buildConfigField("String", "PORTAL_BASE_URL", "\"$portalBase\"")
            buildConfigField("String", "TELEGRAM_BOT_USERNAME", "\"$tgBot\"")
        }
    }

    buildTypes {
        val v2finSigning = signingConfigs.getByName("v2fin")
        getByName("debug") {
            if (v2finSigning.storeFile?.exists() == true) {
                signingConfig = v2finSigning
            }
        }
        release {
            isMinifyEnabled = false
            if (v2finSigning.storeFile?.exists() == true) {
                signingConfig = v2finSigning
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.google.zxing:core:3.5.3")

    // Room persistence
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.room:room-testing:$roomVersion")

    // Instrumentation testing
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.room:room-testing:$roomVersion")
    androidTestImplementation("androidx.work:work-testing:2.10.0")
}

tasks.withType<Test>().configureEach {
    val homeTrustStore = file(System.getProperty("user.home") + "/cacerts.jks")
    if (homeTrustStore.exists()) {
        systemProperty("javax.net.ssl.trustStore", homeTrustStore.absolutePath)
        systemProperty("javax.net.ssl.trustStorePassword", "changeit")
    }
}
