plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "app.silverlab"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.silverlab"
        minSdk = 30   // window insets, and moving photos to the bin, came with Android 11
        targetSdk = 36
        versionCode = 8
        versionName = "0.6"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release"; targets += "silverlab" } }      // also in debug builds, which would be too slow otherwise
    }
    ndkVersion = "28.2.13676358"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }
    buildTypes {
        release {
            // Much faster than debug. Signed with the local debug key so it installs as is; use your own key to distribute it.
            isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies { testImplementation("junit:junit:4.13.2") }
