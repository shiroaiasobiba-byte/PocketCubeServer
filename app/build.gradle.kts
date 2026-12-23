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
        versionCode = 14
        versionName = "1.1.0"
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

    packaging {
        jniLibs {
            // 統合版の通信の部品（jniLibs の libdatachannel-java.so）は、別のプロセスの Java が読むので、
            // APK の中に入れたままにせず、端末のフォルダ（nativeLibraryDir）に取り出してもらう
            useLegacyPackaging = true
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
