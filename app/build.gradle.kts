plugins {
    id("com.android.application")
}

android {
    namespace = "jp.shiroai.pocketcube"
    compileSdk = 36

    defaultConfig {
        applicationId = "jp.shiroai.pocketcube"
        minSdk = 29
        targetSdk = 35
        versionCode = 7
        versionName = "1.0.0"
        ndk {
            // POCO F5 は 64bit ARM。Termux の Java も aarch64 版を使う
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Termux のパッケージ(.deb)の中身は xz 圧縮なので、それを展開するためのライブラリ
    implementation("org.tukaani:xz:1.10")
}
