plugins {
    id("com.android.application")
}

// The app has the version of the server it's released with: -PappVersion=1.2.3 or 1.2.3-rc.1.
// The code Android compares grows with it, and a release candidate comes before its release.
val appVersion = providers.gradleProperty("appVersion").getOrElse("0.0.0")

fun versionCodeOf(version: String): Int {
    val match = Regex("""(\d+)\.(\d+)\.(\d+)(?:-rc\.(\d+))?""").matchEntire(version)
        ?: error("appVersion must look like 1.2.3 or 1.2.3-rc.1, not $version")
    val (major, minor, patch, candidate) = match.destructured
    val last = if (candidate.isEmpty()) 99 else candidate.toInt()
    check(minor.toInt() < 100 && patch.toInt() < 100 && last in 1..99) { "$version has a number over its limit" }
    return maxOf(1, major.toInt() * 1_000_000 + minor.toInt() * 10_000 + patch.toInt() * 100 + last)
}

// Where the release's key is. Without it (on a computer, or in a pull request), the release
// build comes out unsigned.
val keystore = providers.environmentVariable("ANDROID_KEYSTORE").orNull

android {
    // The code is the same in every Castle app; what tells them apart is the
    // application id, the manifest and the resources.
    namespace = "br.dev.castle.shell"
    compileSdk = 37

    defaultConfig {
        applicationId = "br.dev.castle.paperanger"
        minSdk = 29
        targetSdk = 37
        versionCode = versionCodeOf(appVersion)
        versionName = appVersion
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
                keyAlias = defaultConfig.applicationId!!.substringAfterLast('.')
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            // Installs next to the released app.
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        localeFilters += listOf("en", "pt")
    }

    lint {
        warningsAsErrors = true
        // Updates are made on purpose, not because a new version came out.
        disable += listOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.1")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.webkit:webkit:1.18.0")
    testImplementation("junit:junit:4.13.2")
}
