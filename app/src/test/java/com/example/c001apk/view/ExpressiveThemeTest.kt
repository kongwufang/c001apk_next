package com.example.c001apk.view

import android.app.Application
import android.content.res.Configuration
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import com.example.c001apk.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29, 31], application = Application::class)
class ExpressiveThemeTest {
    private fun attr(context: android.content.Context, id: Int): Int {
        val value = TypedValue()
        assertTrue("Missing theme attribute $id", context.theme.resolveAttribute(id, value, true))
        return value.resourceId
    }

    @Test fun allPageThemesRetainExpressiveComponentsInLightAndDark() {
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val app = RuntimeEnvironment.getApplication()
            val configuration = Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val base = app.createConfigurationContext(configuration)
            for (theme in listOf(R.style.Theme_C001apk, R.style.Theme_User, R.style.AppThemeTranslucent)) {
                val c = ContextThemeWrapper(base, theme)
                assertEquals(com.google.android.material.R.style.Widget_Material3Expressive_Button,
                    attr(c, com.google.android.material.R.attr.materialButtonStyle))
                assertEquals(com.google.android.material.R.style.Widget_Material3Expressive_Button_TonalButton,
                    attr(c, com.google.android.material.R.attr.materialButtonTonalStyle))
                assertEquals(com.google.android.material.R.style.ThemeOverlay_Material3Expressive_MaterialAlertDialog,
                    attr(c, com.google.android.material.R.attr.materialAlertDialogTheme))
                assertEquals(R.style.Widget_C001apk_Toolbar, attr(c, androidx.appcompat.R.attr.toolbarStyle))
                assertEquals(R.style.Widget_C001apk_Card, attr(c, com.google.android.material.R.attr.materialCardViewStyle))
                val card = MaterialCardView(c)
                assertEquals(c.resources.getDimension(R.dimen.ui_corner_large), card.radius, .01f)
                assertTrue(MaterialButton(c).minimumHeight > 0)
            }
        }
    }

    @Test fun searchSegmentsRetainStatefulExpressiveLabelColors() {
        val c = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        val binding = com.example.c001apk.databinding.ItemProductSortHeaderBinding.inflate(
            android.view.LayoutInflater.from(c))
        com.example.c001apk.adapter.ProductSortHeaderAdapter.bindButtons(binding, "default") {}
        assertEquals(5, binding.sortGroup.childCount)
        val selected = binding.sortGroup.getChildAt(0) as MaterialButton
        assertTrue(selected.isChecked)
        assertTrue("Keep checked/un-checked label colors", selected.textColors.isStateful)
    }

    @Test fun followRowsInflateWithTextViewSafeActionStyles() {
        com.example.c001apk.MyApplication.context = RuntimeEnvironment.getApplication()
        val c = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        val inflater = android.view.LayoutInflater.from(c)
        for (layout in listOf(R.layout.item_feed_content, R.layout.item_feed_article_header,
            R.layout.item_message_content, R.layout.item_search_user)) {
            assertNotNull(inflater.inflate(layout, null, false))
        }
    }

    @Test fun blackOverlayChangesColorsWithoutLosingExpressiveShapeDefaults() {
        val c = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        c.theme.applyStyle(R.style.ThemeOverlay_Black, true)
        val card = MaterialCardView(c)
        assertEquals(0xff121212.toInt(), card.cardBackgroundColor.defaultColor)
        assertEquals(c.resources.getDimension(R.dimen.ui_corner_large), card.radius, .01f)
    }
}
