import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Ключ DeepSeek берём из local.properties (этот файл не попадает в git).
// Нет строки DEEPSEEK_API_KEY — ключ будет пустым, его можно ввести в Настройках.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val deepSeekKey: String = localProps.getProperty("DEEPSEEK_API_KEY", "")

android {
    namespace = "com.ouou.voicerecorder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ouou.voicerecorder"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Ключ по умолчанию, если в Настройках поле пустое
        buildConfigField("String", "DEEPSEEK_API_KEY", "\"$deepSeekKey\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {

    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.recyclerview)
    // Vosk — офлайн-распознавание речи; JNA нужен ему в виде .aar (с нативными библиотеками)
    implementation(libs.vosk.android) {
        artifact { type = "aar" }
        isTransitive = false
    }
    implementation(libs.jna) {
        artifact { type = "aar" }
        isTransitive = false
    }
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}