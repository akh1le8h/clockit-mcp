pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "clockit"
// core is a build of its own, so it compiles and tests without the Android SDK: ./gradlew -p core test
includeBuild("core")
include(":ui", ":app")
