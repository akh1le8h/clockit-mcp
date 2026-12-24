import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
}

// Compose needs a minor SDK level to compile against, which `compileSdk = 37` in a module can't say.
val sdk = libs.versions.compileSdk.get().toInt()
val sdkMinor = libs.versions.compileSdkMinor.get().toInt()
subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationAndroidComponentsExtension> {
            finalizeDsl { it.compileSdk { version = release(sdk) { minorApiLevel = sdkMinor } } }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryAndroidComponentsExtension> {
            finalizeDsl { it.compileSdk { version = release(sdk) { minorApiLevel = sdkMinor } } }
        }
    }
}
