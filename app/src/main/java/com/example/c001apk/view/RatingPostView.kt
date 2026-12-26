package com.example.c001apk.view

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.c001apk.R
import com.example.c001apk.util.ImageUtil
import com.example.c001apk.util.RatingPost
import com.example.c001apk.util.dp
import com.google.android.material.color.MaterialColors
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.CornerFamily
import com.google.android.material.shape.ShapeAppearanceModel
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 官方 FeedRatingV4 / FeedRatingDetailUI 的原生重绘。
 *
 * 结构参考官方资源与反编译模型：列表卡显示「酷安评分」标识、机主评分/评分、五星、
 * 五档评价和六项细分；详情卡显示产品行、对齐的评分行、逐条五档描述，再按
 * v4_rating_message 的键输出「标签 + 正文」。
 *
 * 与原版不同：不使用官方固定的绿/黄/橙/紫；所有前景、容器取当前 Material You 角色。
 */
class RatingPostView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    init {
        orientation = VERTICAL
        visibility = GONE
    }

    fun bind(post: RatingPost?, detailed: Boolean = false) {
        removeAllViews()
        if (post == null) {
            visibility = GONE
            return
        }
        visibility = VISIBLE
        if (detailed) bindDetailed(post) else bindCompact(post)
    }

    private fun bindCompact(post: RatingPost) {
        val top = row()
        addText(top, "酷安评分", 12.5f, primary, medium = true)
        top.addView(space(6))
        val label = if (post.isOwner) "机主评分" else "评分"
        addPill(top, label, 10f, primaryContainer, onPrimaryContainer)
        top.addView(space(8))
        top.addView(stars(post.star, 16.dp, boxed = true))
        top.addView(space(8))
        addPill(top, "${face(post.star)} ${ratingWord(post.star)}", 10.5f,
            secondaryContainer, onSecondaryContainer)
        addView(top, matchTop(0))

        if (post.items.isNotEmpty()) {
            val dims = TextView(context).apply {
                text = "★ " + post.items.joinToString("   ") { "${it.name} ${it.star}" }
                textSize = 12f
                setTextColor(onSurfaceVariant)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                lineSpacingMultiplier = 1.25f
            }
            addView(dims, matchTop(8))
        }
    }

    private fun bindDetailed(post: RatingPost) {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = rounded(12.dp, surfaceContainer)
            setPadding(16.dp, 16.dp, 12.dp, 14.dp)
        }
        addView(card, matchTop(0))

        val product = row().apply { gravity = Gravity.CENTER_VERTICAL }
        post.target?.let { target ->
            val logo = ShapeableImageView(context).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                shapeAppearanceModel = ShapeAppearanceModel.builder()
                    .setAllCorners(CornerFamily.ROUNDED, 4.dp.toFloat()).build()
            }
            if (target.logo.isNotBlank()) ImageUtil.showIMG(logo, target.logo)
            product.addView(logo, LinearLayout.LayoutParams(28.dp, 28.dp))
            product.addView(space(8))
            addText(product, target.title, 14f, onSurface, medium = true, singleLine = true)
            if (post.isOwner) {
                product.addView(space(6))
                addPill(product, "机主", 10f, primaryContainer, onPrimaryContainer)
            }
        }
        product.addView(Space(context), LinearLayout.LayoutParams(0, 1, 1f))
        addText(product, "酷安评分", 14f, primary, medium = true)
        card.addView(product, matchTop(0))
        card.addView(space(12))

        val items = if (post.scored) post.items.filter { it.star > 0 } else emptyList()
        val labelWidth = 68.dp
        val starsWidth = 126.dp
        card.addView(ratingRow(if (post.isOwner) "机主评分" else "评分", post.star,
            "${face(post.star)} ${ratingWord(post.star)}", labelWidth, starsWidth, emphasized = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 34.dp))
        items.forEach { item ->
            card.addView(ratingRow(item.name, item.star.toFloat(), item.description,
                labelWidth, starsWidth, emphasized = false),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 32.dp))
        }

        fun addContent(section: RatingPost.Section) {
            val group = LinearLayout(context).apply { orientation = VERTICAL }
            val label = TextView(context).apply {
                text = section.label
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onPrimaryContainer)
                background = rounded(4.dp, primaryContainer)
                setPadding(6.dp, 2.dp, 6.dp, 2.dp)
                includeFontPadding = false
            }
            group.addView(label, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val body = TextView(context).apply {
                text = section.body
                textSize = 15f
                setTextColor(onSurface)
                setLineSpacing(0f, 1.35f)
                includeFontPadding = false
                breakStrategy = android.os.Build.VERSION.SDK_INT.let { if (it >= 23) android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY else 0 }
            }
            group.addView(body, matchTop(5))
            addView(group, matchTop(if (childCount == 0) 0 else 12))
        }
        post.sections.forEach(::addContent)
    }

    private fun ratingRow(
        label: String,
        starsValue: Float,
        desc: String,
        labelWidth: Int,
        starsWidth: Int,
        emphasized: Boolean,
    ): LinearLayout {
        val line = row().apply { gravity = Gravity.CENTER_VERTICAL }
        val labelView = addText(line, label, 13f, onSurface, medium = emphasized, singleLine = true, attach = false)
        line.addView(labelView, LinearLayout.LayoutParams(labelWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        line.addView(stars(starsValue, 18.dp, boxed = false),
            LinearLayout.LayoutParams(starsWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        val word = TextView(context).apply {
            text = desc
            textSize = 12f
            setTextColor(if (emphasized) onSecondaryContainer else onSurfaceVariant)
            includeFontPadding = false
            if (emphasized) {
                background = rounded(4.dp, secondaryContainer)
                setPadding(5.dp, 2.dp, 5.dp, 2.dp)
            }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        line.addView(word, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return line
    }

    /** 五星是官方 RatingBar 的语义；整体分沿用评分阈值换算，子项沿用 v4_score / 2 四舍五入。 */
    private fun stars(value: Float, size: Int, boxed: Boolean): LinearLayout = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        for (i in 0 until 5) {
            val frac = (value - i).coerceIn(0f, 1f)
            val tv = TextView(context).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                if (boxed) {
                    text = "★"
                    textSize = 12f
                    val bg = when {
                        frac >= 1f -> primary
                        frac > 0f -> blend(primary, surfaceVariant, frac)
                        else -> surfaceVariant
                    }
                    background = rounded(3.dp, bg)
                    setTextColor(if (frac >= 1f) onPrimary else outlineVariant)
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        if (i > 0) leftMargin = 4.dp
                    }
                } else {
                    text = "★"
                    textSize = 19f
                    setTextColor(if (frac > 0f) primary else outlineVariant)
                    alpha = if (frac > 0f) 0.35f + 0.65f * frac else 1f
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        gravity = Gravity.CENTER
                        if (i > 0) leftMargin = if (frac >= 1f && (value - (i - 1)) >= 1f) 1.dp else 6.dp
                    }
                }
            }
            addView(tv)
        }
    }

    private fun blend(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        fun c(a: Int, b: Int) = (a * f + b * (1 - f)).roundToInt()
        return Color.rgb(
            c(Color.red(from), Color.red(to)),
            c(Color.green(from), Color.green(to)),
            c(Color.blue(from), Color.blue(to)),
        )
    }

    private fun row() = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun space(dp: Int) = Space(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp.dp, 1)
    }

    private fun matchTop(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = top.dp
    }

    private fun addText(
        parent: LinearLayout, value: String, sp: Float, color: Int, medium: Boolean = false,
        singleLine: Boolean = false, attach: Boolean = true,
    ): TextView = TextView(context).apply {
        text = value
        textSize = sp
        setTextColor(color)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        if (singleLine) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        if (attach) parent.addView(this)
    }

    private fun addPill(parent: LinearLayout, value: String, sp: Float, bg: Int, fg: Int) {
        parent.addView(TextView(context).apply {
            text = value
            textSize = sp
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fg)
            background = rounded(4.dp, bg)
            setPadding(6.dp, 2.dp, 6.dp, 2.dp)
            includeFontPadding = false
        })
    }

    private fun ratingWord(stars: Float): String = RatingPost.overallDescription(stars.roundToInt())

    private fun face(stars: Float): String = when (stars.roundToInt()) {
        5 -> "😍"; 4 -> "😊"; 3 -> "😐"; 2 -> "😕"; else -> "😣"
    }

    private fun rounded(radius: Int, color: Int) = GradientDrawable().apply {
        cornerRadius = radius.toFloat()
        setColor(color)
    }

    private val primary get() = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0)
    private val onPrimary get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary, 0)
    private val primaryContainer get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimaryContainer, 0)
    private val onPrimaryContainer get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimaryContainer, 0)
    private val secondaryContainer get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer, 0)
    private val onSecondaryContainer get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer, 0)
    private val onSurface get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0)
    private val onSurfaceVariant get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
    private val outlineVariant get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0)
    private val surfaceVariant get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant, 0)
    private val surfaceContainer get() = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainer, 0)
}
