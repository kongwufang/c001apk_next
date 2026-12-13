package com.example.c001apk.view

import com.example.c001apk.util.LivePhoto

/** Source attributes only: an HDR label does not imply HDR rendering on this display. */
internal object FeedPhotoBadge {
    private val hdr = Regex("-([ux]?hdr)@\\d+x\\d+\\.[a-zA-Z]+", RegexOption.IGNORE_CASE)
    private val dimensions = Regex("@(\\d{1,6})x(\\d{1,6})(?:[./_]|$)")

    fun label(url: String?): String? {
        val path = url?.substringBefore('?')?.substringBefore('#')?.trim().orEmpty()
        if (path.isEmpty() || LivePhoto.isLive(path)) return null
        val isHdr = hdr.containsMatchIn(path)
        val isGif = path.endsWith(".gif", ignoreCase = true) || path.contains(".gif.", ignoreCase = true)
        val size = dimensions.find(path)?.let { match ->
            val width = match.groupValues[1].toLongOrNull() ?: return@let null
            val height = match.groupValues[2].toLongOrNull() ?: return@let null
            if (width <= 0 || height <= 0) null else width to height
        }
        // Strict official thresholds. Integer arithmetic avoids float boundary drift.
        val long = size?.let { (width, height) -> width * 22 < height * 9 } == true
        val wide = size?.let { (width, height) -> width * 9 > height * 22 } == true
        return when {
            isHdr -> "HDR"
            isGif && long -> "GIF/长图"
            isGif -> "GIF"
            long -> "长图"
            wide -> "宽图"
            else -> null
        }
    }
}
