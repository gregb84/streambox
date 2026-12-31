package coil.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale

@Composable
fun AsyncImage(
    model: Any?, contentDescription: String?, modifier: Modifier = Modifier, error: Painter? = null, fallback: Painter? = error,
    contentScale: ContentScale = ContentScale.Fit, alpha: Float = 1f,
) = coil3.compose.AsyncImage(model, contentDescription, modifier, error = error, fallback = fallback, contentScale = contentScale, alpha = alpha)
