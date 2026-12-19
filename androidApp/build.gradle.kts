import java.util.Properties

plugins {
    id("com.android.application")
}

// Public client configuration only. Provider secrets stay in their server consoles.
// Values are absent by default, so the app never initializes Firebase or sends auth requests.
val authLocal = Properties().apply {
    val file = rootProject.file("auth.local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
fun authValue(name: String): String = providers.environmentVariable(name).orNull
    ?: authLocal.getProperty(name, "")
fun quoted(value: String): String {
    require(value.length <= 512 && value.matches(Regex("[A-Za-z0-9_.:-]*"))) { "Invalid public auth configuration" }
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

val authEmulator = providers.gradleProperty("photoMitraAuthEmulator").orNull == "true"
val friendEmulator = providers.gradleProperty("photoMitraFriendEmulator").orNull == "true"
require(!friendEmulator || authEmulator) { "The friend emulator requires the isolated Auth emulator build." }
fun flag(name: String): Boolean {
    val value = authValue(name)
    require(value in setOf("", "true", "false")) { "Invalid Photo Mitra boolean configuration" }
    return value == "true"
}

val liveAuth = flag("PHOTO_MITRA_LIVE_AUTH_ENABLED")
val phoneAuth = flag("PHOTO_MITRA_PHONE_AUTH_ENABLED")
val connectedMetadata = flag("PHOTO_MITRA_CONNECTED_METADATA_ENABLED")
val connectedDeletion = flag("PHOTO_MITRA_CONNECTED_DELETION_ENABLED")
val environment = authValue("PHOTO_MITRA_ENVIRONMENT").ifEmpty { "development" }
require(environment in setOf("development", "staging", "production")) { "Invalid Photo Mitra environment" }
require(!authEmulator || (!liveAuth && environment == "development")) {
    "Local authentication requires development configuration."
}
require(!phoneAuth || liveAuth) { "Phone authentication requires explicit live configuration." }
require(!connectedMetadata || liveAuth) { "Connected metadata requires an approved Firebase project." }
require(!connectedDeletion || connectedMetadata) { "Connected deletion requires the approved HTTPS provider." }
if (liveAuth) {
    val project = Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")
    val staging = authValue("PHOTO_MITRA_STAGING_PROJECT_ID")
    val production = authValue("PHOTO_MITRA_PRODUCTION_PROJECT_ID")
    require(environment != "development" && staging != production &&
        listOf(staging, production).all { project.matches(it) && !it.startsWith("demo-") } &&
        authValue("PHOTO_MITRA_FIREBASE_PROJECT_ID") == (if (environment == "staging") staging else production) &&
        Regex("1:[0-9]+:android:[a-f0-9]+").matches(authValue("PHOTO_MITRA_FIREBASE_APPLICATION_ID")) &&
        Regex("AIza[0-9A-Za-z_-]{35}").matches(authValue("PHOTO_MITRA_FIREBASE_API_KEY"))) {
        "Live authentication requires distinct approved projects and matching Android client configuration."
    }
}

// Separate outputs keep the preview watcher pointed at the regular internal build.
if (authEmulator) layout.buildDirectory.set(layout.projectDirectory.dir("build/auth-local"))

android {
    namespace = "org.jeelunbound.photofriends"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.jeelunbound.photofriends"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1-internal"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        for (name in listOf("PHOTO_MITRA_FIREBASE_PROJECT_ID", "PHOTO_MITRA_FIREBASE_APPLICATION_ID", "PHOTO_MITRA_FIREBASE_API_KEY")) {
            buildConfigField("String", name, quoted(authValue(name)))
        }
        buildConfigField("String", "PHOTO_MITRA_ENVIRONMENT", quoted(environment))
        buildConfigField("boolean", "PHOTO_MITRA_LIVE_AUTH_ENABLED", "false")
        buildConfigField("boolean", "PHOTO_MITRA_PHONE_AUTH_ENABLED", "false")
        buildConfigField("boolean", "PHOTO_MITRA_CONNECTED_METADATA_ENABLED", "false")
        buildConfigField("boolean", "PHOTO_MITRA_CONNECTED_DELETION_ENABLED", "false")
    }

    buildFeatures { buildConfig = true }
    packaging {
        resources.merges += setOf("META-INF/DISCLAIMER", "META-INF/LICENSE", "META-INF/LICENSE.txt",
            "META-INF/NOTICE", "META-INF/NOTICE.txt")
    }

    buildTypes {
        getByName("release") {
            buildConfigField("boolean", "PHOTO_MITRA_LIVE_AUTH_ENABLED", liveAuth.toString())
            buildConfigField("boolean", "PHOTO_MITRA_PHONE_AUTH_ENABLED", phoneAuth.toString())
            buildConfigField("boolean", "PHOTO_MITRA_CONNECTED_METADATA_ENABLED", connectedMetadata.toString())
            buildConfigField("boolean", "PHOTO_MITRA_CONNECTED_DELETION_ENABLED", connectedDeletion.toString())
            if (liveAuth && environment == "staging") applicationIdSuffix = ".staging"
        }
        getByName("debug") {
            buildConfigField("boolean", "PHOTO_MITRA_AUTH_EMULATOR", authEmulator.toString())
            buildConfigField("boolean", "PHOTO_MITRA_FRIEND_EMULATOR", friendEmulator.toString())
            if (authEmulator) applicationIdSuffix = ".authlocal"
            // The isolated internal emulator is arm64; release ABI support is unchanged.
            // Internal debug device only; release retains all supplied ABIs.
            //noinspection ChromeOsAbiSupport
            ndk { abiFilters += "arm64-v8a" }
        }
    }

    if (authEmulator) sourceSets.getByName("debug").apply {
        manifest.srcFile("src/authEmulator/AndroidManifest.xml")
        res.srcDir("src/authEmulator/res")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core"))
    // Deliberate OpenCV 4.x/YuNet-2023 compatibility pin; API and arm64 ELF verified.
    //noinspection GradleDependency,NewerVersionAvailable
    implementation(libs.opencv)
    // Stable releases verified against Google's official Maven registry on 21 Nov 2026.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    "releaseImplementation"(libs.firebase.integrity)
    testImplementation(libs.junit4)
    // Instrumentation compiles web3j on a separate classpath from the app.
    androidTestImplementation(libs.bouncycastle.provider)
    androidTestImplementation("org.web3j:crypto:4.12.3") {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk18on")
        exclude(group = "io.consensys.protocols", module = "jc-kzg-4844")
        exclude(group = "io.consensys.tuweni")
    }
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.ext)
    androidTestImplementation(libs.test.automator)
}
