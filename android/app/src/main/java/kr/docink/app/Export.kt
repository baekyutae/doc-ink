package kr.docink.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.min
import kotlin.math.roundToInt

/** 문서 위에 필기를 합친 PDF 만들기 */
object PdfExport {
    /** 쪽 그림의 해상도: 포인트당 2.5화소(약 180dpi), 긴 변 최대 2000화소 */
    private const val PX_PER_PT = 2.5f
    private const val MAX_PX = 2000

    fun dir(ctx: Context) = File(ctx.cacheDir, "export").apply { mkdirs() }

    /**
     * pages 의 쪽들을 out 파일로 내보낸다. 작업 스레드에서 부른다.
     * 필기는 선(벡터)으로 넣어 확대해도 깨지지 않는다.
     */
    fun write(r: DocRenderer, ink: InkBook, extras: Extras, pages: List<Int>, out: File, progress: (Int, Int) -> Unit) {
        val painter = ExtrasPainter()
        val pdf = PdfDocument()
        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        try {
            pages.forEachIndexed { n, i ->
                progress(n + 1, pages.size)
                val k = r.pointsPerUnit
                val wPt = r.pageWidth(i) * k
                val hPt = r.pageHeight(i) * k
                val info = PdfDocument.PageInfo.Builder(wPt.roundToInt().coerceAtLeast(1), hPt.roundToInt().coerceAtLeast(1), n + 1).create()
                val page = pdf.startPage(info)
                val c = page.canvas
                val longPt = maxOf(wPt, hPt)
                val px = min(MAX_PX.toFloat(), longPt * PX_PER_PT) * (wPt / longPt)
                val bmp = r.render(i, px.roundToInt().coerceAtLeast(64))
                c.drawBitmap(bmp, null, Rect(0, 0, info.pageWidth, info.pageHeight), bmpPaint)
                bmp.recycle()
                c.save()
                c.scale(info.pageWidth / r.pageWidth(i), info.pageHeight / r.pageHeight(i))
                ink.pages[i]?.forEach { it.draw(c, inkPaint) }
                painter.drawPage(c, extras, i, r.pageWidth(i), r.pageHeight(i))
                c.restore()
                pdf.finishPage(page)
            }
            val tmp = File(out.parentFile, out.name + ".tmp")
            tmp.outputStream().use { pdf.writeTo(it) }
            if (!tmp.renameTo(out)) throw java.io.IOException("파일을 저장하지 못했습니다")
        } finally {
            pdf.close()
        }
    }

    /** 파일 이름에 쓸 수 없는 글자를 바꾼다 */
    fun fileName(docName: String, inkOnly: Boolean): String {
        val base = docName.substringBeforeLast('.').ifBlank { "문서" }.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").take(80)
        return base + (if (inkOnly) " (필기한 쪽)" else " (필기)") + ".pdf"
    }
}

/**
 * 내보낸 PDF 를 카카오톡 등 다른 앱에 넘겨 주는 최소 제공자.
 * cache/export 안의 파일만, 읽기 권한을 받은 앱에만 열어 준다.
 */
class ShareProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "kr.docink.app.share"
        fun uriFor(f: File): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(f.name).build()
    }

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException()
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        val dir = PdfExport.dir(ctx)
        val f = File(dir, name)
        if (f.parentFile?.canonicalPath != dir.canonicalPath || !f.exists()) throw FileNotFoundException(name)
        return f
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) =
        if (uri.lastPathSegment?.endsWith(".apk") == true) "application/vnd.android.package-archive" else "application/pdf"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("읽기 전용")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = fileFor(uri)
        val cols = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else f.name })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, sel: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<out String>?) = 0
}
