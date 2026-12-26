package com.example.c001apk.util

import com.example.c001apk.logic.model.HomeFeedResponse
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt

/**
 * 点评的展示模型，按官方 FeedRatingV4 / FeedRatingV4Detail 的字段语义解析。
 *
 * 字段口径来自官方 16.6.2 的 RatingItemInfo.getStar()（v4_score / 2）与
 * FeedRatingDetailUI.kt：评分维度、五档描述、机主标记、分块点评正文和产品目标卡。
 * 颜色不跟随官方，由 RatingPostView 全部取当前莫奈主题色。
 */
data class RatingPost(
    val score: Float,
    val star: Float,
    val isOwner: Boolean,
    val scored: Boolean,
    val items: List<Dim>,
    val sections: List<Section>,
    val target: Target?,
) {
    data class Dim(
        val name: String,
        val value: Float,
        val desc: List<String>,
    ) {
        val star: Int get() = (value / 2f).roundToInt().coerceIn(0, 5)
        val description: String
            get() = desc.getOrNull(star - 1)?.takeIf { it.isNotBlank() } ?: overallDescription(star)
    }

    data class Section(val label: String, val body: String)

    data class Target(
        val id: String,
        val title: String,
        val logo: String,
        val score: String,
        val total: Int?,
        val subtitle: String,
        val category: String,
    )

    companion object {
        private val descriptions = mapOf(
            1 to "很差", 2 to "较差", 3 to "一般", 4 to "不错", 5 to "非常好"
        )
        fun overallDescription(stars: Int): String = descriptions.getValue(stars.coerceIn(1, 5))

        fun from(data: HomeFeedResponse.Data?): RatingPost? =
            data?.raw?.let { from(it, data.message.orEmpty()) }

        fun from(raw: JsonObject, fallbackMessage: String = ""): RatingPost? {
            val score = number(raw, "rating_score") ?: number(raw, "rating_score_old") ?: 0f
            val rawStar = number(raw, "star") ?: 0f
            val items = raw.getAsJsonArray("rating_item_info")?.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val it = el.asJsonObject
                val name = text(it, "name")
                if (name.isBlank()) return@mapNotNull null
                Dim(name, number(it, "v4_score") ?: 0f,
                    it.getAsJsonArray("star_desc")?.mapNotNull { v ->
                        v.takeIf { it.isJsonPrimitive }?.asString
                    }.orEmpty())
            }.orEmpty()
            if (rawStar <= 0f && score <= 0f && items.isEmpty()) return null
            val star = if (score > 0f) ProductRatingBarCompat.ratingStars(score) else rawStar
            val target = raw.getAsJsonObject("targetRow")?.let { it ->
                val title = text(it, "title")
                if (title.isBlank()) null else Target(
                    id = text(it, "id"), title = title,
                    logo = text(it, "logo").http2https,
                    score = text(it, "star_average_score"),
                    total = number(it, "star_total_count")?.roundToInt(),
                    subtitle = text(it, "subTitle"),
                    category = text(it, "productTypeName"),
                )
            }
            return RatingPost(
                score = score, star = star,
                isOwner = number(raw, "is_owner")?.roundToInt() == 1,
                scored = number(raw, "filter_rating")?.roundToInt() != 1,
                items = items,
                sections = sections(raw, fallbackMessage),
                target = target,
            )
        }

        private fun sections(raw: JsonObject, fallback: String): List<Section> {
            val source = text(raw, "v4_rating_message")
            if (source.isNotBlank()) {
                val result = runCatching {
                    val obj = JsonParser.parseString(source).asJsonObject
                    obj.entrySet().mapNotNull { (key, value) ->
                        val body = when {
                            value.isJsonPrimitive -> value.asString
                            value.isJsonObject -> value.toString()
                            else -> ""
                        }.trim()
                        if (body.isBlank()) null else Section(key, body)
                    }
                }.getOrNull().orEmpty()
                if (result.isNotEmpty()) return result
            }
            val plain = fallback.trim()
            if (plain.isEmpty()) return emptyList()
            val matched = Regex("【([^】]{1,24})】([\\s\\S]*?)(?=【[^】]{1,24}】|$)")
                .findAll(plain).map { Section(it.groupValues[1], it.groupValues[2].trim()) }
                .filter { it.body.isNotEmpty() }.toList()
            return matched.ifEmpty { listOf(Section("点评", plain)) }
        }

        private fun text(obj: JsonObject, key: String): String =
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

        private fun number(obj: JsonObject, key: String): Float? =
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.let {
                runCatching { it.asString.toFloat() }.getOrNull()
            }
    }
}

/** Mirror of ProductRatingBar.ratingStars (official 10-point-score thresholds). */
internal object ProductRatingBarCompat {
    fun ratingStars(score: Float): Float = when {
        score >= 9.2f -> 5f
        score >= 8.4f -> 4.5f
        score >= 7.6f -> 4f
        score >= 6.8f -> 3.5f
        score >= 6f -> 3f
        score >= 5f -> 2.5f
        score >= 4f -> 2f
        score >= 3f -> 1.5f
        score >= 1f -> 1f
        else -> 0f
    }
}
