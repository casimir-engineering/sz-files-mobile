// Shenzhen Friends' Android half, vendored by tools/update-friends.sh from the monorepo commit friends.lock names
// (apps/pdf/portable/friends/docs/android-embedding.md). Never edit what is under src/main: run the script again.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    // FriendsPlugin.kt is in this package and uses its R (the notification icon, the share paths).
    namespace = "com.shenzhen.friends"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // No androidx.appcompat: android/shim names AppCompatActivity ComponentActivity (a type alias).
    implementation(libs.androidx.core.ktx)
    implementation("androidx.activity:activity:1.11.0")
}
