package com.catatan.sekolah

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Update dari dalam aplikasi: cek rilis terbaru di GitHub, unduh APK, lalu buka installer Android.
 * Cek lewat api.github.com; bila diblokir (mis. DNS), cadangannya membaca version.properties dari raw.githubusercontent.com.
 */
object Updater {
    private const val REPO = "BaksoTumpah/TaskReminder"
    private val main = Handler(Looper.getMainLooper())

    data class Info(val version: String, val url: String)

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** True bila versi a lebih baru dari b (bandingkan angka per ruas, mis. 1.3.0 > 1.2.1). */
    fun newer(a: String, b: String): Boolean {
        val x = a.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val y = b.trim().removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    private fun get(url: String, accept: String? = null): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", "TugasApp")
            if (accept != null) conn.setRequestProperty("Accept", accept)
            if (conn.responseCode !in 200..299) throw RuntimeException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadUrl(ver: String) = "https://github.com/$REPO/releases/download/v$ver/release.apk"

    private fun fetchLatest(): Info {
        try {
            val j = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest", "application/vnd.github+json"))
            val ver = j.getString("tag_name").removePrefix("v")
            var url = downloadUrl(ver)
            val assets = j.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) { url = a.getString("browser_download_url"); break }
                }
            }
            return Info(ver, url)
        } catch (_: Exception) {
            // cadangan: version.properties di cabang utama
            val txt = get("https://raw.githubusercontent.com/$REPO/main/version.properties")
            val ver = Regex("VERSION_NAME=([0-9.]+)").find(txt)?.groupValues?.get(1) ?: throw RuntimeException("versi tidak terbaca")
            return Info(ver, downloadUrl(ver))
        }
    }

    /** cb dipanggil di thread utama: (info bila ADA versi lebih baru, pesan error bila gagal cek). */
    fun check(c: Context, cb: (Info?, String) -> Unit) {
        val app = c.applicationContext
        Thread {
            var info: Info? = null
            var err = ""
            try {
                val latest = fetchLatest()
                prefs(app).edit().putLong("last", System.currentTimeMillis()).apply()
                if (newer(latest.version, BuildConfig.VERSION_NAME)) info = latest
            } catch (e: Exception) {
                err = "Tidak bisa memeriksa update. Periksa internet."
            }
            main.post { cb(info, err) }
        }.start()
    }

    /** Cek otomatis paling sering sekali per 12 jam. */
    fun dueForAuto(c: Context): Boolean =
        System.currentTimeMillis() - prefs(c).getLong("last", 0) > 12 * 3600_000L

    /** Unduh APK ke cache. onProgress(0..100) dan cb(file, error) dipanggil di thread utama. */
    fun download(c: Context, info: Info, onProgress: (Int) -> Unit, cb: (File?, String) -> Unit) {
        val app = c.applicationContext
        Thread {
            var file: File? = null
            var err = ""
            try {
                val dir = File(app.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val out = File(dir, "tugas-${info.version}.apk")
                val conn = URL(info.url).openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 20000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    conn.setRequestProperty("User-Agent", "TugasApp")
                    if (conn.responseCode !in 200..299) throw RuntimeException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    var done = 0L
                    var last = -1
                    conn.inputStream.use { ins ->
                        out.outputStream().use { os ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                os.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val p = (done * 100 / total).toInt()
                                    if (p != last) { last = p; main.post { onProgress(p) } }
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) throw RuntimeException("unduhan terpotong")
                } finally {
                    conn.disconnect()
                }
                file = out
            } catch (e: Exception) {
                err = "Unduhan gagal: ${e.message ?: "periksa internet"}"
            }
            main.post { cb(file, err) }
        }.start()
    }

    /** Buka installer. Mengembalikan false bila izin "pasang aplikasi dari sumber ini" belum diberikan (pengaturannya dibuka). */
    fun install(c: Context, file: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(c, c.packageName + ".fileprovider", file)
        c.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
