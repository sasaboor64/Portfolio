import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Upload-key details live in keystore.properties (never committed). Without it,
// release builds fall back to the debug key so the project still builds anywhere.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.redemption.tvremote"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.redemption.remoteplus"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "1.11"
    }

    // Two apps from one codebase:
    //  - tv:  "Remote Plus", TV remote only (the existing Play listing).
    //  - fan: "Remote Plus + Fan", TV remote plus Atomberg fan control.
    flavorDimensions += "edition"
    productFlavors {
        create("tv") {
            dimension = "edition"
            applicationId = "com.redemption.remoteplus"
            resValue("string", "app_name", "Remote Plus")
            buildConfigField("boolean", "FAN_ENABLED", "false")
        }
        create("fan") {
            dimension = "edition"
            applicationId = "com.redemption.remoteplus.fan"
            resValue("string", "app_name", "Remote Plus + Fan")
            buildConfigField("boolean", "FAN_ENABLED", "true")
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("upload") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    // Used only to create the self-signed client certificate the TV pairs with.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    testImplementation("junit:junit:4.13.2")
    // Android ships org.json; plain JVM unit tests need a real implementation.
    testImplementation("org.json:json:20240303")
}
