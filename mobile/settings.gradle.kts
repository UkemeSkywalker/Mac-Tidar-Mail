pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        // The encryption library built by crypto-go/build.sh, and nothing else, comes from here.
        exclusiveContent {
            forRepository { maven(rootDir.resolve("crypto-go/build/m2")) }
            filter { includeGroup("com.mactidar.mail.native") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "mactidar-mail"
include(":core", ":ui", ":androidApp")
