package com.streambox.player

import androidx.compose.ui.graphics.ImageBitmap

/** What the app calls itself and which panel it belongs to. Apps made for other people carry their own in brand.json. */
object Brand {
    var custom = false
    var name = "StreamBox"
    var logo: ImageBitmap? = null
    var panels = BuildConfig.PANEL_URL
    var versionCode = BuildConfig.VERSION_CODE
    var api = "/api"
    var apk = "/app.apk"

    /** For web headers, which only take plain letters. */
    val agent get() = "${name.filter { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }.ifEmpty { "App" }}/${BuildConfig.VERSION_NAME}"
}
