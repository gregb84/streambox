package androidx.compose.ui.platform

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf

data class Configuration(val screenWidthDp: Int, val screenHeightDp: Int)

val LocalConfiguration = compositionLocalOf { Configuration(1280, 720) }
val LocalContext = staticCompositionLocalOf<Context> { error("No app") }
