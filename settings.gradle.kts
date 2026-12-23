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
    }
}

rootProject.name = "ISHTARLink"
include(":app")
// UVCAndroid 1.0.13, patched for ISHTAR Link (uvccamera/README.md)
include(":uvccamera")
