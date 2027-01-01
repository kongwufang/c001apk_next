package com.example.c001apk.util

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * 第一方接口地址表。全部由云端配置下发，App 内只硬编码一个 bootstrap 地址。
 *
 * 每次进程启动：
 *   1. 先把上次成功落盘的配置装进内存（离线也能继续用，避免启动时还在用默认地址）；
 *   2. 再后台从 [BOOTSTRAP_URL] 拉一份新的：校验全部通过才整体替换并落盘，
 *      失败/残缺保持原样。
 *
 * 首次安装没有缓存时用 service.houlangs.cn 下的默认地址兜底，保证配置服务暂时不可达也能启动。
 */
data class EndpointUrls(
    val update: String,
    val antoupdate: String,
    val emojipack: String,
    val notice: String,
    val userverify: String,
    val reliablelink: String,
    val report: String,
    val heartbeat: String,
    val stats: String,
) {
    /** 当前配置涉及的 host（用来决定第一方身份头 / Cookie 的作用域）。 */
    val hosts: Set<String> = listOf(
        update, antoupdate, emojipack, notice, userverify,
        reliablelink, report, heartbeat, stats,
    ).mapNotNull { it.toHttpUrlOrNull()?.host?.lowercase() }.toSet()
}

object EndpointConfig {
    /** 唯一硬编码的入口：只向它拿地址配置，其它第一方接口地址全部由配置下发。 */
    const val BOOTSTRAP_URL = "https://service.houlangs.cn/c001apk/appconfig/"

    private const val BOOTSTRAP_HOST = "service.houlangs.cn"
    private const val DEFAULT_BASE = "https://service.houlangs.cn/c001apk/"

    private val DEFAULTS = EndpointUrls(
        update = "${DEFAULT_BASE}update/",
        antoupdate = "${DEFAULT_BASE}antoupdate/",
        emojipack = "${DEFAULT_BASE}emojipack/stable.json",
        notice = "${DEFAULT_BASE}notice/",
        userverify = "${DEFAULT_BASE}userverify/",
        reliablelink = "${DEFAULT_BASE}reliablelink/",
        report = "${DEFAULT_BASE}report/",
        heartbeat = "${DEFAULT_BASE}heartbeat_registration_endpoint/",
        stats = "${DEFAULT_BASE}stats.php",
    )

    @Volatile
    private var current: EndpointUrls = DEFAULTS

    /** 首次成功拿到（缓存或 bootstrap）配置后完成；心跳等活动等配置就绪后再开始。 */
    private val configured = CompletableDeferred<Unit>()

    /** 当前生效的第一方接口地址（每次请求现取，配置替换后立即生效）。 */
    fun current(): EndpointUrls = current

    /** 读取上次成功落盘的配置；没有/损坏就保留默认。 */
    private fun loadCached() {
        val cached = PrefManager.endpointConfig
        if (cached.isNotBlank()) parseConfig(cached)?.let {
            current = it
            configured.complete(Unit)
            AppLog.i(LogModule.NET, "EndpointConfig", "loaded cached endpoints: " + it.hosts.joinToString(","))
        }
    }

    /** 进程启动调用：同步用缓存，随后异步拉新配置。 */
    fun install() {
        loadCached()
        refreshAsync()
    }

    private fun refreshAsync() {
        Thread {
            runCatching { runBlocking { refresh() } }
                .onFailure { AppLog.w(LogModule.NET, "EndpointConfig", "拉取接口地址配置失败", it) }
        }.apply {
            name = "endpoint-config"
            isDaemon = true
        }.start()
    }

    /** 拉一次 bootstrap 配置并原子应用；失败不动旧配置。 */
    internal suspend fun refresh(): Boolean {
        for (attempt in 1..3) {
            val body = UpdateChecker.fetchConfig(BOOTSTRAP_URL)
            if (body == null) {
                AppLog.w(LogModule.NET, "EndpointConfig", "bootstrap fetch failed (attempt $attempt)")
            } else {
                val next = parseConfig(body)
                if (next == null) {
                    AppLog.w(LogModule.NET, "EndpointConfig", "bootstrap payload invalid (attempt $attempt, ${body.length} chars)")
                } else {
                    PrefManager.endpointConfig = body
                    current = next
                    configured.complete(Unit)
                    UpdateChecker.invalidateSnapshot()
                    AppLog.i(LogModule.NET, "EndpointConfig", "endpoints updated: " + next.hosts.joinToString(","))
                    return true
                }
            }
            if (attempt < 3) delay(1500L * attempt)
        }
        AppLog.w(LogModule.NET, "EndpointConfig", "bootstrap failed after 3 attempts; keep previous endpoints")
        return false
    }

    /** 心跳等必须走配置主机（有 IP 绑定）的调用：等首次配置成功，不然宁可这次不报。 */
    suspend fun awaitConfigured() {
        configured.await()
    }

    /** 校验并解析配置；任何一项缺失/非法都整份丢弃，避免半份配置上线。 */
    internal fun parseConfig(json: String?): EndpointUrls? {
        if (json.isNullOrBlank()) return null
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (root.optInt("code", -1) != 0) return null
        val e = root.optJSONObject("endpoints") ?: return null
        return EndpointUrls(
            update = validUrl(e.optString("update")) ?: return null,
            antoupdate = validUrl(e.optString("antoupdate")) ?: return null,
            emojipack = validUrl(e.optString("emojipack")) ?: return null,
            notice = validUrl(e.optString("notice")) ?: return null,
            userverify = validUrl(e.optString("userverify")) ?: return null,
            reliablelink = validUrl(e.optString("reliablelink")) ?: return null,
            report = validUrl(e.optString("report")) ?: return null,
            heartbeat = validUrl(e.optString("heartbeat")) ?: return null,
            stats = validUrl(e.optString("stats")) ?: return null,
        )
    }

    private fun validUrl(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val url = text.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return null
        return url.toString()
    }

    /** 是否是当前配置的第一方主机（含 bootstrap 主机及其子域）。 */
    fun isFirstPartyHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty()) return false
        if (h == BOOTSTRAP_HOST || h.endsWith(".$BOOTSTRAP_HOST")) return true
        return current.hosts.any { h == it || h.endsWith(".$it") }
    }

    /** 测试用：直接设置当前地址表，传 null 恢复默认。 */
    internal fun setCurrentForTest(value: EndpointUrls?) {
        current = value ?: DEFAULTS
    }
}
