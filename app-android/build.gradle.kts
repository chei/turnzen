// AGP 9 compiles Kotlin itself ("built-in Kotlin"), so the kotlin-android plugin is not
// applied here. Only the Compose compiler plugin is needed on top.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// `./gradlew :app-android:assembleDebug -Pturnzen.fakeServer=true` builds a debug APK that
// talks to the in-memory demo server instead of DGS (useful on an emulator without an account).
val useFakeServer = providers.gradleProperty("turnzen.fakeServer").orNull == "true"

// The OGS OAuth application's client id, registered under the maintainer's OGS account.
// Public by design: the sign-in uses PKCE, so there is no secret to keep. A fork registering
// its own application can override it with `-Pturnzen.ogsClientId=...`.
val ogsClientId = providers.gradleProperty("turnzen.ogsClientId").orNull ?: "yK58MvJ9o8FP75ri6Z6sv1PS8jLBIODWIKAXXmpz"

// The release workflow passes the tag's version (`-Pturnzen.version=0.2.0` for tag v0.2.0), so
// the APK's versionName matches the GitHub release Obtainium compares it with. versionCode is
// derived from it (major * 10000 + minor * 100 + patch), so every newer tag installs as an
// update. Local and CI builds keep 0.1.0.
val appVersion = providers.gradleProperty("turnzen.version").orNull ?: "0.1.0"
val appVersionCode =
    appVersion.split(".").map { it.toInt() }.let { (major, minor, patch) ->
        require(minor < 100 && patch < 100) { "turnzen.version parts after the first must be below 100" }
        major * 10000 + minor * 100 + patch
    }

// Debug and preview builds install as io.github.chei.turnzen.dev, an app of their own. The
// bare id is kept for the Play build, which is signed with another key: under one id Android
// would refuse to install one over the other, and a tester would have to uninstall first.
val devIdSuffix = ".dev"

android {
    namespace = "dev.turnzen.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.chei.turnzen"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        manifestPlaceholders["appLabel"] = "Turnzen"
        manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher"
        // The live app icon's variants are this followed by the number of stones.
        manifestPlaceholders["liveIcon"] = "@mipmap/ic_launcher_live_"

        // Public project links shown on the Settings screen.
        buildConfigField("String", "SOURCE_URL", "\"https://github.com/chei/turnzen\"")
        buildConfigField("String", "OGS_CLIENT_ID", "\"$ogsClientId\"")
    }

    // Turnzen is English only, so the libraries' own translations are left out (~190 KB).
    // A translation of Turnzen must add its language here, or its values-xx folder is dropped.
    androidResources {
        localeFilters += listOf("en")
    }

    // Debug builds are signed with a key committed to the repo rather than each machine's own
    // ~/.android/debug.keystore, so an APK from CI and one from any laptop are the same app to
    // Android and install over each other, keeping the app's data. The key signs nothing but
    // test builds of Turnzen, so publishing it costs nothing; release signing stays out of the
    // repo. See app-android/signing/README.md.
    signingConfigs {
        getByName("debug") {
            storeFile = file("signing/turnzen-debug.keystore")
            storePassword = "android"
            keyAlias = "turnzen-debug"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "USE_FAKE_SERVER", useFakeServer.toString())
            signingConfig = signingConfigs.getByName("debug")
            // The demo is an app of its own, installed beside the real one. Under the same id
            // and key a real build installed over it took over its data: the demo's game
            // lists, against which every real game counted as just begun.
            if (useFakeServer) {
                applicationIdSuffix = ".demo"
                manifestPlaceholders["appLabel"] = "Turnzen demo"
                // The same board on a blue ground, to tell the two apart on the home screen.
                manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher_demo"
                manifestPlaceholders["liveIcon"] = "@mipmap/ic_launcher_demo_live_"
            } else {
                applicationIdSuffix = devIdSuffix
                manifestPlaceholders["appLabel"] = "Turnzen dev"
            }
        }
        release {
            buildConfigField("boolean", "USE_FAKE_SERVER", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // The release build, shrunk by R8 (~2.5 MB against the debug build's ~16 MB), signed
        // with the shared test key so it installs over a debug build and keeps its sign-ins.
        // This is what the GitHub releases (Obtainium) carry: a development build, not the
        // public app.
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = devIdSuffix
            manifestPlaceholders["appLabel"] = "Turnzen dev"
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
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // The UI depends on the server-agnostic interfaces. The concrete DGS and OGS clients are
    // only referenced from the app's composition root (AppContainer), never from screens.
    implementation(project(":core-goserver"))
    implementation(project(":core-game"))
    implementation(project(":core-dgs"))
    implementation(project(":core-ogs"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    // Custom Tabs, for the OGS sign-in page (see AccountPanels).
    implementation(libs.androidx.browser)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.security.crypto)
    // Notifications: the background check, and knowing whether the app is on screen.
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.lifecycle.process)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
