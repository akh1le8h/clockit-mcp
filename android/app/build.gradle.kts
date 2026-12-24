plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.ksp)
}

// A signing key of the owner's own, from repository secrets. Without it, the usual debug key.
val signing = listOf("CLOCKIT_KEYSTORE", "CLOCKIT_KEYSTORE_PASSWORD", "CLOCKIT_KEY_ALIAS", "CLOCKIT_KEY_PASSWORD")
    .map { providers.environmentVariable(it).orNull?.takeIf(String::isNotBlank) }

android {
    namespace = "dev.clockit.app"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        applicationId = "dev.clockit.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 1
        versionName = "0.1.1"
    }
    if (signing.all { it != null }) {
        signingConfigs.getByName("debug") {
            storeFile = file(signing[0]!!)
            storePassword = signing[1]
            keyAlias = signing[2]
            keyPassword = signing[3]
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = false; abortOnError = true }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":ui"))
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime)
    implementation(libs.datastore)
    implementation(libs.okhttp)
    implementation(libs.zxing)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.work.testing)
    testImplementation(libs.mockwebserver)
}
