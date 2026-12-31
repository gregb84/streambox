package com.streambox.player

import com.sun.jna.Function
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import uk.co.caprica.vlcj.binding.lib.LibC
import java.awt.Desktop
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom

// What a Mac does its own way. Everything else is the same as on Windows.

internal val MAC = System.getProperty("os.name").startsWith("Mac")

internal fun macData(name: String, home: String = System.getProperty("user.home")) = File(home, "Library/Application Support/$name")

/** The key profiles are encrypted with, kept in the user's keychain under a name of its own for each [folder]. */
internal class MacKey(folder: File) {
    private val account = idOf(folder.absolutePath)
    private val file = File(folder, "profiles.key")

    /** Apple's own tool, so that a newer StreamBox can read the key without the Mac asking for a password. */
    private fun security(command: String): Pair<Int, String> {
        val p = ProcessBuilder("/usr/bin/security", "-i").redirectError(ProcessBuilder.Redirect.DISCARD).start()
        p.outputStream.use { it.write("$command\n".toByteArray()) } // Not as an argument, which other programs could see.
        val said = p.inputStream.readBytes().decodeToString().trim()
        return p.waitFor() to said
    }

    private fun find() = security("find-generic-password -a $account -s StreamBox -w").second.takeIf { Regex("[0-9a-f]{64}").matches(it) }

    /** True only if the keychain says there is no such key, rather than being locked or refusing. */
    private fun missing() = ProcessBuilder("/usr/bin/security", "find-generic-password", "-a", account, "-s", "StreamBox")
        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 44

    val bytes: ByteArray by lazy {
        if (file.exists()) return@lazy linuxKey(file) // The keychain couldn't be used the first time.
        try {
            find()?.let { return@lazy read(it) }
            // A new key would make the saved logins unreadable, so only when there really is none.
            if (!missing()) throw GeneralSecurityException("The keychain didn't give StreamBox its key")
            val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            security("add-generic-password -a $account -s StreamBox -w ${key.joinToString("") { "%02x".format(it) }}")
            if (find()?.let(::read)?.contentEquals(key) == true) key else linuxKey(file)
        } catch (_: IOException) { linuxKey(file) }
    }

    private fun read(hex: String) = ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun forget() { security("delete-generic-password -a $account -s StreamBox") }
}

internal val macKey by lazy { MacKey(dataFolder) }

/** Points at the VLC inside StreamBox. Its core has to be loaded first, and it looks for its parts where it is told. */
internal fun macVlc(folder: File) {
    val lib = File(folder, "lib")
    val core = lib.listFiles().orEmpty().first { it.name.startsWith("libvlccore") } // Its name has a number in it.
    LibC.INSTANCE.setenv("VLC_PLUGIN_PATH", File(folder, "plugins").absolutePath, 1)
    NativeLibrary.getInstance(core.absolutePath)
    NativeLibrary.addSearchPath("vlc", lib.absolutePath)
}

/** Keeps the screen on until [close], or until StreamBox ends. */
internal class MacAwake : AutoCloseable {
    private val held = try {
        ProcessBuilder("/usr/bin/caffeinate", "-d", "-w", "${ProcessHandle.current().pid()}").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    } catch (_: IOException) { null }
    override fun close() { held?.destroy() }
}

/** Hides StreamBox, as Cmd+H does. A window that fills the screen can't be minimised on a Mac. */
internal fun macHide() {
    val objc = NativeLibrary.getInstance("objc")
    fun name(s: String) = objc.getFunction("sel_registerName").invokePointer(arrayOf(s))
    val send: Function = objc.getFunction("objc_msgSend")
    val app = send.invokePointer(arrayOf(objc.getFunction("objc_getClass").invokePointer(arrayOf("NSApplication")), name("sharedApplication")))
    send.invoke(Void::class.java, arrayOf(app, name("performSelectorOnMainThread:withObject:waitUntilDone:"), name("hide:"), Pointer.NULL, 0))
}

/** Cmd+Q and Quit in the menu close it the same way as its own Close button. */
internal fun macQuit(onQuit: () -> Unit) {
    if (Desktop.isDesktopSupported()) Desktop.getDesktop().setQuitHandler { _, answer -> answer.cancelQuit(); onQuit() }
}
