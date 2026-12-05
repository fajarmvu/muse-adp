package com.adpai.museadp

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cek update ke GitHub Releases repo Muse ADP.
 * Tanpa dependency baru; gagal jaringan / belum ada release = diam saja.
 */
object UpdateChecker {

    private const val REPO = "fajarmvu/muse-adp"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_URL = "https://github.com/$REPO/releases/latest"
    private const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    data class UpdateInfo(val tag: String, val apkUrl: String?, val htmlUrl: String?)

    sealed class CheckResult {
        object NotDue : CheckResult()
        object UpToDate : CheckResult()
        data class UpdateAvailable(val info: UpdateInfo) : CheckResult()
        data class Failed(val reason: String) : CheckResult()
    }

    fun currentVersionName(context: Context): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName ?: ""
        }.getOrDefault("")
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences("muse_adp_update_check", Context.MODE_PRIVATE)

    suspend fun check(context: Context, force: Boolean = false): CheckResult {
        val last = prefs(context).getLong("last_check_ms", 0L)
        if (!force && System.currentTimeMillis() - last < CHECK_INTERVAL_MS) {
            return CheckResult.NotDue
        }
        return try {
            val info = withContext(Dispatchers.IO) { fetchLatest() }
            prefs(context).edit().putLong("last_check_ms", System.currentTimeMillis()).apply()
            val current = currentVersionName(context).trim().removePrefix("v")
            val latest = info.tag.trim().removePrefix("v")
            if (latest.isNotBlank() && latest != current) {
                CheckResult.UpdateAvailable(info)
            } else {
                CheckResult.UpToDate
            }
        } catch (e: Exception) {
            CheckResult.Failed(e.message ?: "gagal memeriksa update")
        }
    }

    private fun fetchLatest(): UpdateInfo {
        val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("GitHub: HTTP ${conn.responseCode}")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name").endsWith(".apk")) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }
            return UpdateInfo(
                tag = json.optString("tag_name"),
                apkUrl = apkUrl,
                htmlUrl = json.optString("html_url").takeIf { it.isNotBlank() },
            )
        } finally {
            conn.disconnect()
        }
    }
}
