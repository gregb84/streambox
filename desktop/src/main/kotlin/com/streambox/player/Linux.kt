package com.streambox.player

import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import java.awt.Window
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.swing.JOptionPane

// What Linux does its own way. Everything else is the same as on Windows.

internal val WINDOWS = System.getProperty("os.name").startsWith("Windows")

/** Where Linux programs keep their data. Only this user may look inside. */
internal fun linuxData(name: String, home: String = System.getProperty("user.home"), xdg: String? = System.getenv("XDG_DATA_HOME")) =
    File(xdg?.takeIf { it.startsWith("/") } ?: "$home/.local/share", name)

/** Linux has nothing like Windows' lock on a user's files, so the key is in a file that only this user can read. */
internal fun linuxKey(file: File): ByteArray {
    if (file.exists()) file.readBytes().let { if (it.size == 32) return it }
    file.delete()
    file.parentFile.mkdirs()
    Files.setPosixFilePermissions(file.parentFile.toPath(), PosixFilePermissions.fromString("rwx------"))
    val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    file.writeBytes(key)
    return key
}

/** Asks the desktop for the whole screen, over its panels. */
internal fun linuxFullScreen(window: Window) {
    val device = window.graphicsConfiguration.device
    if (device.fullScreenWindow !== window) device.fullScreenWindow = window
}

/** Linux uses the VLC that is installed. Says so and returns false if there isn't one. */
internal fun linuxHasVlc(): Boolean {
    if (NativeDiscovery().discover()) return true
    JOptionPane.showMessageDialog(null, "StreamBox needs VLC to play video. To install it, open Terminal and type:\n\nsudo apt install vlc\n\nThen open StreamBox again. The VLC from Ubuntu's App Center can't be used by other programs.", "StreamBox", JOptionPane.WARNING_MESSAGE)
    return false
}

/** Keeps the screen on until [close]. If StreamBox ends without closing it, it ends by itself. */
internal class LinuxAwake : AutoCloseable {
    private val held = try {
        ProcessBuilder("gnome-session-inhibit", "--inhibit", "idle", "--reason", "Playing video", "tail", "--pid=${ProcessHandle.current().pid()}", "-f", "/dev/null")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    } catch (_: IOException) { null } // Not that kind of desktop.
    override fun close() { held?.run { descendants().forEach { it.destroy() }; destroy() } }
}