package com.example.c001apk.ui.others

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import com.example.c001apk.BuildConfig
import com.example.c001apk.R
import com.example.c001apk.databinding.ActivityAboutBinding
import com.example.c001apk.databinding.DialogSelfUpdateBinding
import com.example.c001apk.databinding.ItemAboutEntryBinding
import com.example.c001apk.databinding.ItemAboutLinkBinding
import com.example.c001apk.ui.base.BaseActivity
import com.example.c001apk.util.EndpointConfig
import com.example.c001apk.util.GitHubProfile
import com.example.c001apk.util.NetWorkUtil
import com.example.c001apk.util.PrefManager
import com.example.c001apk.util.SelfUpdates
import com.example.c001apk.util.UpdateChecker
import com.example.c001apk.util.UpdateState
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * 关于本应用（M3E 风格，整页骨架在 activity_about.xml）。
 *
 * 这页原来是第三方库 about-page 的 AbsAboutActivity，形态配色都跟不上现在的 M3E 基线，
 * Beta 通道下线时索性整页重写（2026-10-07）。这里只负责按数据往四个容器里填条目：
 * 前辈、维护者、反馈、开源许可证。
 */
class AboutActivity : BaseActivity<ActivityAboutBinding>() {

    /** 维护者，同时是拉 GitHub bio 用的用户名 */
    private val maintainerUser = "kongwufang"

