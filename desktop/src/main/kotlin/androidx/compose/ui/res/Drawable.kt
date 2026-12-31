package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import com.streambox.player.R

@Suppress("DEPRECATION")
@Composable
fun painterResource(id: Int) = painterResource("drawable/${R.names.getValue(id)}.xml")
