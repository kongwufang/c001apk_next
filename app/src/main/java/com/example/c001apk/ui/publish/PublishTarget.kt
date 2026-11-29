package com.example.c001apk.ui.publish

import android.os.Parcelable
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.parcelize.Parcelize

/** A publishing destination, independent of inline #topics# in the message. */
@Parcelize
data class PublishTarget(
    val type: String,
    val id: String,
    val title: String,
    val subTabs: List<PublishSubTab> = emptyList(),
) : Parcelable {
    companion object {
        /** Parses one entity; flattening nested response cards belongs to the caller. */
        fun fromJson(raw: JsonObject): PublishTarget? {
            val type = when (raw.text("entityType")) {
                "topic" -> "tag"
                "product" -> "product_phone"
                "apk" -> "apk"
                else -> return null
            }
            // ServiceApp.getTargetId() is @SerializedName("target_id"). The official
            // publisher passes it verbatim, not the app's numeric id or apkname.
            val id = if (type == "apk") {
                raw.text("target_id").ifBlank { raw.text("targetId") }
            } else {
                raw.text("id")
            }
            if (id.isBlank()) return null
            val title = raw.text("title").ifBlank {
                if (type == "apk") raw.text("shorttitle") else ""
            }.ifBlank { id }
            val tabs = raw.get("subTab")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { element ->
                    element.takeIf { it.isJsonObject }?.asJsonObject
                        ?.let { PublishSubTab.fromJson(it) }
                }
                ?.distinctBy { it.id }
                .orEmpty()
            return PublishTarget(type, id, title, tabs)
        }
    }
}

@Parcelize
data class PublishSubTab(
    val id: String,
    val title: String,
    val categories: List<String> = emptyList(),
    val ruleJson: String = "",
) : Parcelable {
    companion object {
        fun fromJson(raw: JsonObject): PublishSubTab? {
            val id = raw.text("page_name")
            if (id.isBlank()) return null
            val categories = raw.get("category")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { it.stringValue()?.takeIf(String::isNotBlank) }
                ?.distinct()
                .orEmpty()
            val rule = raw.get("rule")?.takeIf { it.isJsonObject }?.toString().orEmpty()
            return PublishSubTab(id, raw.text("title").ifBlank { id }, categories, rule)
        }
    }
}

/** Each editor owns its own instance; clearing/changing a target must reset subtab data. */
@Parcelize
data class PublishDestination(
    val target: PublishTarget? = null,
    val subTab: PublishSubTab? = null,
    val subData: String = "",
    val subCategory: String = "",
) : Parcelable {
    /**
     * Replaces only destination fields and the feed/comment type. In particular, article
     * mode and message content are the caller's responsibility and are never changed.
     * Invalid explicit targets fail before the form is mutated. If known tabs are
     * available, their ids constrain the selected tab; seeded targets without tab
     * metadata rely on the caller to select/reset the tab for the current target.
     */
    fun applyTo(form: MutableMap<String, String>) {
        val selected = target
        if (selected != null) {
            require(selected.type in setOf("tag", "product_phone", "apk")) {
                "不支持的发布目标类型：${selected.type}"
            }
            require(selected.id.isNotBlank()) { "发布目标 ID 不能为空" }
            if (selected.type != "apk" && subTab != null && subTab.id.isNotBlank() && selected.subTabs.isNotEmpty()) {
                require(selected.subTabs.any { it.id == subTab.id }) { "所选分区不属于当前发布目标，请重新选择" }
            }
        }
        listOf(
            "targetType", "targetId", "tsubid", "tsubdata",
            "tsubdata[value]", "tsubdata[category]",
        ).forEach(form::remove)
        form["type"] = if (selected?.type == "apk") "comment" else "feed"
        if (selected == null) return
        form["targetType"] = selected.type
        form["targetId"] = selected.id
        // The official FeedMultiPart only serializes subtabs for topics/products.
        val tab = subTab?.takeIf { selected.type != "apk" && it.id.isNotBlank() }
            ?: return
        form["tsubid"] = tab.id
        if (tab.id == "5") {
            form["tsubdata[value]"] = subData
            form["tsubdata[category]"] = subCategory
        } else {
            form["tsubdata"] = subData
        }
    }
}

/** Pure text editing; no destination selection, Android Editable, or UI dependency. */
object PublishTopics {
    private val topicPattern = Regex("#([^# @\\n]+)#")

    /**
     * Replaces a selection (either direction) with one normalized #topic# token.
     * Separates adjacent text with spaces, leaving a trailing typing space at EOF.
     * Checks the resulting text, so replacing a topic still works at the limit.
     * Returns the new body and the cursor immediately after the inserted text.
     */
    fun insertText(body: String, start: Int, end: Int, title: String): Pair<String, Int> {
        require(start in 0..body.length && end in 0..body.length) {
            "请选择正文中的有效位置"
        }
        val normalized = title.trim().trim('#').trim()
        require(normalized.isNotBlank() && normalized.none {
            it == '#' || it == '@' || it == ' ' || it == '\r' || it == '\n'
        }) {
            "话题名称不能为空，且不能包含 #、@、空格或换行"
        }
        val left = body.substring(0, minOf(start, end))
        val right = body.substring(maxOf(start, end))
        val prefix = if (left.isNotEmpty() && !left.last().isWhitespace()) " " else ""
        val suffix = if (right.isEmpty() || !right.first().isWhitespace()) " " else ""
        val insertion = "$prefix#$normalized#$suffix"
        val result = left + insertion + right
        val topics = topicPattern.findAll(result).map { it.groupValues[1].trim() }
            .filter(String::isNotBlank).toSet()
        require(topics.size <= 3) { "最多添加三个不同的话题" }
        return result to (left.length + insertion.length)
    }
}

private fun JsonObject.text(key: String): String = get(key)?.stringValue().orEmpty()

private fun JsonElement.stringValue(): String? =
    takeIf { it.isJsonPrimitive && (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber) }
        ?.asString
