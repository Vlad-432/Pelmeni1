plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.cryptoscr.pro"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cryptoscr.pro"
        minSdk = 26
        targetSdk = 34
        // растёт с каждой сборкой, чтобы новая версия ставилась поверх старой
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0"
        // Пусто = интерфейс из assets/index.html.
        // Адрес страницы (https://...) = интерфейс грузится онлайн, правки без пересборки APK.
        buildConfigField("String", "UI_URL", "\"\"")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("release.keystore")
            storePassword = "cryptoscr"
            keyAlias = "cryptoscr"
            keyPassword = "cryptoscr"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    // Интерфейс = ваша папка www (там ваш index.html), без копирования файла
    sourceSets { getByName("main") { assets.setSrcDirs(listOf("../www")) } }

    buildFeatures { buildConfig = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
