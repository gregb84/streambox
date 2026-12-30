package com.streambox.player

import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegLibrary
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

internal typealias Renderers = NextRenderersFactory

/** FFmpeg's version, or null when it can't run here. */
internal fun ffmpegVersion(): String? = if (FfmpegLibrary.isAvailable()) FfmpegLibrary.getVersion().orEmpty() else null
