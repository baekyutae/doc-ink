package kr.docink.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 앱 안에서 새 버전을 받아 설치한다.
 * GitHub 의 ‘최신 릴리스’(태그 v0.3.N, N = 빌드 번호 = versionCode)를 보고, 더 새것이면
 * doc-ink.apk 를 앱 캐시에 받아 안드로이드 설치 화면을 띄운다.
 * 인터넷은 이 확인·다운로드에만 쓴다(문서·필기는 밖으로 보내지 않는다).
 */
object Updater {
    private const val API = "https://api.github.com/repos/baekyutae/doc-ink/releases/latest"
    const val PAGE = "https://github.com/baekyutae/doc-ink/releases/latest"
    private val main = Handler(Looper.getMainLooper())

    class Release(val code: Int, val name: String, val url: String, val size: Long)

    fun currentCode(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 20_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "doc-ink-updater")
        setRequestProperty("Accept", "application/vnd.github+json")
    }

    /** 최신 릴리스를 확인한다. 결과는 화면 스레드에서: 실패하면 (null, 오류) */
    fun check(cb: (Release?, String?) -> Unit) {
        Thread {
            val r = runCatching {
                val c = open(API)
                try {
                    if (c.responseCode != 200) error("서버 응답 ${c.responseCode}")
                    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    val tag = o.optString("tag_name")
                    val code = tag.substringAfterLast('.').toIntOrNull() ?: error("버전 표기를 읽지 못했습니다")
                    val assets = o.optJSONArray("assets") ?: error("받을 파일이 없습니다")
                    var url = ""; var size = 0L
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name") == "doc-ink.apk") { url = a.optString("browser_download_url"); size = a.optLong("size") }
                    }
                    if (url.isEmpty()) error("받을 파일이 없습니다")
                    Release(code, tag.removePrefix("v"), url, size)
                } finally { c.disconnect() }
            }
            main.post { cb(r.getOrNull(), r.exceptionOrNull()?.message) }
        }.start()
    }

    /** 새 버전 파일을 받는다. progress(0~100) 와 done 은 화면 스레드에서 */
    fun download(ctx: Context, rel: Release, progress: (Int) -> Unit, done: (File?, String?) -> Unit) {
        val out = File(PdfExport.dir(ctx), "doc-ink-update.apk")
        Thread {
            val r = runCatching {
                val c = open(rel.url)
                try {
                    if (c.responseCode != 200) error("서버 응답 ${c.responseCode}")
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: rel.size
                    val tmp = File(out.path + ".part")
                    c.inputStream.use { i ->
                        tmp.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            var got = 0L; var last = -1
                            while (true) {
                                val n = i.read(buf); if (n < 0) break
                                o.write(buf, 0, n); got += n
                                val p = if (total > 0) (got * 100 / total).toInt() else 0
                                if (p != last) { last = p; main.post { progress(p) } }
                            }
                        }
                    }
                    if (rel.size > 0 && tmp.length() != rel.size) { tmp.delete(); error("파일을 끝까지 받지 못했습니다") }
                    if (!tmp.renameTo(out)) error("파일을 저장하지 못했습니다")
                    out
                } finally { c.disconnect() }
            }
            main.post { done(r.getOrNull(), r.exceptionOrNull()?.message) }
        }.start()
    }

    /** 이 앱이 설치 화면을 띄워도 되는지. 안 되면 설정 화면으로 보낸다(false 반환) */
    fun ensureInstallAllowed(a: Activity): Boolean {
        if (Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()) return true
        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
        return false
    }

    fun ensureInstallAllowedQuiet(a: Activity): Boolean =
        Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()

    /** 받은 파일로 안드로이드 설치 화면을 띄운다(덮어 설치, 문서·필기는 그대로) */
    fun install(a: Activity, f: File) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(ShareProvider.uriFor(f), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        a.startActivity(i)
    }
}
