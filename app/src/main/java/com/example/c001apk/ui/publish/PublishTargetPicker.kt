package com.example.c001apk.ui.publish

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.example.c001apk.di.Api1Service
import com.example.c001apk.util.PrefManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query
import java.math.BigDecimal

/** Only discovery and permission checks: this interface never publishes or changes a target. */
internal interface PublishTargetApi {
    @GET("/v6/member/recentFeedTargetList")
    suspend fun recent(@Query("page") page: Int): Response<JsonObject>

    // Official discovery URLs are page/dataList route values, not standalone v6 APIs.
    @GET("/v6/page/dataList")
    suspend fun topics(@Query("page") page: Int,
        @Query("url") route: String = "/topic/hotTagList?hotType=total&recommend=1"): Response<JsonObject>

    @GET("/v6/page/dataList")
    suspend fun products(@Query("page") page: Int,
        @Query("url") route: String = "/product/categoryDetailList?type=category&id=0"): Response<JsonObject>

    @GET("/v6/page/dataList")
    suspend fun apps(@Query("page") page: Int,
        @Query("url") route: String = "/apk/apkStatList?type=today&column=commentnum"): Response<JsonObject>

    @GET("/v6/search")
    suspend fun search(@Query("type") type: String, @Query("searchValue") value: String,
                       @Query("page") page: Int, @Query("firstItem") first: String,
                       @Query("lastItem") last: String): Response<JsonObject>

    @GET("/v6/topic/newTagDetail")
    suspend fun topicDetail(@Query("tag") title: String): Response<JsonObject>

    @GET("/v6/product/detail")
    suspend fun productDetail(@Query("id") id: String): Response<JsonObject>

    @FormUrlEncoded
    @POST("/v6/topic/checkPublishLimit")
    suspend fun checkTopic(@Field("tags") title: String,
                           @Field("feedType") feedType: String = "feed"): Response<JsonObject>

