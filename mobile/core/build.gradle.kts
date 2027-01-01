import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.sqldelight)
}

val mailcrypto = rootDir.resolve("crypto-go/build/Mailcrypto.xcframework")
val sqlcipher = rootDir.resolve("vendor/SQLCipher.xcframework")

kotlin {
    applyDefaultHierarchyTemplate()
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    android {
        namespace = "com.mactidar.mail.core"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 28
        withDeviceTest { instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    }

    fun KotlinNativeTarget.nativeLibraries(slice: String) {
        compilations.getByName("main").cinterops.create("mailcrypto") {
            defFile("src/nativeInterop/cinterop/mailcrypto.def")
            compilerOpts("-F${mailcrypto.resolve(slice)}", "-fmodules")
        }
        binaries.all {
            linkerOpts("-F${mailcrypto.resolve(slice)}", "-framework", "Mailcrypto", "-lresolv")
            linkerOpts("-F${sqlcipher.resolve(slice)}", "-framework", "SQLCipher", "-rpath", sqlcipher.resolve(slice).path)
        }
    }
    iosArm64 { nativeLibraries("ios-arm64") }
    iosSimulatorArm64 { nativeLibraries("ios-arm64_x86_64-simulator") }

    sourceSets {
        commonMain.dependencies {
            api(libs.coroutines.core)
            implementation(libs.serialization.json)
            api(libs.datetime)
            implementation(libs.sqldelight.runtime)
            api(libs.ktor.core)
            implementation(libs.ktor.mock)
            implementation(libs.ksoup)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.mailcrypto.android)
            implementation(libs.sqldelight.android)
            implementation(libs.ktor.okhttp)
            implementation(libs.sqlcipher.android)
            implementation(libs.androidx.sqlite)
            implementation(libs.androidx.biometric)
            implementation(libs.androidx.fragment)
            implementation(libs.androidx.core)
        }
        iosMain.dependencies {
            implementation(libs.sqldelight.native)
            implementation(libs.ktor.darwin)
        }
        getByName("androidDeviceTest") {
            dependsOn(commonTest.get())
            resources.srcDir("../testdata")
        }
        getByName("androidDeviceTest").dependencies { implementation(libs.androidx.test.runner) }
    }
}

sqldelight {
    // SQLCipher replaces the system SQLite; linking both would silently leave mail unencrypted.
    linkSqlite.set(false)
    databases.create("MailDb") { packageName.set("com.mactidar.mail.db") }
}

// Simulator tests read the shared test data straight from the repo.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    environment("SIMCTL_CHILD_TESTDATA", rootDir.resolve("testdata").path)
    // -Precord=<folder> saves what the app sends to the server.
    providers.gradleProperty("record").orNull?.let { environment("SIMCTL_CHILD_RECORD", it) }
}
