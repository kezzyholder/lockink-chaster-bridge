import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// OAuth client credentials come from (in order): secrets.properties (gitignored),
// then environment variables (used by CI). They are never committed to the repo.
val secretsFile = rootProject.file("secrets.properties")
val secrets = Properties().apply {
    if (secretsFile.exists()) secretsFile.inputStream().use { load(it) }
}
fun secret(key: String, env: String): String =
    (secrets.getProperty(key) ?: System.getenv(env) ?: "").trim()

val chasterClientId = secret("CHASTER_CLIENT_ID", "CHASTER_CLIENT_ID")
val chasterClientSecret = secret("CHASTER_CLIENT_SECRET", "CHASTER_CLIENT_SECRET")

android {
    namespace = "net.lockink.bridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "net.lockink.bridge"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "1.6.0"

        buildConfigField("String", "CHASTER_CLIENT_ID", "\"$chasterClientId\"")
        buildConfigField("String", "CHASTER_CLIENT_SECRET", "\"$chasterClientSecret\"")
        buildConfigField("String", "CHASTER_REDIRECT_URI", "\"lockinkbridge://auth\"")
    }

    buildTypes {
        release {
            // Sign the public release build with the standard debug signing
            // config so the APK installs on any phone with no keystore to manage.
            // (This is a sideloaded app, not a Play Store upload — the key is not
            // a security boundary here. Keep minify off so Moshi/Retrofit
            // reflection isn't stripped.)
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures {
        viewBinding = true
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // Lifecycle + coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.3")

    // Networking (Chaster API)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-moshi:2.11.0")
    implementation("com.squareup.moshi:moshi-kotlin:1.15.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // Encrypted storage for the Chaster token
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}