    @GET("/v6/feed/checkSubTabPublishLimit")
    suspend fun checkSubTab(@Query("targetType") type: String, @Query("targetId") id: String,
                            @Query("subTabId") subTabId: String,
                            @Query("subTabTitle") subTabTitle: String): Response<JsonObject>
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface PublishTargetEntryPoint {
    @Api1Service fun retrofit(): Retrofit
}

/**
 * Activity-owned, dialog-only publishing destination controller. The parent owns submission.
 * Pass the same savedInstanceState to this constructor and [saveState] from onSaveInstanceState.
 * [initial] is used only if there is no saved destination; callers resolve launch/draft fallback.
 * All entry points are intended for the main thread (as are Activity UI and lifecycleScope).
 */
class PublishTargetPicker(
    private val activity: FragmentActivity,
    container: ViewGroup,
    initial: PublishDestination = PublishDestination(),
    savedState: Bundle? = null,
    private val onChanged: ((PublishDestination) -> Unit)? = null,
) {
    private data class Account(val uid: String, val generation: Long)
    private fun account(): Account = synchronized(PrefManager) {
        Account(PrefManager.uid, PrefManager.messageAccountGeneration)
    }
    private val selectionAccount = savedState?.takeIf { it.containsKey(STATE_UID) }?.let {
        Account(it.getString(STATE_UID).orEmpty(), it.getLong(STATE_GENERATION))
    } ?: account()

    @Suppress("DEPRECATION")
    var destination: PublishDestination = try {
        savedState?.getParcelable<PublishDestination>(STATE_DESTINATION) ?: initial
    } catch (_: RuntimeException) { initial }
        private set

    private val api by lazy {
        EntryPointAccessors.fromApplication(activity.applicationContext, PublishTargetEntryPoint::class.java)
            .retrofit().create(PublishTargetApi::class.java)
    }
    private var generation = 0L
    private var pending: Job? = null
    private var validating = false
    private val targetButton = button("") { showPicker() }
    private val subTabButton = button("") { showSubTabs() }
    private val removeButton = button("移除发布目标") {
        MaterialAlertDialogBuilder(activity).setTitle("移除发布目标？")
            .setMessage("同时清除子板块及其附加信息。")
            .setNegativeButton("取消", null).setPositiveButton("移除") { _, _ ->
                if (validating) return@setPositiveButton
                invalidatePending()
                applyDestination(PublishDestination())
            }.show()
    }

    init {
        container.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(targetButton)
            addView(subTabButton)
            addView(removeButton)
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        render()
    }

    fun saveState(out: Bundle) {
        out.putParcelable(STATE_DESTINATION, destination)
        out.putString(STATE_UID, selectionAccount.uid)
        out.putLong(STATE_GENERATION, selectionAccount.generation)
    }

    /** Rechecks server permissions immediately before the parent's actual publish call. */
    suspend fun validateForPublish(): Boolean {
        if (validating) { feedback("正在检查发布目标，请稍候。"); return false }
        // Cancel any in-progress selection; it must not overwrite a validated destination later.
        val token = invalidatePending()
        val expected = destination
        if (!checkAccount()) return false
        if (!localValidation(expected)) return false
        validating = true
        targetButton.isEnabled = false
        subTabButton.isEnabled = false
        removeButton.isEnabled = false
        return try {
            preflight(expected)
            if (token != generation || expected != destination) {
                feedback("发布目标已更改，请重新发布。")
                false
            } else checkAccount()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: PickerFailure) {
            feedback(error.message ?: "发布目标权限检查未通过。")
            false
        } catch (_: Exception) {
            feedback("无法验证发布目标，请检查网络后重试。")
            false
        } finally {
            validating = false
            targetButton.isEnabled = true
            subTabButton.isEnabled = true
            removeButton.isEnabled = true
        }
    }

    private fun button(label: String, action: () -> Unit) = MaterialButton(activity).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun render() {
        targetButton.text = "发布到：${destination.target?.title ?: "未选择"}"
        val dataLabel = when (destination.subTab?.id) {
            "1" -> destination.subData.takeIf { it.isNotBlank() }?.let { "$it 小时" }.orEmpty()
            "2" -> if (destination.subData.isNotBlank()) "已填写跑分" else ""
            else -> destination.subData
        }
        val extra = listOf(dataLabel, destination.subCategory).filter { it.isNotBlank() }.joinToString(" · ")
        subTabButton.text = "子板块：${destination.subTab?.title ?: "未选择"}${if (extra.isEmpty()) "" else "（$extra）"}"
        subTabButton.visibility = if (destination.target?.type in setOf("tag", "product_phone")) View.VISIBLE else View.GONE
        removeButton.visibility = if (destination.target != null) View.VISIBLE else View.GONE
    }

    private fun applyDestination(value: PublishDestination) {
        destination = value
        render()
        onChanged?.invoke(value)
    }

    private fun invalidatePending(): Long {
        generation++
        pending?.cancel()
        pending = null
        return generation
    }

    private fun checkAccount(): Boolean {
        if (account() == selectionAccount) return true
        feedback("账号已切换，请退出发布页后重新打开，避免使用其他账号的发布目标。")
        return false
    }

    private enum class Source(val title: String, val searchType: String?) {
        RECENT("最近", null), TOPIC("话题", "feedTopic"), PRODUCT("产品", "product"), APP("应用", "localApkGame")
    }

    private fun showPicker() {
        if (validating || !checkAccount()) return
        invalidatePending()
        val pickerAccount = account()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        val tabs = TabLayout(activity)
        Source.values().forEach { tabs.addTab(tabs.newTab().setText(it.title)) }
        content.addView(tabs)
        val searchLayout = TextInputLayout(activity).apply { hint = "输入关键词后点击搜索" }
        val queryInput = TextInputEditText(activity).apply { isSingleLine = true }
        searchLayout.addView(queryInput)
        content.addView(searchLayout)
        val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val status = TextView(activity).apply { setPadding(0, dp(8), 0, dp(8)) }
        val rows = ArrayList<PublishTarget>()
        val labels = ArrayList<String>()
        val adapter = ArrayAdapter(activity, android.R.layout.simple_list_item_1, labels)
        val list = ListView(activity).apply { this.adapter = adapter }
        val search = button("搜索") {}
        val reset = button("推荐列表") {}
        val more = button("加载更多") {}
        actions.addView(search, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(reset, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(actions)
        content.addView(status)
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))
        content.addView(more)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle("选择发布目标")
            .setView(content).setNegativeButton("取消", null).create()
        var source = Source.RECENT
        var query = ""
        var page = 0
        var first = ""
        var last = ""
        var loading = false
        var exhausted = false
        var request: Job? = null
        var requestGeneration = 0L
        fun isCurrent(token: Long) = dialog.isShowing && token == requestGeneration && account() == pickerAccount
        fun load(clear: Boolean) {
            if (!checkAccount()) return
            if (!clear && (loading || exhausted)) return
            requestGeneration++
            val token = requestGeneration
            request?.cancel()
            if (clear) {
                rows.clear(); labels.clear(); adapter.notifyDataSetChanged()
                page = 0; first = ""; last = ""; exhausted = false
            }
            val nextPage = page + 1
            val requestedSource = source
            val requestedQuery = query
            loading = true
            more.isEnabled = false
            status.text = "正在加载…"
            request = activity.lifecycleScope.launch {
                try {
                    val response = if (requestedQuery.isNotBlank()) {
                        api.search(requestedSource.searchType ?: throw PickerFailure("请先选择话题、产品或应用分类。"),
                            requestedQuery, nextPage, first, last)
                    } else when (requestedSource) {
                        Source.RECENT -> api.recent(nextPage)
                        Source.TOPIC -> api.topics(nextPage)
                        Source.PRODUCT -> api.products(nextPage)
                        Source.APP -> api.apps(nextPage)
                    }
                    val body = checkedBody(response)
                    val incoming = flattenTargets(body)
                    if (!isCurrent(token)) return@launch
                    val existing = rows.map { it.type to it.id }.toHashSet()
                    val added = incoming.filter { existing.add(it.type to it.id) }
                    rows.addAll(added)
                    labels.addAll(added.map { "${it.title} · ${typeLabel(it.type)}" })
                    adapter.notifyDataSetChanged()
                    if (first.isEmpty()) first = incoming.firstOrNull()?.id.orEmpty()
                    last = incoming.lastOrNull()?.id ?: last
                    page = nextPage
                    // Some discovery endpoints ignore page. Never offer an endless duplicate loop.
                    exhausted = incoming.isEmpty() || added.isEmpty()
                    status.text = if (rows.isEmpty()) "没有可用目标，请更换分类或关键词。"
                        else if (exhausted) "已加载 ${rows.size} 个目标，没有更多结果。" else "已加载 ${rows.size} 个目标"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: PickerFailure) {
                    if (isCurrent(token)) status.text = error.message
                } catch (_: Exception) {
                    if (isCurrent(token)) status.text = "加载失败，请点击加载更多重试。"
                } finally {
                    if (isCurrent(token)) {
                        loading = false
                        more.isEnabled = !exhausted
                    } else if (dialog.isShowing && account() != pickerAccount) {
                        status.text = "账号已切换，请关闭此窗口并重新打开发布页。"
                    }
                }
            }
        }
        search.setOnClickListener {
            if (source.searchType == null) { feedback("请先选择话题、产品或应用分类再搜索。"); return@setOnClickListener }
            val value = queryInput.text?.toString()?.trim().orEmpty()
            if (value.isEmpty()) { queryInput.error = "请输入关键词"; return@setOnClickListener }
            if (value.length > 100) { queryInput.error = "关键词请勿超过 100 字"; return@setOnClickListener }
            query = value
            load(true)
        }
        reset.setOnClickListener { query = ""; queryInput.setText(""); load(true) }
        more.setOnClickListener { load(false) }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                source = Source.values()[tab.position]
                query = ""; queryInput.setText("")
                search.isEnabled = source.searchType != null
                searchLayout.visibility = if (source.searchType == null) View.GONE else View.VISIBLE
                load(true)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        list.setOnItemClickListener { _, _, position, _ ->
            val target = rows.getOrNull(position) ?: return@setOnItemClickListener
            if (!checkAccount()) return@setOnItemClickListener
            // Dismiss first: dismiss cancels discovery only, never the following permission check.
            dialog.dismiss()
            choose(PublishDestination(target = target)) // changing target always clears subtab data
        }
        dialog.setOnDismissListener { requestGeneration++; request?.cancel() }
        dialog.show()
        search.isEnabled = false
        searchLayout.visibility = View.GONE
        load(true)
    }

    private fun showSubTabs() {
        if (validating || !checkAccount()) return
        val target = destination.target ?: return
        val token = invalidatePending()
        if (target.subTabs.isEmpty() && target.type in setOf("tag", "product_phone")) {
            val progress = MaterialAlertDialogBuilder(activity).setMessage("正在加载子板块…")
                .setNegativeButton("取消", null).create()
            progress.setOnDismissListener { if (token == generation) invalidatePending() }
            progress.show()
            pending = activity.lifecycleScope.launch {
                try {
                    val body = checkedBody(if (target.type == "tag") api.topicDetail(target.title) else api.productDetail(target.id))
                    val hydrated = detailTarget(body, target)
                        ?: throw PickerFailure("无法获取当前目标的子板块，请稍后重试。")
                    if (token != generation || destination.target != target || !checkAccount()) return@launch
                    if (hydrated.subTabs.isEmpty()) feedback("此目标没有可选择的子板块。")
                    else {
                        // Metadata only: retain the selection and extras, and do not manufacture tabs.
                        applyDestination(destination.copy(target = hydrated))
                        showSubTabDialog(hydrated)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: PickerFailure) { if (token == generation) feedback(error.message ?: "子板块加载失败。") }
                catch (_: Exception) { if (token == generation) feedback("子板块加载失败，请检查网络后重试。") }
                finally { progress.setOnDismissListener(null); progress.dismiss() }
            }
        } else showSubTabDialog(target)
    }

    private fun showSubTabDialog(target: PublishTarget) {
        val token = generation
        val tabs = target.subTabs.filter { it.id.isNotBlank() && it.id != "0" }
        MaterialAlertDialogBuilder(activity).setTitle("选择子板块")
            .setItems((listOf("不选择子板块") + tabs.map { it.title }).toTypedArray()) { _, index ->
                if (validating || token != generation || destination.target != target || !checkAccount()) return@setItems
                if (index == 0) choose(PublishDestination(target))
                else {
                    val subTab = tabs[index - 1]
                    when (subTab.id) {
                        "1", "2" -> showSpecialData(target, subTab)
                        "5" -> showNumericData(target, subTab)
                        "6" -> showFinalPriceData(target, subTab)
                        else -> choose(PublishDestination(target, subTab))
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    /** Form values are temporary until the normal permission preflight succeeds. */
    private fun showSpecialData(target: PublishTarget, subTab: PublishSubTab) {
        val token = generation
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), dp(8))
        }
        val battery = subTab.id == "1"
        root.addView(TextView(activity).apply {
            text = if (battery) "填写续航小时数，确认时按官方规则取最近的 0.5 小时。"
                else "至少填写一类正数跑分；GeekBench 单核、多核须同时填写。留空或 0 表示不填写该项。"
            setPadding(0, dp(8), 0, dp(12))
        })
        val previous = if (destination.subTab?.id == subTab.id) destination.subData else ""
        val scores = benchmarkRules(subTab.ruleJson)
        val previousScores = parseObject(previous)
        val fields = linkedMapOf<String, TextInputEditText>()
        fun addField(key: String, label: String, initial: String) {
            val layout = TextInputLayout(activity).apply { hint = label }
            val input = TextInputEditText(activity).apply {
                inputType = if (battery) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    else InputType.TYPE_CLASS_NUMBER
                isSingleLine = true
                setText(initial)
            }
            fields[key] = input
            layout.addView(input)
            root.addView(layout)
        }
        if (battery) {
            val bounds = batteryBounds(subTab.ruleJson)
            addField("hours", "续航小时数（${bounds.minimum}–${bounds.maximum}，必填）", previous)
        } else scores.forEach { rule ->
            addField(rule.key, "${rule.label}（${rule.minimum}–${rule.maximum}）",
                previousScores?.let { text(it, rule.key) }.orEmpty())
        }
        val error = TextView(activity).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(error)
        val scroll = ScrollView(activity).apply { addView(root) }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(subTab.title).setView(scroll)
            .setNegativeButton("取消", null).setPositiveButton("检查并选择", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val result = if (battery) validateBatteryData(fields.getValue("hours").text.toString(), subTab.ruleJson)
                    else validateBenchmarkData(fields.mapValues { it.value.text.toString() }, subTab.ruleJson)
                if (result.error != null) { error.text = result.error; return@setOnClickListener }
                if (validating || token != generation || destination.target != target || !checkAccount()) {
                    dialog.dismiss(); return@setOnClickListener
                }
                dialog.dismiss()
                choose(PublishDestination(target, subTab, result.wireValue.orEmpty()))
            }
        }
        dialog.show()
    }

    private fun showNumericData(target: PublishTarget, subTab: PublishSubTab) {
        val token = generation
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
        }
        val inputLayout = TextInputLayout(activity).apply { hint = "反馈等级（1 较低、2 一般、3 次要、4 严重、5 致命）" }
        val input = TextInputEditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            if (destination.subTab?.id == subTab.id) setText(destination.subData)
        }
        inputLayout.addView(input)
        root.addView(inputLayout)
        var category = destination.subCategory.takeIf { it in subTab.categories }.orEmpty()
        val categoryButton = button("分类：${category.ifEmpty { "未选择（可选）" }}") {}
        if (subTab.categories.isNotEmpty()) {
            root.addView(categoryButton)
            categoryButton.setOnClickListener {
                val choices = listOf("不选择分类") + subTab.categories
                MaterialAlertDialogBuilder(activity).setTitle("分类（可选）")
                    .setItems(choices.toTypedArray()) { _, position ->
                        category = if (position == 0) "" else subTab.categories[position - 1]
                        categoryButton.text = "分类：${category.ifEmpty { "未选择（可选）" }}"
                    }.setNegativeButton("取消", null).show()
            }
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(subTab.title).setView(root)
            .setNegativeButton("取消", null).setPositiveButton("检查并选择", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text?.toString()?.trim().orEmpty()
                if (!validFeedbackLevel(value)) { inputLayout.error = "请输入 1–5 的整数反馈等级"; return@setOnClickListener }
                if (token != generation || destination.target != target || !checkAccount()) { dialog.dismiss(); return@setOnClickListener }
                dialog.dismiss()
                choose(PublishDestination(target, subTab, value, category))
            }
        }
        dialog.show()
    }

