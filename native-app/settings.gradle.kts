pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack hosts usb-serial-for-android (not on Maven Central).
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "MuseCompanionNative"
include(":app")
