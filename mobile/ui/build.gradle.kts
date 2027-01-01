import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.compose)
    alias(libs.plugins.compose.compiler)
}

val mailcrypto = rootDir.resolve("crypto-go/build/Mailcrypto.xcframework")
val sqlcipher = rootDir.resolve("vendor/SQLCipher.xcframework")

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    android {
        namespace = "com.mactidar.mail.ui"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 28
        androidResources.enable = true
    }

    // The app links Mailcrypto and SQLCipher itself, so this framework only has to know about them.
    fun KotlinNativeTarget.mailUi(slice: String) = binaries.framework {
        baseName = "MailUI"
        isStatic = true
        export(project(":core"))
        linkerOpts("-F${mailcrypto.resolve(slice)}", "-F${sqlcipher.resolve(slice)}")
    }
    iosArm64 { mailUi("ios-arm64") }
    iosSimulatorArm64 { mailUi("ios-arm64_x86_64-simulator") }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.resources)
        }
        androidMain.dependencies {
            implementation(libs.activity.compose)
            implementation(libs.androidx.fragment)
            implementation(libs.androidx.core)
            implementation(libs.androidx.webkit)
        }
    }
}

compose.resources { packageOfResClass = "com.mactidar.mail.ui.res" }
