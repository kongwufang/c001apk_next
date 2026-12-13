package com.example.c001apk.ui.publish

/** is_html_article is a three-state protocol field, not a Boolean. */
object FeedPhotoMode {
    const val GRID = 0
    const val ARTICLE = 1
    const val LARGE = 2

    fun normalize(mode: Int?) = if (mode == LARGE) LARGE else GRID

    fun forcedLarge(destination: PublishDestination): Boolean =
        destination.target?.type in setOf("tag", "product_phone") && destination.subTab?.id in setOf("3", "4")

    fun effective(choice: Int, destination: PublishDestination): Int = when {
        destination.target?.type == "apk" -> GRID // comment-mode support is not verified.
        forcedLarge(destination) -> LARGE
        else -> normalize(choice)
    }

    fun applyTo(form: MutableMap<String, String>, choice: Int, destination: PublishDestination) {
        form["is_html_article"] = effective(choice, destination).toString()
    }

    fun usesLargeCover(isHtmlArticle: Int?, entityTemplate: String?): Boolean =
        isHtmlArticle != ARTICLE && (isHtmlArticle == LARGE || entityTemplate in setOf("feedDetailV13", "feedDetailV14"))

    private val dimensions = Regex("@(\\d{1,6})x(\\d{1,6})(?:[./?&#_]|$)")
    fun aspectRatio(urls: List<String>): Float = urls.mapNotNull { url ->
        val match = dimensions.find(url) ?: return@mapNotNull null
        val w = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
        val h = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
        if (w <= 0 || h <= 0) null else w.toFloat() / h
    }.minOrNull()?.coerceIn(.75f, 7f / 3f) ?: 1f
}
