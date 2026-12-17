package com.example.c001apk.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.example.c001apk.BuildConfig
import com.example.c001apk.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * Release 构建校验 APK 签名证书。自签构建通过 SIGNING_CERT_SHA256 指定指纹，
 * 默认使用官方证书。证书不匹配时显示提示并退出。
 *
 * Debug 构建跳过校验。CI 的 debug 渠道使用 Release 构建，仍会校验证书。
 * 云端升级接口独立校验 UpdateChecker.packageSignature 上报的实际签名。
 */
object SignatureGuard {

    /** 官方包的签名证书 SHA-256（小写 hex，来自 CI 的 apksigner --print-certs 输出） */
    private const val OFFICIAL_SIGNATURE =
        "9e7692d0d3f996476c81be80841fc638530eeb1285c8ba325b65ca47af190ec8"

    /** 进程内只校验一次。 */
    private var trustedSignature: Boolean? = null

    /** 弹窗是不是已经挂出来了（每个页面都建一次的话别弹一堆） */
    private var showing = false

    /** 在 Application.onCreate 里注册 */
    fun install(app: Application) {
        if (!isMainProcess(app)) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (showing || hasTrustedSignature(activity)) return
                showing = true
                // 等这份 decorView 真正挂到窗口上再弹，onCreate 里直接 show 会 BadTokenException
                activity.window.decorView.post { showDialog(activity) }
            }

            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun hasTrustedSignature(context: Context): Boolean {
        trustedSignature?.let { return it }
        val expected = BuildConfig.SIGNING_CERT_SHA256.ifEmpty { OFFICIAL_SIGNATURE }
        val result = BuildConfig.DEBUG ||
            readSignatures(context).any { it == expected }
        trustedSignature = result
        return result
    }

    /** 本包所有签名者的证书 SHA-256（多签名时命中任一即可） */
    private fun readSignatures(context: Context): List<String> = runCatching {
        val pm = context.packageManager
        val pkg = context.packageName
        @Suppress("DEPRECATION")
        val certs = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.toList()
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.toList()
        }).orEmpty()
        certs.mapNotNull { cert ->
            runCatching {
                MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
                    .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun showDialog(activity: Activity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.signature_error_title)
            .setMessage(R.string.signature_error_message)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                activity.finishAffinity()
                exitProcess(0)
            }
            .create()
            .apply {
                setCanceledOnTouchOutside(false)
                setOnDismissListener { showing = false }
                show()
            }
    }

    /** :webview 是独立进程，那边也会重建一份 Application；只在主进程拦一次就够 */
    private fun isMainProcess(app: Application): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            // API 28 以下没有 Application.getProcessName()，从 /proc 里读
            runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000') }.getOrNull()
        }
        return name.isNullOrEmpty() || name == app.packageName
    }
}
