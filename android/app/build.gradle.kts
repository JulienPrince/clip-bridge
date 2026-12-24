plugins { id("com.android.application") }

android {
    namespace = "dev.clipbridge.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.clipbridge.app"
        minSdk = 34
        targetSdk = 37
        versionCode = 6
        versionName = "0.5.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Usage personnel : clé locale de ce Mac (~/.android/debug.keystore).
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // FileProvider des images, et lecteur de QR code qui ne le déclare pas lui-même.
    implementation("androidx.core:core:1.15.0")
    testImplementation("junit:junit:4.13.2")
}
