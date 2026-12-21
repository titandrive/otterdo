plugins {
    id("com.android.application")
}

android {
    namespace = "local.opentodowidget"
    compileSdk = 37

    defaultConfig {
        applicationId = "local.opentodowidget"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sideload-only: sign release builds with the debug key so the APK installs.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // No libraries: the platform's widgets, JobScheduler, HttpURLConnection and org.json are enough.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
