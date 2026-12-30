plugins { id("com.android.application") version "9.5.3" }

android {
    namespace = "app.silverlab"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.silverlab"
        minSdk = 33   // live film preview needs RuntimeShader
        targetSdk = 36
        versionCode = 6
        versionName = "0.4.1"
    }
    buildTypes {
        release {
            // Much faster than debug. Signed with the local debug key so it installs as is; use your own key to distribute it.
            isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies { testImplementation("junit:junit:4.13.2") }
