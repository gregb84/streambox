package com.streambox.player

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Collections

/**
 * Windows only installs many of the certificates it trusts when a program first needs them. VLC reads the installed
 * ones and never asks for more, so a secure address can fail on one PC and play on another. Asking for the address
 * once through Windows itself installs what is missing.
 */
object Certificates {
    private const val INSTALLED = "SOFTWARE\\Microsoft\\SystemCertificates\\AuthRoot\\Certificates"
    private val asked = Collections.synchronizedSet(HashSet<String>())

    /** What does the asking. Only tests change it. */
    internal var fetch: (String, Map<String, String>) -> Boolean = ::askWindows

    /** False when [url] was asked about before, so something that is simply broken isn't tried for ever. */
    internal fun worthAsking(url: String) = WINDOWS && url.startsWith("http", true) && asked.add(url)

    private fun installed(): Set<String> = Advapi32Util.registryGetKeys(WinReg.HKEY_LOCAL_MACHINE, INSTALLED).toSet()

    /** Follows [url] wherever it leads, without downloading it. True if Windows installed a certificate on the way. Takes a moment. */
    internal fun askWindows(url: String, headers: Map<String, String>): Boolean = try {
        val before = installed()
        visit(url, headers)
        (installed() - before).isNotEmpty()
    } catch (_: Exception) { false } catch (_: LinkageError) { false } // It just stays unplayable, as it was.

    @Suppress("FunctionName")
    private interface WinHttp : StdCallLibrary {
        fun WinHttpOpen(agent: WString, access: Int, proxy: Pointer?, bypass: Pointer?, flags: Int): Pointer?
        fun WinHttpSetTimeouts(handle: Pointer, resolve: Int, connect: Int, send: Int, receive: Int): Boolean
        fun WinHttpSetOption(handle: Pointer, option: Int, value: IntByReference, size: Int): Boolean
        fun WinHttpConnect(session: Pointer, host: WString, port: Short, reserved: Int): Pointer?
        fun WinHttpOpenRequest(connection: Pointer, verb: WString, path: WString, version: Pointer?, referrer: Pointer?, accept: Pointer?, flags: Int): Pointer?
        fun WinHttpSendRequest(request: Pointer, headers: WString, length: Int, body: Pointer?, bodyLength: Int, total: Int, context: Pointer?): Boolean
        fun WinHttpReceiveResponse(request: Pointer, reserved: Pointer?): Boolean
        fun WinHttpCloseHandle(handle: Pointer): Boolean
    }

    private val http by lazy { Native.load("winhttp", WinHttp::class.java) }

    private fun visit(url: String, headers: Map<String, String>) {
        val to = url.toHttpUrlOrNull() ?: return
        val open = ArrayList<Pointer>()
        fun Pointer?.kept() = this?.also(open::add)
        try {
            val agent = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: USER_AGENT
            val session = http.WinHttpOpen(WString(agent), 1, null, null, 0).kept() ?: return // 1: no proxy, like VLC.
            http.WinHttpSetTimeouts(session, 5000, 5000, 5000, 8000)
            http.WinHttpSetOption(session, 88, IntByReference(2), 4) // Follow every redirect, also from secure to plain.
            val connection = http.WinHttpConnect(session, WString(to.host), to.port.toShort(), 0).kept() ?: return
            val path = to.encodedPath + to.encodedQuery?.let { "?$it" }.orEmpty()
            val request = http.WinHttpOpenRequest(connection, WString("GET"), WString(path), null, null, null, if (to.isHttps) 0x00800000 else 0).kept() ?: return
            val lines = (headers.filterKeys { it.equals("Referer", true) } + ("Range" to "bytes=0-1")).entries.joinToString("\r\n") { "${it.key}: ${it.value}" }
            if (http.WinHttpSendRequest(request, WString(lines), -1, null, 0, 0, null)) http.WinHttpReceiveResponse(request, null)
        } finally { open.asReversed().forEach { http.WinHttpCloseHandle(it) } }
    }
}
