import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// StreamBox for Windows. It compiles the Android app's own screens and logic from ../app, and supplies its own
// player, storage and window. Build it with ../build-pc.ps1.
plugins {
    kotlin("jvm") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
    id("org.jetbrains.compose") version "1.10.0"
}

val shared = file("../app/src/main/java/com/streambox/player")
val androidBuild = file("../app/build.gradle.kts").readText()
val versionName = Regex("versionName = \"(.+?)\"").find(androidBuild)!!.groupValues[1]
val versionCode = Regex("versionCode = (\\d+)").find(androidBuild)!!.groupValues[1]
val ownServers = findProperty("OWN_SERVERS") == "true" // The version without a panel.
val panelUrl = if (ownServers) "" else (findProperty("PANEL_URL") as String? ?: System.getenv("PANEL_URL") ?: "").trim().trimEnd('/')

val tmdbKey = file("../tmdb.key").takeIf { it.exists() && !ownServers }?.readText()?.trim().orEmpty()
val sourceUrl = file("../source-url.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
val mac = System.getProperty("os.name").startsWith("Mac")
val linux = findProperty("LINUX") == "true" // Only for linuxBundle, which build-linux.ps1 runs.

// Everything except the files that only make sense on Android.
val copyShared by tasks.registering(Sync::class) {
    from(shared) { exclude("Player.kt", "System.kt", "MainActivity.kt") }
    filteringCharset = "UTF-8"
    filter { if (it == "import androidx.compose.material3.AlertDialog") "import com.streambox.player.PcDialog as AlertDialog" else it }
    into(layout.buildDirectory.dir("shared/com/streambox/player"))
    inputs.property("built for", "$versionName $versionCode $panelUrl $ownServers $tmdbKey $sourceUrl") // Written into BuildConfig below.
    doLast {
        File(destinationDir, "BuildConfig.kt").writeText(
            """
            package com.streambox.player

            object BuildConfig {
                const val VERSION_NAME = "$versionName"
                const val VERSION_CODE = $versionCode
                const val OWN_SERVERS = $ownServers
                const val TMDB_KEY = "$tmdbKey"
                const val SOURCE_URL = "$sourceUrl"
                val PANEL_URL: String = System.getenv("STREAMBOX_PANEL") ?: "$panelUrl"
            }
            """.trimIndent(),
        )
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets["main"].kotlin.srcDir(layout.buildDirectory.dir("shared"))
}
tasks.named("compileKotlin") { dependsOn(copyShared) }
tasks.named<Copy>("processResources") { from("../app/src/main/res/drawable") { include("ic_*.xml"); into("drawable") } }

dependencies {
    implementation(if (linux) "org.jetbrains.compose.desktop:desktop-jvm-linux-x64:1.10.0" else compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.9.0")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:2.9.6")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    // Plays video through VLC. Licensed under GPL 3; see README.
    implementation("uk.co.caprica:vlcj:4.12.1")

    testImplementation(kotlin("test-junit"))
}

tasks.test {
    systemProperty("streambox.vlc", file(if (mac) "bundle/macos-arm64/vlc" else "bundle/windows-x64/vlc").path)
    // Its own logins and panel, so tests never touch the real ones.
    environment("STREAMBOX_DATA", layout.buildDirectory.dir("test-data").get().asFile.path)
    environment("STREAMBOX_PANEL", "http://localhost:18099")
    testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    outputs.upToDateWhen { false }
}

compose.desktop.application {
    mainClass = "com.streambox.player.MainKt"
    jvmArgs("-Xmx768m")
    nativeDistributions {
        targetFormats(TargetFormat.AppImage)
        packageName = "StreamBox"
        packageVersion = "$versionName.0"
        description = "StreamBox"
        modules("jdk.unsupported", "jdk.crypto.ec", "java.naming", "java.management", "java.sql")
        appResourcesRootDir.set(file("bundle"))
        windows { iconFile.set(file("icon.ico")) }
        macOS {
            iconFile.set(file("build/icon.icns")) // Made by build-mac.sh.
            bundleID = if (ownServers) "com.streambox.player.own" else "com.streambox.player" // Never change these.
            dockName = "StreamBox"
        }
    }
}

/** The Linux version: the same program with Linux's own Java and drawing parts. Made on Windows, so it is packed by hand. */
val linuxBundle by tasks.registering(Tar::class) {
    val title = if (ownServers) "StreamBox" else "StreamBox Panel"
    val folder = title.replace(' ', '-')
    val words = mapOf("NAME" to title, "ID" to folder.lowercase(), "DATA" to if (ownServers) "StreamBox No Panel" else "StreamBox")
    inputs.properties(words)
    doFirst { check(linux) { "Add -PLINUX=true" } }
    compression = Compression.GZIP
    archiveFileName = "$title Linux.tar.gz"
    destinationDirectory = layout.buildDirectory.dir("linux")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into("$folder/lib") {
        from(tasks.jar)
        // Different makers use the same file names, so each gets its maker's in front, from ...\maker\part\version\hash\file.
        from(configurations.runtimeClasspath) { eachFile { name = "${file.parentFile.parentFile.parentFile.parentFile.name}-$name" } }
    }
    into(folder) {
        from("linux") { filteringCharset = "UTF-8"; filter(mapOf("tokens" to words), org.apache.tools.ant.filters.ReplaceTokens::class.java) } // Keeps Linux line endings, which the scripts need.
        from("src/main/resources/icon.png")
        eachFile { permissions { unix(if (this@eachFile.name == "streambox" || this@eachFile.name.endsWith(".sh")) "755" else "644") } }
    }
    into("$folder/jre") {
        from(tarTree(resources.gzip("tools/linux/jre-17-linux-x64.tar.gz")))
        eachFile {
            if ("/legal/" in path && size == 0L) exclude() // Links to the licences in java.base, which come out empty here.
            path = path.replace(Regex("jdk-[^/]+/"), "") // Without the archive's own top folder.
        }
        includeEmptyDirs = false
    }
}