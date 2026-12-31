package android.util

object Base64 {
    const val NO_WRAP = 2
    fun decode(text: String, @Suppress("UNUSED_PARAMETER") flags: Int): ByteArray = java.util.Base64.getDecoder().decode(text)
    fun encodeToString(bytes: ByteArray, @Suppress("UNUSED_PARAMETER") flags: Int): String = java.util.Base64.getEncoder().encodeToString(bytes)
}