    /** No configuration metadata is available yet: require the official ID, never invent one. */
    private fun showFinalPriceData(target: PublishTarget, subTab: PublishSubTab) {
        val token = generation
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), dp(8))
        }
        root.addView(TextView(activity).apply {
            text = "到手价、配置 ID 和配置名称均为必填。配置 ID 必须是官方产品配置的正整数 ID，不是产品 ID，也不是列表序号；请从官方配置资料确认，勿猜测。"
            setPadding(0, dp(8), 0, dp(12))
        })
        val previous = if (destination.subTab?.id == subTab.id) {
            validateFinalPriceJson(destination.subData).wireValue?.let { parseObject(it) }
        } else null
        fun field(key: String, label: String, type: Int): TextInputEditText {
            val layout = TextInputLayout(activity).apply { hint = label }
            val input = TextInputEditText(activity).apply {
                inputType = type
                isSingleLine = true
                setText(previous?.let { text(it, key) }.orEmpty())
            }
            layout.addView(input)
            root.addView(layout)
            return input
        }
        val price = field("final_price", "到手价（元，必填，最多 7 位整数、2 位小数）",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val configId = field("config_id", "官方配置 ID（正整数，必填）", InputType.TYPE_CLASS_NUMBER)
        val configName = field("config_name", "配置名称（必填）", InputType.TYPE_CLASS_TEXT)
        val error = TextView(activity).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(error)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(subTab.title)
            .setView(ScrollView(activity).apply { addView(root) })
            .setNegativeButton("取消", null).setPositiveButton("检查并选择", null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val result = validateFinalPrice(price.text?.toString().orEmpty(),
                    configId.text?.toString().orEmpty(), configName.text?.toString().orEmpty())
                if (result.error != null) { error.text = result.error; return@setOnClickListener }
                if (validating || token != generation || destination.target != target || !checkAccount()) {
                    dialog.dismiss(); return@setOnClickListener
                }
                dialog.dismiss()
                choose(PublishDestination(target, subTab, result.wireValue.orEmpty()))
            }
        }
        dialog.show()
    }

    private fun choose(value: PublishDestination) {
        if (validating || !checkAccount() || !localValidation(value)) return
        val token = invalidatePending()
        val expectedAccount = account()
        val progress = MaterialAlertDialogBuilder(activity).setMessage("正在检查发布权限…")
            .setNegativeButton("取消", null).create()
        progress.setOnCancelListener { if (token == generation) invalidatePending() }
        progress.setOnDismissListener { if (token == generation) invalidatePending() }
        progress.show()
        pending = activity.lifecycleScope.launch {
            try {
                preflight(value)
                if (token == generation && account() == expectedAccount && checkAccount()) {
                    applyDestination(value)
                } else if (account() != expectedAccount) {
                    feedback("账号已切换，未应用发布目标。请重新打开发布页。")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: PickerFailure) {
                if (token == generation) feedback(error.message ?: "发布权限检查未通过，已保留原选择。")
            } catch (_: Exception) {
                if (token == generation) feedback("网络检查失败，已保留原选择，请重试。")
            } finally {
                // Remove listener before programmatic dismiss so this job does not cancel itself.
                progress.setOnDismissListener(null)
                progress.dismiss()
            }
        }
    }

    private fun localValidation(value: PublishDestination): Boolean {
        val error = destinationValidationError(value)
        if (error != null) feedback(error)
        return error == null
    }

    private suspend fun preflight(value: PublishDestination) {
        fun requireAccount() {
            if (account() != selectionAccount) throw PickerFailure("账号已切换，已取消权限检查，请重新打开发布页。")
        }
        requireAccount()
        val target = value.target ?: return
        if (target.type == "tag") {
            checkedPermission(api.checkTopic(target.title))
            requireAccount()
        }
        value.subTab?.let {
            requireAccount()
            checkedPermission(api.checkSubTab(if (target.type == "tag") "feed_tag" else target.type,
                target.id, it.id, it.title))
            requireAccount()
        }
    }

    private fun feedback(message: String) {
        if (!activity.isFinishing && !activity.isDestroyed) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private class PickerFailure(message: String) : Exception(message)

    companion object {
        private const val STATE_DESTINATION = "publishTargetPicker.destination"
        private const val STATE_UID = "publishTargetPicker.uid"
        private const val STATE_GENERATION = "publishTargetPicker.accountGeneration"

        internal data class DataValidation(val wireValue: String? = null, val error: String? = null)
        internal data class NumericBounds(val minimum: BigDecimal, val maximum: BigDecimal)
        internal data class BenchmarkRule(val key: String, val label: String, val minimum: BigDecimal, val maximum: BigDecimal)

        private fun parseObject(value: String): JsonObject? = try {
            JsonParser.parseString(value).takeIf { it.isJsonObject }?.asJsonObject
        } catch (_: RuntimeException) { null }

        // Bounded decimal syntax deliberately rejects NaN, infinity, exponent and oversized input.
        private fun number(value: String): BigDecimal? = value.takeIf {
            it.matches(Regex("[0-9]{1,18}(\\.[0-9]{1,6})?"))
        }?.toBigDecimalOrNull()

        internal fun validFeedbackLevel(value: String): Boolean = value.matches(Regex("[1-5]"))

        internal fun batteryBounds(ruleJson: String = ""): NumericBounds {
            val rule = parseObject(ruleJson)
            fun positive(key: String, fallback: String) = rule?.let { text(it, key) }
                ?.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO && it.toFloat().isFinite() }
                ?: BigDecimal(fallback)
            return NumericBounds(positive("min", "2.0"), positive("max", "17.0"))
        }

        /** Official battery data is a plain float string, rounded with rint(hours * 2) / 2. */
        internal fun validateBatteryData(input: String, ruleJson: String = ""): DataValidation {
            val bounds = batteryBounds(ruleJson)
            val value = number(input.trim())
                ?: return DataValidation(error = "请输入有效的续航小时数。")
            fun inRange(number: BigDecimal) = number >= bounds.minimum && number <= bounds.maximum
            if (!inRange(value)) return DataValidation(error = "续航小时数应在 ${bounds.minimum}–${bounds.maximum} 范围内。")
            val rounded = (Math.rint((value.toFloat() * 2f).toDouble()).toFloat() / 2f).toString()
            if (!inRange(BigDecimal(rounded))) return DataValidation(error = "取整后的续航小时数超出范围，请调整数值。")
            return DataValidation(wireValue = rounded)
        }

        internal fun benchmarkRules(ruleJson: String = ""): List<BenchmarkRule> {
            val metadata = parseObject(ruleJson)
            val defaults = listOf(
                BenchmarkRule("antutu_score", "安兔兔跑分", BigDecimal("500000"), BigDecimal("5000000")),
                BenchmarkRule("geek_bench_single_score", "GeekBench 单核", BigDecimal("900"), BigDecimal("5000")),
                BenchmarkRule("geek_bench_multi_score", "GeekBench 多核", BigDecimal("2000"), BigDecimal("15000")),
                BenchmarkRule("3d_mark_score", "WildLife Extreme", BigDecimal("2000"), BigDecimal("12000")),
            )
            return defaults.map { default ->
                val rule = metadata?.get(default.key)?.takeIf { it.isJsonObject }?.asJsonObject
                fun bound(key: String, fallback: BigDecimal): BigDecimal {
                    val chosen = rule?.let { text(it, key) }?.takeIf { it.isNotBlank() }
                        ?: rule?.let { text(it, "default_$key") }?.takeIf { it.isNotBlank() }
                    return chosen?.toBigDecimalOrNull()?.takeIf { it.toFloat().isFinite() } ?: fallback
                }
                default.copy(label = rule?.let { text(it, "name") }?.takeIf { it.isNotBlank() } ?: default.label,
                    minimum = bound("min", default.minimum), maximum = bound("max", default.maximum))
            }
        }

        /** Returns the JSON string that is sent as the single plain tsubdata field. */
        internal fun validateBenchmarkData(input: Map<String, String>, ruleJson: String = ""): DataValidation {
            val rules = benchmarkRules(ruleJson)
            if (input.keys.any { key -> rules.none { it.key == key } }) return DataValidation(error = "跑分数据包含未知字段。")
            val values = linkedMapOf<String, BigDecimal>()
            for (rule in rules) {
                val raw = input[rule.key]?.trim().orEmpty()
                val value = if (raw.isEmpty()) BigDecimal.ZERO else raw.takeIf {
                    it.matches(Regex("[0-9]{1,10}"))
                }?.toIntOrNull()?.toBigDecimal()
                    ?: return DataValidation(error = "${rule.label}请输入有效非负整数。")
                if (value > BigDecimal.ZERO && (value < rule.minimum || value > rule.maximum)) {
                    return DataValidation(error = "${rule.label}数值应在 ${rule.minimum}–${rule.maximum} 范围内。")
                }
                values[rule.key] = value
            }
            val single = values.getValue("geek_bench_single_score") > BigDecimal.ZERO
            val multi = values.getValue("geek_bench_multi_score") > BigDecimal.ZERO
            if (single != multi) return DataValidation(error = "GeekBench 需要单核和多核都填写。")
            if (values.values.none { it > BigDecimal.ZERO }) return DataValidation(error = "请至少填写一类正数跑分数据。")
            val json = JsonObject()
            values.filterValues { it > BigDecimal.ZERO }.forEach { (key, value) -> json.addProperty(key, value) }
            return DataValidation(wireValue = json.toString())
        }

        internal fun validateBenchmarkJson(input: String, ruleJson: String = ""): DataValidation {
            val json = parseObject(input) ?: return DataValidation(error = "跑分附加信息无效，请重新填写。")
            val values = linkedMapOf<String, String>()
            for ((key, value) in json.entrySet()) {
                if (!value.isJsonPrimitive || (!value.asJsonPrimitive.isNumber && !value.asJsonPrimitive.isString)) {
                    return DataValidation(error = "跑分数值格式无效，请重新填写。")
                }
                values[key] = value.asString
            }
            return validateBenchmarkData(values, ruleJson)
        }

        /** Official FinalPriceUtils normalization, with the editor's bounded decimal syntax. */
        internal fun validateFinalPrice(priceInput: String, configIdInput: String, configNameInput: String): DataValidation {
            val rawPrice = priceInput.trim().removePrefix("¥").removePrefix("￥").trim()
            if (!rawPrice.matches(Regex("^\\d{0,7}(\\.\\d{0,2})?$"))) {
                return DataValidation(error = "到手价最多为 7 位整数、2 位小数，请输入有效正数。")
            }
            val price = rawPrice.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }
                ?: return DataValidation(error = "请填写大于 0 的到手价。")
            val configId = configIdInput.trim().toLongOrNull()?.takeIf { it > 0L }
                ?: return DataValidation(error = "请填写有效的官方配置 ID（正整数）。")
            val configName = configNameInput.trim().takeIf { it.isNotBlank() }
                ?: return DataValidation(error = "请填写配置名称。")
            val json = JsonObject().apply {
                // toPlainString avoids an exponent after stripTrailingZeros (e.g. 100 -> 1E+2).
                addProperty("final_price", BigDecimal(price.stripTrailingZeros().toPlainString()))
                addProperty("config_id", configId)
                addProperty("config_name", configName)
            }
            return DataValidation(wireValue = json.toString())
        }

        /** Import only the current three-field contract; old price-only/unknown data is stale. */
        internal fun validateFinalPriceJson(input: String): DataValidation {
            val invalid = DataValidation(error = "到手价附加信息无效，请重新填写价格和官方配置。")
            val json = parseObject(input) ?: return invalid
            if (json.keySet() != setOf("final_price", "config_id", "config_name")) return invalid
            fun scalar(key: String): String? = json.get(key)?.takeIf {
                it.isJsonPrimitive && (it.asJsonPrimitive.isNumber || it.asJsonPrimitive.isString)
            }?.asString
            val price = scalar("final_price") ?: return invalid
            val id = scalar("config_id") ?: return invalid
            val name = json.get("config_name")?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isString
            }?.asString ?: return invalid
            return validateFinalPrice(price, id, name)
        }

        internal fun destinationValidationError(value: PublishDestination): String? {
            val target = value.target
            val subTab = value.subTab
            // Trust metadata owned by the current target, not stale saved subtab metadata.
            val currentTab = target?.subTabs?.firstOrNull { it.id == subTab?.id }
            return when {
                target == null && (subTab != null || value.subData.isNotBlank() || value.subCategory.isNotBlank()) -> "发布目标为空，请重新选择。"
                target != null && (target.type !in setOf("tag", "product_phone", "apk") || target.id.isBlank() || target.title.isBlank()) -> "不支持的发布目标，请重新选择。"
                subTab != null && (target?.type == "apk" || currentTab == null) -> "子板块不属于当前目标，请重新选择。"
                subTab?.id == "1" && validateBatteryData(value.subData, currentTab?.ruleJson.orEmpty()).error != null -> validateBatteryData(value.subData, currentTab?.ruleJson.orEmpty()).error
                subTab?.id == "2" && validateBenchmarkJson(value.subData, currentTab?.ruleJson.orEmpty()).error != null -> validateBenchmarkJson(value.subData, currentTab?.ruleJson.orEmpty()).error
                subTab?.id == "5" && !validFeedbackLevel(value.subData) -> "请填写 1–5 的整数反馈等级。"
                subTab?.id == "5" && value.subCategory.isNotEmpty() && value.subCategory !in currentTab?.categories.orEmpty() -> "分类已失效，请重新选择子板块分类。"
                subTab?.id == "6" && validateFinalPriceJson(value.subData).error != null -> validateFinalPriceJson(value.subData).error
                subTab?.id !in setOf("1", "2", "5", "6") && value.subData.isNotEmpty() -> "子板块附加信息无效，请重新选择子板块。"
                subTab?.id != "5" && value.subCategory.isNotEmpty() -> "子板块分类无效，请重新选择子板块。"
                else -> null
            }
        }

        private fun typeLabel(type: String): String = when (type) {
            "tag" -> "话题"
            "product_phone" -> "产品"
            "apk" -> "应用"
            else -> "目标"
        }

        /** Traverse only official card containers, never arbitrary nested objects (ads/URLs/etc.). */
        internal fun flattenTargets(root: JsonObject): List<PublishTarget> {
            val result = LinkedHashMap<Pair<String, String>, PublishTarget>()
            fun visit(element: JsonElement?, depth: Int) {
                if (element == null || depth > 20) return
                when {
                    element.isJsonArray -> element.asJsonArray.forEach { visit(it, depth + 1) }
                    element.isJsonObject -> {
                        val obj = element.asJsonObject
                        PublishTarget.fromJson(obj)?.let { result[it.type to it.id] = it }
                        listOf("entities", "data").forEach { key ->
                            obj.get(key)?.takeIf { it.isJsonArray || it.isJsonObject }?.let { visit(it, depth + 1) }
                        }
                    }
                }
            }
            visit(root.get("data"), 0)
            // A few list responses expose entities directly at the envelope level.
            visit(root.get("entities"), 0)
            return result.values.toList()
        }

        /** Detail endpoints sometimes omit the entity discriminator; normalize only this known object. */
        internal fun detailTarget(body: JsonObject, seed: PublishTarget): PublishTarget? {
            flattenTargets(body).firstOrNull { it.type == seed.type && it.id == seed.id }?.let { return it }
            val data = body.get("data")?.takeIf { it.isJsonObject }?.asJsonObject?.deepCopy() ?: return null
            if (text(data, "entityType").isNullOrBlank()) data.addProperty("entityType", when (seed.type) {
                "tag" -> "topic"
                "product_phone" -> "product"
                else -> return null
            })
            if (text(data, "id").isNullOrBlank()) data.addProperty("id", seed.id)
            if (text(data, "title").isNullOrBlank()) data.addProperty("title", seed.title)
            return PublishTarget.fromJson(data)?.takeIf { it.type == seed.type && it.id == seed.id }
        }

        private fun text(obj: JsonObject, key: String): String? = obj.get(key)
            ?.takeIf { it.isJsonPrimitive }?.asString

        /** Permission APIs return empty data to permit, or a nonempty denial string. */
        internal fun checkedPermission(response: Response<JsonObject>) {
            val body = checkedBody(response)
            val data = body.get("data") ?: return
            if (data.isJsonNull) return
            if (!data.isJsonPrimitive || !data.asJsonPrimitive.isString) {
                throw PickerFailure("发布权限返回格式异常，已保留原选择。")
            }
            val denial = data.asString
            if (denial.isNotEmpty()) throw PickerFailure(denial.replace(Regex("<[^>]*>"), "").take(300))
        }

        /** Official Result.isSuccess is status == null || status == 1; status 0 is NOT success. */
        internal fun checkedBody(response: Response<JsonObject>): JsonObject {
            if (!response.isSuccessful) throw PickerFailure("服务器检查失败（HTTP ${response.code()}），已保留原选择。")
            val body = response.body() ?: throw PickerFailure("服务器返回为空，请重试。")
            val errorFields = listOf("error", "errorCode")
            val messageStatusFields = listOf("messageStatus", "message_status")
            val message = (text(body, "message") ?: text(body, "errorMessage"))
                ?.replace(Regex("<[^>]*>"), "")?.take(300)?.takeIf { it.isNotBlank() }
            fun invalidField(key: String, accepted: Set<String>): Boolean {
                val element = body.get(key) ?: return false
                if (element.isJsonNull) return false
                return !element.isJsonPrimitive || text(body, key) !in accepted
            }
            val failed = invalidField("status", setOf("1")) ||
                errorFields.any { invalidField(it, setOf("", "0", "false")) } ||
                messageStatusFields.any { invalidField(it, setOf("", "0", "1")) }
            if (failed) throw PickerFailure(message ?: "服务器未允许此操作（可能需要验证码、绑定手机或申请权限），请在官方客户端处理后重试。")
            // data is an entity (which may legitimately have status=0), NOT another Result.
            return body
        }
    }
}
