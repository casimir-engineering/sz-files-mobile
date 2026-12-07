plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// -PidSuffix=<name> installs side by side: com.intuition.szfiles.<name>, labelled "SZ Files <name>".
val idSuffix: String = providers.gradleProperty("idSuffix").orNull?.trim().orEmpty()
require(idSuffix.matches(Regex("[a-z0-9_]*"))) { "idSuffix must be lower-case letters, digits or _: $idSuffix" }

android {
    namespace = "com.intuition.szfiles"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.intuition.szfiles" + (if (idSuffix.isEmpty()) "" else ".$idSuffix")
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = providers.gradleProperty("szfilesVersionCode").get().toInt()
        versionName = providers.gradleProperty("szfilesVersionName").get()
        manifestPlaceholders["appLabel"] = "SZ Files" + (if (idSuffix.isEmpty()) "" else " $idSuffix")
        buildConfigField("String", "ID_SUFFIX", "\"$idSuffix\"")
    }

    // Every build is signed with this Mac's debug key, the key SZ Cast and SZ Tunnel use, so the updater can
    // install a release over a debug build and the other way round.
    signingConfigs {
        create("sz") {
            storeFile = file(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("sz")
        }
        release {
            signingConfig = signingConfigs.getByName("sz")
            isMinifyEnabled = true
            isShrinkResources = true
            // ONNX Runtime and SQLite ship native code per ABI: phones and tablets people use are arm64.
            ndk { abiFilters += "arm64-v8a" }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":updates"))
    // Feature modules: found at run time through their manifest meta-data, never named in :app code.
    implementation(project(":local"))
    implementation(project(":index"))
    implementation(project(":remote"))
    implementation(project(":friends"))
    implementation(project(":agents"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.compose.ui.tooling.preview)

    // Libraries only the app uses: thumbnails and previews.
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-video:3.3.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    debugImplementation(libs.compose.ui.tooling)
}
