plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.mactidar.mail"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.mactidar.mail"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        manifestPlaceholders["label"] = "Mac Tidar Mail"
        // Only what the encryption library is built for: elsewhere the app would install and then fail.
        ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        buildConfigField("boolean", "SAMPLE", "false")
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["label"] = "Mail (debug)"
            buildConfigField("boolean", "SAMPLE", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // For trying on real phones before there's a Google Play account. Built like the release, but
        // signed with this computer's own test key, so it installs beside the store version later on.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            manifestPlaceholders["label"] = "Mail Preview"
            buildConfigField("boolean", "SAMPLE", "true")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Amplify uses java.time on older Android versions.
        isCoreLibraryDesugaringEnabled = true
    }
    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/**") }
}

dependencies {
    implementation(project(":ui"))
    implementation(libs.activity.compose)
    implementation(libs.androidx.fragment)
    implementation(libs.amplify.auth)
    coreLibraryDesugaring(libs.desugar)
}
