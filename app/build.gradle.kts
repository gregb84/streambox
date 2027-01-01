import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** The blank app that panel/builder turns into apps for other people. */
val template = project.findProperty("BRAND_TEMPLATE") == "true"

android {
    namespace = "com.streambox.player"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.streambox.player"
        minSdk = 23
        targetSdk = 36
        versionCode = 39
        versionName = "1.38"
        // The version without a panel is an app of its own, so both can be on one device. Never change its id: updates need the same one.
        val ownServers = project.findProperty("OWN_SERVERS") == "true"
        if (ownServers) applicationIdSuffix = ".own"
        if (template) applicationId = "com.streambox.brandtemplate" // The builder swaps this, the name and the pictures for the customer's.
        manifestPlaceholders["appName"] = if (template) "BrandTemplateName" else if (ownServers) "StreamBox" else "StreamBox Panel" // As shown on the device.
        manifestPlaceholders["appIcon"] = if (template) "@drawable/brand_icon" else "@drawable/icon"
        manifestPlaceholders["appBanner"] = if (template) "@drawable/brand_banner" else "@drawable/banner"
        val panelUrl = if (ownServers) "" else (project.findProperty("PANEL_URL") as String? ?: "").trim().trimEnd('/')
        buildConfigField("String", "PANEL_URL", "\"$panelUrl\"")
        buildConfigField("boolean", "OWN_SERVERS", "$ownServers")
        buildConfigField("String", "SOURCE_URL", "\"${rootProject.file("source-url.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()}\"") // Where people can get this code, as FFmpeg's licence requires.
        buildConfigField("String", "TMDB_KEY", "\"${rootProject.file("tmdb.key").takeIf { it.exists() && findProperty("OWN_SERVERS") != "true" }?.readText()?.trim().orEmpty()}\"") // For finding which show an episode belongs to. Not in the version without a panel, which anyone can download.
    }

    sourceSets["main"].java.srcDir("src/ffmpeg/java") // Not in main, because the PC version compiles that too.
    if (template) sourceSets["main"].run { res.srcDir("src/brand/res"); assets.srcDir("src/brand/assets") }

    // Without a panel there is nothing to install updates from, so it doesn't ask for that permission.
    if (project.findProperty("OWN_SERVERS") == "true") sourceSets["release"].manifest.srcFile("src/noPanel/AndroidManifest.xml")

    // keystore.properties is private and must be backed up: updates need the same key.
    val keyFile = rootProject.file("keystore.properties")
    if (keyFile.exists()) {
        val keys = Properties().apply { keyFile.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("password")
            keyAlias = keys.getProperty("alias")
            keyPassword = keys.getProperty("password")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { jniLibs.useLegacyPackaging = true } // Compressed, for a much smaller download.
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")

    val media3 = "1.9.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // FFmpeg decoders. The first half of the version has to match media3. Licensed under GPL 3; see README.
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3-0.10.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.code.gson:gson:2.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // Runs the real screens on this PC, without a device.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
