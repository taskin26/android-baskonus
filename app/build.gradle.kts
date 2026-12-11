plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Sunucu adresi uygulamaya gömülür. Değiştirmek için gradle.properties içindeki serverUrl.
val serverUrl = providers.gradleProperty("serverUrl").get().trimEnd('/')

// Firebase (telefonu uyandırma) ayarları google-services.json'dan; boşsa uyandırma kapalı kalır
fun firebase(key: String) = providers.gradleProperty("firebase.$key").getOrElse("")

android {
    namespace = "io.github.taskin26.baskonus"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.taskin26.baskonus"
        minSdk = 26
        targetSdk = 36
        versionCode = 21
        versionName = "5.4.0"
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
        for (key in listOf("appId", "apiKey", "projectId", "senderId")) {
            buildConfigField("String", "FIREBASE_${key.uppercase()}", "\"${firebase(key)}\"")
        }
        // Şifresiz bağlantı yalnızca yerel testte (http:// adresi verilirse) açılır
        // Emülatör testi x86_64 ister; telefonlar ARM kullanır
        ndk { abiFilters += providers.gradleProperty("abis").get().split(",") }
        manifestPlaceholders["cleartext"] = serverUrl.startsWith("http://").toString()
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Dağıtılacak APK kalıcı anahtarla ayrıca yeniden imzalanır
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // Görüntü kitaplığı sıkıştırılmış kalsın, indirme küçük olsun
    packaging { jniLibs { useLegacyPackaging = true } }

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
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.webrtc-sdk:android:144.7559.09")
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    // Firebase eski Fragment getiriyor; izin pencereleri için en az 1.3 gerekir
    implementation("androidx.fragment:fragment-ktx:1.8.6")
    testImplementation("junit:junit:4.13.2")
}
