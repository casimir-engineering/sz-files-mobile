// com.intuition.updates, copied byte for byte from SZ Cast: release.sh refuses to publish if these files change
// without a new end-to-end updater check (updater-tested.sha256). Do not edit the Java files here.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.intuition.updates"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false }
}
