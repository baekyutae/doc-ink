package kr.docink.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kr.docink.app.hwp.HwpNative
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * 문서 페이지를 비트맵으로 그리는 공통 인터페이스.
 * 페이지 크기 단위는 문서 단위(한글: 96dpi 픽셀, PDF: 포인트)이고, 필기 좌표도 같은 단위다.
 * 모든 메서드는 같은 스레드(문서 전용 렌더 스레드)에서만 부른다.
 */
interface DocRenderer {
    val pageCount: Int
    fun pageWidth(i: Int): Float
    fun pageHeight(i: Int): Float
    /** 폭 widthPx 로 그린 불투명(흰 바탕) 비트맵 */
    fun render(i: Int, widthPx: Int): Bitmap
    /** 페이지 i 의 영역 r(문서 단위)만 폭 widthPx 로 선명하게 그린 비트맵 */
    fun renderRegion(i: Int, r: android.graphics.RectF, widthPx: Int): Bitmap
    /** 글자 찾기용: 쪽의 글자 위치. 지원하지 않으면 null */
    fun pageText(i: Int): String? = null
    /** 문서 단위 1 이 PDF 포인트(1/72인치)로 얼마인지. 한글 = 96dpi 화소, PDF = 포인트 */
    val pointsPerUnit: Float
    fun close()
}

object Renderers {
    private var fontsReady = false

    /** 앱에 넣은 글꼴을 파일로 꺼내 한글 해석기에 알려 준다(처음 한 번) */
    @Synchronized
    fun prepareFonts(ctx: Context) {
        if (fontsReady) return
        val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
        val names = ctx.assets.list("fonts")?.filter { it.endsWith(".ttf") } ?: emptyList()
        val paths = names.map { n ->
            val f = File(dir, n)
            if (!f.exists() || f.length() == 0L) {
                ctx.assets.open("fonts/$n").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            }
            f.absolutePath
        }
        HwpNative.setFonts(paths.toTypedArray())
        fontsReady = true
    }

    fun open(ctx: Context, type: String, file: File, password: String?): DocRenderer =
        if (type == "pdf") PdfDocRenderer(file) else {
            prepareFonts(ctx)
            HwpDocRenderer(file.readBytes(), password)
        }
}

class HwpDocRenderer(bytes: ByteArray, password: String?) : DocRenderer {
    override val pointsPerUnit = 0.75f
    private var handle: Long = HwpNative.open(bytes, password)
    override val pageCount: Int = HwpNative.pageCount(handle)
    private val sizes: List<FloatArray> = (0 until pageCount).map {
        HwpNative.pageSize(handle, it) ?: floatArrayOf(793.7f, 1122.5f)
    }

    override fun pageWidth(i: Int) = sizes[i][0]
    override fun pageHeight(i: Int) = sizes[i][1]

    override fun render(i: Int, widthPx: Int): Bitmap {
        check(handle != 0L) { "문서가 닫혔습니다" }
        val dims = IntArray(2)
        val px = HwpNative.render(handle, i, widthPx, dims) ?: throw IOException("페이지를 그리지 못했습니다")
        // 브리지가 이미 흰 바탕에 합성한 불투명 RGBA 를 그대로 복사
        val bmp = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        bmp.setHasAlpha(false)
        return bmp
    }

    override fun pageText(i: Int): String? {
        check(handle != 0L) { "문서가 닫혔습니다" }
        return HwpNative.pageText(handle, i)
    }

    override fun renderRegion(i: Int, r: android.graphics.RectF, widthPx: Int): Bitmap {
        check(handle != 0L) { "문서가 닫혔습니다" }
        val dims = IntArray(2)
        val px = HwpNative.renderRegion(handle, i, floatArrayOf(r.left, r.top, r.width(), r.height()), widthPx, dims)
            ?: throw IOException("영역을 그리지 못했습니다")
        val bmp = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(px))
        bmp.setHasAlpha(false)
        return bmp
    }

    override fun close() {
        if (handle != 0L) HwpNative.close(handle)
        handle = 0
    }
}

class PdfDocRenderer(file: File) : DocRenderer {
    override val pointsPerUnit = 1f
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val pdf = PdfRenderer(fd)
    override val pageCount: Int = pdf.pageCount
    private val sizes: List<FloatArray> = (0 until pageCount).map { i ->
        pdf.openPage(i).use { p -> floatArrayOf(p.width.toFloat(), p.height.toFloat()) }
    }

    override fun pageWidth(i: Int) = sizes[i][0]
    override fun pageHeight(i: Int) = sizes[i][1]

    override fun render(i: Int, widthPx: Int): Bitmap {
        val h = (widthPx * sizes[i][1] / sizes[i][0]).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        pdf.openPage(i).use { p -> p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        return bmp
    }

    override fun renderRegion(i: Int, r: android.graphics.RectF, widthPx: Int): Bitmap {
        val s = widthPx / r.width()
        val h = (r.height() * s).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val m = android.graphics.Matrix().apply { setScale(s, s); postTranslate(-r.left * s, -r.top * s) }
        pdf.openPage(i).use { p -> p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        return bmp
    }

    override fun close() {
        runCatching { pdf.close() }
        runCatching { fd.close() }
    }
}