    /**
     * 装机量统计页。key 与 `_rev/stats_key.txt`、服务端 conf.php 的 STATS_KEY 同一份
     * —— 那个 key 本来就会随 conf.php 下发（自更新接口要用），放在这里不会多泄露什么。
     */
    private val statsUrl: String
        get() = EndpointConfig.current().stats

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding.toolBar.setNavigationOnClickListener { finish() }
        bindAppInfo()
        bindUpdate()
        bindDevelopers()
        bindFeedback()
        bindLicenses()
    }

    /** 关于页顶部的应用信息：图标 / 名称 / 版本号 / 编译时间 */
    private fun bindAppInfo() = with(binding) {
        appIcon.setImageResource(R.mipmap.ic_launcher)
        appName.text = applicationInfo.loadLabel(packageManager)
        appVersion.text = "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
        appBuildTime.text = getString(R.string.about_build_time, BuildConfig.BUILD_TIME)
    }

    private fun bindUpdate() = with(binding) {
        switchUpdate.isChecked = PrefManager.isCheckUpdateStable
        switchWifiUpdates.isChecked = PrefManager.autoDownloadUpdatesOnWifi
        updateWifiRowEnabled(switchUpdate.isChecked)
        switchUpdate.setOnCheckedChangeListener { _, checked ->
            PrefManager.isCheckUpdateStable = checked
            updateWifiRowEnabled(checked)
            SelfUpdates.preferencesChanged()
        }
        switchWifiUpdates.setOnCheckedChangeListener { _, checked ->
            PrefManager.autoDownloadUpdatesOnWifi = checked
            SelfUpdates.preferencesChanged()
        }
        // 点整行等同于点开关，跟系统设置页的习惯一致
        rowUpdateSwitch.setOnClickListener { switchUpdate.toggle() }
        rowWifiUpdates.setOnClickListener { switchWifiUpdates.toggle() }
        rowCheckNow.setOnClickListener { checkUpdateNow() }
    }

    private fun updateWifiRowEnabled(enabled: Boolean) = with(binding) {
        rowWifiUpdates.isEnabled = enabled
        rowWifiUpdates.alpha = if (enabled) 1f else 0.5f
        switchWifiUpdates.isEnabled = enabled
    }

    private fun checkUpdateNow() {
        binding.rowCheckNow.isEnabled = false
        Toast.makeText(this, R.string.about_checking_update, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val result = SelfUpdates.checkNow()
                lifecycle.withStarted {
                    if (isFinishing) return@withStarted
                    when {
                        result.infoOrNull != null -> showLiveUpdateDialog(result)
                        result == UpdateState.Failed -> Toast.makeText(
                            this@AboutActivity, R.string.about_check_update_failed, Toast.LENGTH_SHORT
                        ).show()
                        result == UpdateState.Current -> Toast.makeText(
                            this@AboutActivity, R.string.about_is_latest, Toast.LENGTH_SHORT
                        ).show()
                        else -> Unit
                    }
                }
            } finally {
                binding.rowCheckNow.isEnabled = true
            }
        }
    }

    /** Only called by the manual check. State changes alone never create a dialog. */
    private fun showLiveUpdateDialog(initial: UpdateState) {
        val builder = MaterialAlertDialogBuilder(this)
        val content = DialogSelfUpdateBinding.inflate(layoutInflater.cloneInContext(builder.context))
        val dialog = builder
            .setView(content.root)
            .setNegativeButton(R.string.update_skip_version, null)
            .setPositiveButton(R.string.download, null)
            .create()
        var displayedVersionCode: Long? = null
        var showsInstall = false

        fun render(state: UpdateState) {
            val info = state.infoOrNull
            if (info != null) {
                dialog.setTitle(getString(R.string.update_found_title, info.versionName))
                val changelog = info.changelog.ifBlank { getString(R.string.update_no_changelog) }
                if (displayedVersionCode != info.versionCode || content.changelog.text.toString() != changelog) {
                    displayedVersionCode = info.versionCode
                    content.changelog.text = changelog
                    content.changelogScroll.scrollTo(0, 0)
                }
            } else if (state != UpdateState.Checking) {
                dialog.dismiss()
                return
            }

            bindUpdateStatus(content.updateStatus, content.updateProgress, state)
            showsInstall = state is UpdateState.Ready
            val hasActions = state is UpdateState.Manual || showsInstall
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).isVisible = hasActions
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
                isVisible = hasActions
                setText(if (showsInstall) R.string.download_install else R.string.download)
            }
        }

        dialog.setTitle(getString(R.string.update_found_title, checkNotNull(initial.infoOrNull).versionName))
        dialog.show()
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener {
            when (val state = SelfUpdates.state.value) {
                is UpdateState.Manual, is UpdateState.Ready -> {
                    val code = state.infoOrNull?.versionCode
                    if (code != null && code == displayedVersionCode) {
                        SelfUpdates.skip(code)
                        dialog.dismiss()
                    }
                }
                else -> Unit
            }
        }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            when (val state = SelfUpdates.state.value) {
                is UpdateState.Manual -> {
                    if (!showsInstall && state.info.versionCode == displayedVersionCode) {
                        dialog.dismiss()
                        UpdateChecker.openDownload(this, state.info)
                    }
                }
                is UpdateState.Ready -> {
                    if (showsInstall && state.info.versionCode == displayedVersionCode) {
                        SelfUpdates.install(this, state.info.versionCode)
                    }
                }
                else -> Unit
            }
        }
        val observer = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                repeatOnLifecycle(Lifecycle.State.STARTED) { SelfUpdates.state.collect { render(it) } }
            } finally {
                // Also dismiss when the Activity's lifecycle ends.
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { observer.cancel() }
        observer.start()
    }

    /**
     * 作者栏分两块：**前辈**（这个项目是 fork 来的，原先的作者 / 协作者都算前辈）
     * 和**维护者**（现在是我）。
     */
    private fun bindDevelopers() {
        addEntry(
            binding.groupPredecessor, R.drawable.cont_author, "bggRGjQaUbCoE",
            getString(R.string.about_role_developer_designer), "https://github.com/bggRGjQaUbCoE"
        )
        addDivider(binding.groupPredecessor)
        addEntry(
            binding.groupPredecessor, R.drawable.cont_klxiaoniu, "klxiaoniu",
            getString(R.string.about_role_developer_collaborator), "https://github.com/klxiaoniu"
        )

        // ★ 致谢（2026-11-01 用户要求）：取号算法参考了这位作者的逆向研究 ✓
        //   头像已内置（res/drawable-nodpi/cont_people11.jpg ✓ 不联网 ✓）
        //   只署作者、不表明仓库 ✓（作者本人要求）
        addEntry(
            binding.groupThanks, R.drawable.cont_people11, "People-11",
            getString(R.string.about_role_thanks), "https://github.com/People-11"
        )

        addDivider(binding.groupThanks)
        addEntry(
            binding.groupThanks, R.drawable.cont_xx572959496, "xx572959496",
            getString(R.string.about_thanks_pr28),
            "https://github.com/kongwufang/c001apk_next/pull/28",
        ).subtitle.apply {
            maxLines = Int.MAX_VALUE
            ellipsize = null
        }

        // 维护者就我一个人；GitHub 资料里写的 bio 拉到之后，补在这条下面当一行小字
        val me = addEntry(
            binding.groupMaintainer, R.drawable.cont_kongwufang, maintainerUser,
            getString(R.string.about_role_maintainer), "https://github.com/$maintainerUser"
        )
        lifecycleScope.launch {
            val bio = GitHubProfile.fetchBio(maintainerUser) ?: return@launch
            me.bio.text = bio
            me.bio.visibility = View.VISIBLE
        }
    }

    /** 反馈：仓库地址（固定）+ 装机量统计 + 服务端下发的群组按钮（可配多个，拉不到就不显示） */
    private fun bindFeedback() {
        val repoUrl = getString(R.string.about_source_code_url)
        addLink(
            binding.groupFeedback,
            getString(R.string.about_view_source_code, "GitHub"),
            repoUrl,
        ) { UpdateChecker.openExternal(this, repoUrl) }

        // 装机量统计页。走 openLink 而不是 openExternal：它要遵守用户在设置里选的
        // 「外部浏览器 / 应用内 WebView」；域名由第一方接口配置下发（且由 LinkGuard 动态信任），
        // 所以不会触发风险提示或外跳确认。
        addLink(
            binding.groupFeedback,
            getString(R.string.about_install_stats),
            getString(R.string.about_install_stats_desc),
        ) { NetWorkUtil.openLink(this, statsUrl, getString(R.string.about_install_stats)) }

        lifecycleScope.launch {
            UpdateChecker.fetchOrgLinks().forEach { link ->
                addLink(binding.groupFeedback, link.name, link.url) {
                    UpdateChecker.openExternal(this@AboutActivity, link.url, "无法打开群组链接")
                }
            }
        }
    }

    /** 开源许可证：条目多，全列在一张卡片里，副标题是「作者 · 许可证」，点了跳仓库 */
    private fun bindLicenses() {
        LICENSES.forEach { license ->
            addLink(
                binding.groupLicense,
                license.name,
                "${license.author} · ${license.license}",
            ) { UpdateChecker.openExternal(this, license.url) }
        }
    }

    /** 往容器里塞一条「头像 + 标题 + 副标题 + 右箭头」，点了跳外部浏览器 */
    private fun addEntry(
        container: LinearLayout,
        avatar: Int,
        title: String,
        subtitle: String,
        url: String,
    ): ItemAboutEntryBinding {
        val item = ItemAboutEntryBinding.inflate(layoutInflater, container, false)
        item.avatar.setImageResource(avatar)
        item.title.text = title
        item.subtitle.text = subtitle
        item.root.setOnClickListener { UpdateChecker.openExternal(this, url) }
        container.addView(item.root)
        return item
    }

    /** 往容器里塞一条「标题 + 副标题 + 右箭头」 */
    private fun addLink(
        container: LinearLayout,
        title: String,
        subtitle: String,
        onClick: () -> Unit,
    ) {
        val item = ItemAboutLinkBinding.inflate(layoutInflater, container, false)
        item.title.text = title
        item.subtitle.text = subtitle
        item.root.setOnClickListener { onClick() }
        container.addView(item.root)
    }

    /** 条目之间的 1px 分隔线，左端缩进到头像右侧（与标题文字对齐） */
    private fun addDivider(container: LinearLayout) {
        val divider = View(this)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        lp.marginStart = (72 * resources.displayMetrics.density).toInt()
        divider.layoutParams = lp
        divider.setBackgroundColor(
            MaterialColors.getColor(divider, com.google.android.material.R.attr.colorSurfaceVariant)
        )
        container.addView(divider)
    }

    private data class License(
        val name: String,
        val author: String,
        val license: String,
        val url: String,
    )

    private companion object {
        const val APACHE_2 = "Apache-2.0"
        const val MIT = "MIT"
        const val GPL_V3 = "GPL-3.0"

        val LICENSES = listOf(
            License("kotlin", "JetBrains", APACHE_2, "https://github.com/JetBrains/kotlin"),
            License("AndroidX", "Google", APACHE_2, "https://github.com/androidx/androidx"),
            License(
                "material-components-android", "Google", APACHE_2,
                "https://github.com/material-components/material-components-android"
            ),
            License("RikkaX", "RikkaApps", MIT, "https://github.com/RikkaApps/RikkaX"),
            License("LSPosed", "LSPosed", GPL_V3, "https://github.com/LSPosed/LSPosed"),
            License("LibChecker", "LibChecker", APACHE_2, "https://github.com/LibChecker/LibChecker"),
            License(
                "Hide-My-Applist", "Dr-TSNG", GPL_V3,
                "https://github.com/Dr-TSNG/Hide-My-Applist"
            ),
            License("okhttp", "square", APACHE_2, "https://github.com/square/okhttp"),
            License("retrofit", "square", APACHE_2, "https://github.com/square/retrofit"),
            License("glide", "bumptech", APACHE_2, "https://github.com/bumptech/glide"),
            License("jBCrypt", "jeremyh", APACHE_2, "https://github.com/jeremyh/jBCrypt"),
            License("flexbox-layout", "google", APACHE_2, "https://github.com/google/flexbox-layout"),
            License(
                "glide-transformations", "wasabeef", APACHE_2,
                "https://github.com/wasabeef/glide-transformations"
            ),
            License("jsoup", "jhy", MIT, "https://github.com/jhy/jsoup"),
            License(
                "NineGridImageView", "plain-dev", MIT,
                "https://github.com/plain-dev/NineGridImageView"
            ),
            License("mojito", "mikaelzero", APACHE_2, "https://github.com/mikaelzero/mojito"),
            License(
                "CircleIndicator", "ongakuer", APACHE_2,
                "https://github.com/ongakuer/CircleIndicator"
            ),
            License("libraries", "zhaobozhen", MIT, "https://github.com/zhaobozhen/libraries"),
            License("dagger", "google", APACHE_2, "https://github.com/google/dagger"),
            License(
                "SmoothInputLayout", "AlexMofer", APACHE_2,
                "https://github.com/AlexMofer/SmoothInputLayout"
            ),
        )
    }
}
