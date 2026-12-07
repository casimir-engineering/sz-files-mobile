import org.gradle.kotlin.dsl.support.serviceOf

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.intuition.szfiles.remote"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// BouncyCastle's bcpkix and bcutil (sshj needs them for PEM keys) ship the same META-INF files as bcprov, which
// the app's packaging would reject. They are repacked here without META-INF so :app needs no packaging rule.
val bcRepack: Configuration by configurations.creating { isTransitive = false }
val bcRepackJar = tasks.register<Jar>("bcRepackJar") {
    archiveFileName.set("bc-pkix-util.jar")
    destinationDirectory.set(layout.buildDirectory.dir("bc-repack"))
    val ops = project.serviceOf<ArchiveOperations>()
    from(bcRepack.elements.map { files -> files.map { ops.zipTree(it.asFile) } }) { exclude("META-INF/**") }
}

dependencies {
    bcRepack("org.bouncycastle:bcpkix-jdk18on:1.87")
    bcRepack("org.bouncycastle:bcutil-jdk18on:1.87")
    implementation(files(bcRepackJar))
    implementation(project(":core"))
    implementation(libs.androidx.activity.compose)
    // Libraries only this module uses: full coordinates here, not in the shared catalog.
    implementation("com.hierynomus:sshj:0.41.2") {              // SFTP
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk18on")
    }
    implementation("commons-net:commons-net:3.11.1")             // FTP, FTPS
    implementation("com.squareup.okhttp3:okhttp:4.12.0")         // WebDAV, Nextcloud login
    implementation("com.hierynomus:smbj:0.15.0")                 // SMB 2/3
    implementation("com.rapid7.client:dcerpc:0.12.13")            // SMB share list
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")     // full BouncyCastle for sshj/smbj (Android's is cut down)
}
