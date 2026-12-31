package com.example.c001apk.util

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.c001apk.BuildConfig
import com.example.c001apk.ui.others.HeartbeatBroadcastActivity
import com.example.c001apk.util.heartbeat.*
import com.example.c001apk.util.report.ReportManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** One foreground registration/session. Only registration sends installation/device metadata. */
@Singleton
class StatsBeacon @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commands = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var started = 0
    private var installed = false
    private val stopWhenBackground = Runnable { if (started == 0) { job?.cancel(); job = null } }

    private fun clientBuilder() = SslVerify.apply(OkHttpClient.Builder())
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)

    private val registerClient by lazy {
        clientBuilder().addInterceptor(ServerCookieStore.interceptor()).build()
    }
    private val engine by lazy {
        HeartbeatEngine(
            transport = OkHttpHeartbeatTransport(::buildRegistrationRequest, registerClient,
                clientBuilder().build(), ReportManager::needsSession, ReportManager::acceptSession),
            onCommand = { command -> dispatch(command) },
            monotonicMillis = SystemClock::elapsedRealtime,
            onNotices = { raw -> ingestNotices(JSONObject().put("notices", JSONArray(raw))) },
        )
    }

    fun install(app: Application) {
        if (installed) return
        installed = true
        ReportManager.initialize(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
                handler.removeCallbacks(stopWhenBackground)
                if (started == 1 && job?.isActive != true) {
                    job = scope.launch {
                        // 心跳会话绑定注册 IP；默认 akarin 代理注册再直连旧域名会 409，
                        // 必须等 EndpointConfig 拿到 appconfig 下发的配置主机后再注册。
                        EndpointConfig.awaitConfigured()
                        val result = engine.runForeground()
                        AppLog.i(LogModule.HB, "StatsBeacon", "HB_SESSION ended=$result")
                    }
                }
            }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) handler.postDelayed(stopWhenBackground, 700)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private suspend fun dispatch(command: HeartbeatCommand) {
        AppLog.i(LogModule.HB, "StatsBeacon", "HB_COMMAND type=${command.type}")
        when (command.type) {
            HeartbeatCommandType.REGISTER, HeartbeatCommandType.OFFLINE -> Unit // Engine owns state.
            HeartbeatCommandType.REFRESH_NOTICE -> commands.launch { NoticeRepo.refreshFromHeartbeat() }
            HeartbeatCommandType.CHECK_UPDATE -> commands.launch { SelfUpdates.refreshFromHeartbeat() }
            HeartbeatCommandType.SET_SZLMID -> withContext(Dispatchers.Main) {
                check(HeartbeatSzlmIdCommand.apply(command)) { "Identifier command could not be saved" }
            }
            HeartbeatCommandType.BROADCAST, HeartbeatCommandType.EXIT -> withContext(Dispatchers.Main) {
                val exit = command.type == HeartbeatCommandType.EXIT
                HeartbeatBroadcastActivity.show(ctx, command.title, command.message, exit)
                if (exit) {
                    // Remove the main-process tasks, leaving only the separate broadcast task.
                    val manager = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    manager.appTasks.forEach { task ->
                        val component = task.taskInfo.baseIntent.component
                        if (component?.className != HeartbeatBroadcastActivity::class.java.name) {
                            task.finishAndRemoveTask()
                        }
                    }
                }
            }
        }
    }

    private fun networkKind(): String = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) "cellular"
        else "non_cellular"
    }.getOrDefault("non_cellular")

    private fun ingestNotices(root: JSONObject?) {
        val arr = root?.optJSONArray("notices")
        AppLog.d(LogModule.HB, "StatsBeacon") {
            "HB_NOTICE raw=" + (arr?.length() ?: -1)
        }
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            // 只认白名单字段，多余的键一律丢掉（防止以后有人往里塞执行类字段）
            val clean = JSONObject()
            listOf("id", "title", "body", "bgColor", "bgImage", "accent", "time",
                   "priority", "showTime").forEach { k ->
                if (o.has(k)) clean.put(k, o.get(k))
            }
            if (o.has("dismissible")) clean.put("dismissible", o.optBoolean("dismissible", true))
            if (o.has("until")) clean.put("until", o.optLong("until", 0L))
            val buttons = o.optJSONArray("buttons")
            if (buttons != null) {
                val out = org.json.JSONArray()
                for (b in 0 until buttons.length()) {
                    val btn = buttons.optJSONObject(b) ?: continue
                    val name = btn.optString("name", "").ifEmpty { btn.optString("text", "") }
                    val url = btn.optString("url", "")
                    // 按钮链接必须是 http(s)，其它 scheme 一律丢
                    if (name.isEmpty() || !(url.startsWith("https://") || url.startsWith("http://"))) continue
                    // ★ 落盘时同时写 name + text：
                    //   侧栏 parseOne 读 text（历史实现），新版兼容 name
                    //   ⇒ 两个都存一份，任何版本都能取到按钮文字 ✓
                    out.put(JSONObject().put("name", name).put("text", name).put("url", url))
                }
                if (out.length() > 0) clean.put("buttons", out)
            }
            if (clean.optString("title", "").isEmpty() && clean.optString("body", "").isEmpty()) continue
            val ok = runCatching { NoticeRepo.pushCard(clean) }.getOrDefault(false)
            AppLog.i(LogModule.HB, "StatsBeacon") {
                "HB_NOTICE push id=" + clean.optString("id") + " ok=" + ok +
                        " buttons=" + (clean.optJSONArray("buttons")?.length() ?: 0)
            }
        }
    }

    private fun buildRegistrationRequest(): Request {
        val pm = ctx.packageManager
        val pkg = ctx.packageName
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(pkg, 0)
        val (installer, initiator) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val src = pm.getInstallSourceInfo(pkg)
            src.installingPackageName.orEmpty() to src.initiatingPackageName.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            val legacy = pm.getInstallerPackageName(pkg).orEmpty()
            legacy to ""
        }

        val b = Request.Builder()
            .url(HeartbeatProtocol.REGISTER_URL)
            .header("X-App-userrandomid", PrefManager.userRandomId)
            .header("X-Client-SSaid", PrefManager.ssaid)
            .header("User-Agent", userAgent())
            .header("X-Client-Version", BuildConfig.VERSION_NAME)
                .header(ServerIdentity.HEADER_API, ServerIdentity.API_VERSION.toString())
            .header("X-Client-Code", BuildConfig.VERSION_CODE.toString())
            .header("X-Client-Network", networkKind())
            .header("X-Heartbeat-Capabilities", "set_szlmid")
            .header("X-Install-Time", info.firstInstallTime.toString())
            .header("X-Update-Time", info.lastUpdateTime.toString())

        if (installer.isNotEmpty()) b.header("X-Install-Source", installer)
        if (initiator.isNotEmpty()) b.header("X-Install-Origin", initiator)
        packageSignature(pkg)?.let { b.header("X-App-Signature", it) }

        return b.build()
    }

    /**
     * 和 `UpdateChecker.userAgent` **完全一致** ✓
     *
     * 服务端 `validate_request` 会按 UA 模板识别「是不是本应用」
     * （`Dalvik/` 开头 + 含 `(#Build; ` + 含 `okhttp/`）
     * ⇒ 这里必须算出同样的形状 ✓ 但**代码上不引用 UpdateChecker** ✓
     *   （各自调 `TokenDeviceUtils` ✓ 互不依赖 ✓）
     */
    private fun userAgent(): String = runCatching {
        val d = com.example.c001apk.util.TokenDeviceUtils.detectRealDevice()
        "Dalvik/2.1.0 (Linux; U; Android ${d.androidVersion}; ${d.model} ${d.buildNumber}) " +
            "(#Build; ${d.brand}; ${d.model}; ${d.buildNumber}; ${d.androidVersion}) okhttp/4.12.0"
    }.getOrDefault(
        "Dalvik/2.1.0 (Linux; U; Android ${Build.VERSION.RELEASE}; unknown) " +
            "(#Build; unknown; unknown; unknown; ${Build.VERSION.RELEASE}) okhttp/4.12.0"
    )

    /**
     * 本包签名证书 SHA-256（小写 hex）
     *
     * ⚠️ 第三次实现这份逻辑（[SignatureGuard] / [UpdateChecker] 各有一份 ✓）
     *   这不是偷懒 ✗ 是**故意的** ✓
     *   用户的要求就是「哪怕别人把升级那边换成自己的实现，统计也不能丢」✓
     *   ⇒ 三份互不引用 ✓ 删掉任何一份其它两份照常工作 ✓
     */
    private fun packageSignature(pkg: String): String? = runCatching {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val sigs = pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_SIGNATURES)
            .signatures ?: return null
        val first = sigs.firstOrNull() ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        md.update(first.toByteArray())
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
