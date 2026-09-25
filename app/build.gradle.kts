import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A real keystore in signing/ signs every build type when it is present, so the
// very first install is already release-signed and a later update can never hit
// INSTALL_FAILED_UPDATE_INCOMPATIBLE. It is gitignored; there is no fallback, so a
// build without it comes out unsigned rather than silently signed with a debug key.
val signingProperties = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.wanderwildwood.komadori"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.wanderwildwood.komadori"
        minSdk = 31
        targetSdk = 36
        versionCode = 78
        versionName = "0.26.30"
    }

    val realSigningConfig = if (rootProject.file("signing/signing.keystore").exists()) {
        signingConfigs.create("real") {
            storeFile = rootProject.file("signing/signing.keystore")
            storePassword = signingProperties.getProperty("STORE_PASSWORD")
            keyAlias = signingProperties.getProperty("KEY_ALIAS")
            keyPassword = signingProperties.getProperty("KEY_PASSWORD")
        }
    } else {
        null
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            // Debug is signed with the real key so it can be installed over a release
            // build without an uninstall -- this phone refuses fresh installs, and an
            // uninstall would take the sequences with it. The cost is that the two
            // builds are otherwise indistinguishable on the phone: same id, same
            // version. This suffix is how you can tell which one you are shooting on.
            versionNameSuffix = "-debug"
            realSigningConfig?.let { signingConfig = it }
        }
        getByName("release") {
            isMinifyEnabled = false
            realSigningConfig?.let { signingConfig = it }
        }
    }

    // For BuildConfig.DEBUG, which gates the self-test hook: it must be impossible
    // for a release build to be told to take a picture by another app.
    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    testImplementation("junit:junit:4.13.2")
}
