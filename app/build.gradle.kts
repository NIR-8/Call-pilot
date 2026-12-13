plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val pickupSigningEnabled = System.getenv("PICKUP_SIGNING_ENABLED") == "true"

android {
    namespace = "com.pickup.app"
    if (pickupSigningEnabled) {
        signingConfigs {
            create("pickupPrivate") {
                storeFile = file(System.getenv("PICKUP_KEYSTORE_PATH") ?: error("PICKUP_KEYSTORE_PATH is required"))
                storeType = "PKCS12"
                storePassword = System.getenv("PICKUP_KEYSTORE_PASSWORD") ?: error("PICKUP_KEYSTORE_PASSWORD is required")
                keyAlias = System.getenv("PICKUP_KEY_ALIAS") ?: error("PICKUP_KEY_ALIAS is required")
                keyPassword = System.getenv("PICKUP_KEY_PASSWORD") ?: error("PICKUP_KEY_PASSWORD is required")
            }
        }
    }
    compileSdk = 36
    defaultConfig {
        applicationId = "com.pickup.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1000 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1.7." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    buildTypes {
        getByName("debug") {
            // CI main-branch releases use the private repository signing key.
            // PR/local builds use Gradle's ephemeral default debug key.
            if (pickupSigningEnabled) signingConfig = signingConfigs.getByName("pickupPrivate")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { implementation("androidx.core:core-ktx:1.13.1") }
