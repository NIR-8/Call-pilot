import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val releaseDate = LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))

val pickupSigningEnabled = System.getenv("PICKUP_SIGNING_ENABLED") == "true"

android {
    buildFeatures { buildConfig = true }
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
        buildConfigField("String", "RELEASE_DATE", "\"$releaseDate\"")
        applicationId = "com.pickup.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 1000 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1.7." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    buildTypes {
        getByName("debug")
        getByName("release") {
            if (pickupSigningEnabled) signingConfig = signingConfigs.getByName("pickupPrivate")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    testImplementation("junit:junit:4.13.2")
}
