package kr.docink.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 문서 페이지를 세로로 늘어놓고 그 위에 필기하는 뷰.
 *
 * - 페이지는 렌더 스레드에서 비트맵으로 한 번 그려 두고, 스크롤·확대 때는 그 비트맵만 옮긴다(가볍다).
 * - 손가락만 되는 기기: 한 손가락 = 필기, 두 손가락 = 이동·확대. 손바닥(넓은 접촉)은 무시.
 * - 펜(S펜 등)이 감지되면 손가락은 이동 전용이 된다.
 */
class DocView(context: Context) : View(context) {

    interface Listener {
        fun onPageChanged(page: Int, count: Int)
        fun onInkChanged()
        fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean)
        fun onViewChanged()
        fun onRenderError(msg: String)
        /** 메모·큐 도구로 문서를 눌렀을 때 (문서 단위) */
        fun onPlace(tool: String, page: Int, x: Float, y: Float) {}
        /** 메모를 눌렀을 때. fold = 접기 영역을 눌렀는지 */
        fun onMemoTap(m: Memo, fold: Boolean) {}
        fun onCueTap(c: Cue) {}
        /** 큐 도구로 네모를 다 그렸을 때 (문서 단위) */
        fun onBoxDrawn(page: Int, r: RectF) {}
        /** 오류가 아닌 안내 문구 */
        fun onHint(msg: String) {}
        /** 메모를 옮기는 등 메모·큐가 바뀌었을 때 */
        fun onExtrasChanged() {}
    }

    var listener: Listener? = null

    // ---------- 도구 ----------
    var tool = "pen" // hand | pen | hl | eraser(획 지우개) | cut(부분 지우개)
    var toolColor = Color.parseColor("#1b1b1b")
    var toolWidth = 2.2f // 문서 단위(펜·형광펜), 지우개는 dp
    var penSeen = false

    private val dp = resources.displayMetrics.density
    private val palmPx = 16f / 25.4f * resources.displayMetrics.xdpi // 16mm 이상 접촉은 손바닥

    // ---------- 문서 ----------
    private var renderer: DocRenderer? = null
    private var pw = FloatArray(0) // 페이지 폭(문서 단위)
    private var ph = FloatArray(0)
    private var maxPw = 1f
    var ink = InkBook(); private set
    var extras = Extras(); private set
    /** 불러올 때 옛 큐를 영역으로 바꿨는지(저장 필요) */
    var cuesMigrated = false; private set
    private val painter = ExtrasPainter()
    private var generation = 0

    // ---------- 배치 (확대 1배 기준 px, 실제 = × zoom) ----------
    private val gapBase get() = 12 * dp
    private val marginBase get() = 12 * dp
    private var fitW = 1f // 가장 넓은 페이지의 확대 1배 폭
    private var tops = FloatArray(0) // 확대 1배 기준 페이지 위쪽
    private var contentH = 0f
    var zoom = 1f; private set
    private var sx = 0f
    private var sy = 0f
    private val minZoom = 0.5f
    private val maxZoom get() = if (slideCue != null) 8f else 5f

    private fun pageW(i: Int) = fitW * pw[i] / maxPw
    private fun pageH(i: Int) = pageW(i) * ph[i] / pw[i]
    private fun contentW() = (fitW + 2 * marginBase) * zoom
    private fun offsetX() = max(0f, (width - contentW()) / 2)

    /** 화면 좌표의 페이지 사각형 */
    private fun pageRect(i: Int, out: RectF): RectF {
        val l = offsetX() + (marginBase + (fitW - pageW(i)) / 2) * zoom - sx
        val t = tops[i] * zoom - sy
        out.set(l, t, l + pageW(i) * zoom, t + pageH(i) * zoom)
        return out
    }

    private fun relayout() {
        if (pw.isEmpty() || width == 0) return
        fitW = max(200 * dp, width - 2 * marginBase)
        tops = FloatArray(pw.size)
        var y = gapBase
        for (i in pw.indices) { tops[i] = y; y += pageH(i) + gapBase }
        contentH = y + height * 0.4f / max(zoom, 0.01f)
        clampScroll()
    }

    private fun clampScroll() {
        // 진행 모드에서는 가장자리 영역도 가운데에 올 수 있게 여유를 둔다
        val slackX = if (slideCue != null) width / 2f else 0f
        val slackY = if (slideCue != null) height / 2f else 0f
        sx = sx.coerceIn(-slackX, max(0f, contentW() - width) + slackX)
        sy = sy.coerceIn(-slackY, max(0f, contentH * zoom - height) + slackY)
    }

    // ---------- 렌더 스레드와 비트맵 캐시 ----------
    private val renderThread = HandlerThread("doc-render").apply { start() }
    private val renderHandler = Handler(renderThread.looper)
    private val main = Handler(Looper.getMainLooper())
    private class PageBmp(val bmp: Bitmap, val width: Int)
    private val cache = HashMap<Int, PageBmp>()
    private val pending = HashSet<Int>()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val budget = 96L * 1024 * 1024

    fun load(r: DocRenderer, book: InkBook, ex: Extras, startPage: Int, startZoom: Float) {
        unload()
        renderer = r
        ink = book
        extras = ex
        pw = FloatArray(r.pageCount) { r.pageWidth(it) }
        ph = FloatArray(r.pageCount) { r.pageHeight(it) }
        cuesMigrated = ex.migrateCues({ pw[it] }, { ph[it] }, r.pageCount)
        maxPw = pw.maxOrNull() ?: 1f
        zoom = startZoom.coerceIn(minZoom, maxZoom)
        sx = 0f; sy = 0f
        undo.clear(); redo.clear()
        pendingStart = startPage
        if (width > 0) applyStart()
        listener?.onHistoryChanged(false, false)
        invalidate()
    }

    private var pendingStart = -1
    private fun applyStart() {
        relayout()
        if (pendingStart in tops.indices) { sy = tops[pendingStart] * zoom - 8 * dp; clampScroll() }
        pendingStart = -1
        reportPage(force = true)
    }

    /** 렌더 스레드에서 문서를 닫는다 */
    fun unload() {
        generation++
        val r = renderer
        renderer = null
        cache.values.forEach { it.bmp.recycle() }
        cache.clear(); pending.clear()
        slideBmp?.recycle(); slideBmp = null; slideKey = ""
        textIndex = null; indexing = false; indexWaiters.clear(); searchHits = emptyList(); searchCur = -1
        if (r != null) renderHandler.post { r.close() }
        pw = FloatArray(0); ph = FloatArray(0); tops = FloatArray(0)
        active = null
        invalidate()
    }

    fun release() {
        unload()
        renderThread.quitSafely()
    }

    private fun neededWidth(i: Int): Int {
        val w = pageW(i) * zoom
        // 256px 단위로 올려 작은 확대 변화마다 다시 그리지 않게 한다. 최대 2560px
        return min(2560, (ceil(w / 256f) * 256).toInt()).coerceAtLeast(256)
    }

    private fun requestRender(i: Int) {
        val r = renderer ?: return
        if (i in pending) return
        val need = neededWidth(i)
        val have = cache[i]?.width ?: 0
        if (have >= need * 0.85f && have <= need * 2.2f) return
        pending += i
        val gen = generation
        renderHandler.post {
            if (gen != generation) return@post
            val res = runCatching { r.render(i, need) }
            main.post {
                pending -= i
                if (gen != generation) { res.getOrNull()?.recycle(); return@post }
                res.onSuccess { bmp ->
                    cache.put(i, PageBmp(bmp, need))?.bmp?.recycle()
                    trimCache()
                    invalidate()
                }.onFailure { listener?.onRenderError(it.message ?: "페이지를 그리지 못했습니다") }
            }
        }
    }

    private fun trimCache() {
        var total = cache.values.sumOf { it.bmp.allocationByteCount.toLong() }
        if (total <= budget) return
        val (a, b) = visibleRange()
        val mid = (a + b) / 2
        for (i in cache.keys.sortedByDescending { abs(it - mid) }) {
            if (total <= budget || i in a..b) break
            cache.remove(i)?.let { total -= it.bmp.allocationByteCount; it.bmp.recycle() }
        }
    }

    private fun visibleRange(): Pair<Int, Int> {
        if (tops.isEmpty()) return 0 to -1
        val top = sy / zoom; val bottom = (sy + height) / zoom
        var a = tops.size - 1
        for (i in tops.indices) if (tops[i] + pageH(i) >= top) { a = i; break }
        var b = a
        for (i in a until tops.size) { if (tops[i] > bottom) break; b = i }
        return a to b
    }

    // ---------- 그리기 ----------
    private val tmp = RectF()
    private val paperPaint = Paint().apply { color = Color.WHITE }
    private val shadowPaint = Paint().apply { color = 0x22000000 }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private var settling = false

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (pw.isEmpty()) return
        val ratio = if (contentH > 0) sy / (contentH * zoom) else 0f
        relayout()
        if (pendingStart >= 0) applyStart() else { sy = ratio * contentH * zoom; clampScroll() }
        // 진행 모드: 화면 크기(회전·패널)가 바뀌면 큐 영역을 다시 꽉 채운다
        slideCue?.let { q -> post { if (slideCue === q) showRegion(q) } }
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFFD9E1EA.toInt())
        if (pw.isEmpty()) return
        val (a, b) = visibleRange()
        for (i in a..b) {
            val r = pageRect(i, tmp)
            c.drawRect(r.left + 1 * dp, r.top + 2 * dp, r.right + 1 * dp, r.bottom + 2 * dp, shadowPaint)
            val pb = cache[i]
            if (pb != null) c.drawBitmap(pb.bmp, null, r, bmpPaint) else c.drawRect(r, paperPaint)
            val sb = slideBmp
            val sc = slideCue
            if (sb != null && sc != null && sc.page == i && slideKey.startsWith(slidePrefix(sc))) {
                c.drawBitmap(sb, null, docToScreen(i, sc.region(RectF()), ovr), bmpPaint)
            }
            drawInk(c, i, r)
        }
        drawOverlay(c)
        // 화면에 보이는 쪽과 바로 앞뒤 쪽을 그려 둔다(제스처 중에는 확대 화질 갱신을 미룬다)
        if (!gesturing && !settling) {
            for (i in max(0, a - 1)..min(pw.size - 1, b + 1)) requestRender(i)
            requestSlide()
        } else {
            for (i in a..b) if (cache[i] == null) requestRender(i)
        }
    }

    // ---------- 큐 만들기·슬라이드 표시 ----------
    /** 문서 위에 큐 테두리를 보일지 */
    var showCues = true
    /** 진행 모드에서 지금 보여 주는 큐. 그 영역 밖을 어둡게 한다 */
    var slideCue: Cue? = null
        set(v) { field = v; if (v == null) clampScroll(); invalidate() }

    // 진행 모드에서 지금 큐 영역만 화면 해상도로 따로 그린 그림(쪽 그림 2560px 한계를 넘는 선명함)
    private var slideBmp: Bitmap? = null
    private var slideKey = ""
    private var slidePending = ""

    private fun slidePrefix(q: Cue) = "${q.id}|${q.x},${q.y},${q.w},${q.h}|"

    /** 쪽 목록용 작은 그림. 그리기 줄에 하나씩 얹어 큰 화면 그리기를 오래 막지 않는다. */
    fun thumb(i: Int, widthPx: Int, cb: (Bitmap?) -> Unit) {
        val r = renderer ?: return cb(null)
        if (i !in pw.indices) return cb(null)
        val gen = generation
        renderHandler.post {
            if (gen != generation) { main.post { cb(null) }; return@post }
            val res = runCatching { r.render(i, widthPx) }
            main.post {
                val b = res.getOrNull()
                if (gen != generation) { b?.recycle(); cb(null) } else cb(b)
            }
        }
    }

    private fun requestSlide() {
        val q = slideCue ?: return
        val r = renderer ?: return
        if (q.page !in pw.indices || !q.hasRegion()) return
        val sw = docToScreen(q.page, q.region(RectF()), RectF()).width()
        // 너비·높이 모두 2400px 안쪽(메모리 상한)
        val cap = min(2400f, 2400f * q.w / q.h)
        val need = min(cap.toInt(), (ceil(sw / 128f) * 128).toInt()).coerceAtLeast(128)
        // 쪽 그림만으로 충분히 선명하면 따로 그리지 않는다
        val pb = cache[q.page]
        if (pb != null && pb.bmp.width / pw[q.page] * q.w >= sw * 0.95f) return
        val key = slidePrefix(q) + need
        if (key == slideKey || key == slidePending) return
        slidePending = key
        val gen = generation
        val rect = q.region(RectF())
        renderHandler.post {
            if (gen != generation) return@post
            val res = runCatching { r.renderRegion(q.page, rect, need) }
            main.post {
                if (slidePending == key) slidePending = ""
                val bmp = res.getOrNull() ?: return@post
                if (gen != generation || slideCue?.id != q.id) { bmp.recycle(); return@post }
                slideBmp?.recycle()
                slideBmp = bmp; slideKey = key
                invalidate()
            }
        }
    }
    private val dimPaint = Paint().apply { color = 0xB3000000.toInt() }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF2F6FDE.toInt() }
    private val boxFill = Paint().apply { color = 0x332F6FDE }
    private val ovr = RectF()

    private fun docToScreen(p: Int, d: RectF, out: RectF): RectF {
        val r = pageRect(p, RectF())
        val k = r.width() / pw[p]
        return out.apply { set(r.left + d.left * k, r.top + d.top * k, r.left + d.right * k, r.top + d.bottom * k) }
    }

    private fun dimOutside(c: Canvas, hole: RectF) {
        c.drawRect(0f, 0f, width.toFloat(), hole.top, dimPaint)
        c.drawRect(0f, hole.bottom, width.toFloat(), height.toFloat(), dimPaint)
        c.drawRect(0f, hole.top, hole.left, hole.bottom, dimPaint)
        c.drawRect(hole.right, hole.top, width.toFloat(), hole.bottom, dimPaint)
    }

    private fun drawOverlay(c: Canvas) {
        val sc = slideCue
        if (sc != null && sc.page in pw.indices) {
            docToScreen(sc.page, sc.region(RectF()), ovr)
            dimOutside(c, ovr)
        }
        if (tool == "cue") {
            // 큐 만들기 중: 화면을 살짝 어둡게 하고 그리는 네모를 또렷하게
            if (boxPage >= 0) {
                docToScreen(boxPage, box, ovr)
                dimPaint.alpha = 90; dimOutside(c, ovr); dimPaint.alpha = 0xB3
                c.drawRect(ovr, boxFill)
                boxPaint.strokeWidth = 3f * dp
                c.drawRect(ovr, boxPaint)
            } else {
                dimPaint.alpha = 50; c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint); dimPaint.alpha = 0xB3
            }
        }
    }

    /** 진행 모드: 그 큐 영역이 화면을 꽉 채우게 확대·이동 */
    fun showRegion(q: Cue, padPx: Float = 12 * dp) {
        if (q.page !in tops.indices || width == 0) return
        val k1 = pageW(q.page) / pw[q.page] // 확대 1배에서 문서 단위당 화면 화소
        slideCue = q
        val z = min((width - 2 * padPx) / (q.w * k1), (height - 2 * padPx) / (q.h * k1)).coerceIn(minZoom, 8f)
        zoom = z
        relayout()
        val left = offsetX() + (marginBase + (fitW - pageW(q.page)) / 2) * zoom
        sx = left + (q.x + q.w / 2) * k1 * zoom - width / 2f
        sy = (tops[q.page] + (q.y + q.h / 2) * k1) * zoom - height / 2f
        clampScroll()
        reportPage(); invalidate()
        listener?.onViewChanged()
    }

    /** 미리보기용: 캐시된 쪽 그림에서 그 영역을 잘라 온다 */
    fun cropRegion(p: Int, d: RectF): Bitmap? {
        val pb = cache[p] ?: return null
        val s = pb.bmp.width / pw[p]
        val l = (d.left * s).toInt().coerceIn(0, pb.bmp.width - 1)
        val t = (d.top * s).toInt().coerceIn(0, pb.bmp.height - 1)
        val w = (d.width() * s).toInt().coerceIn(1, pb.bmp.width - l)
        val h = (d.height() * s).toInt().coerceIn(1, pb.bmp.height - t)
        return runCatching { Bitmap.createBitmap(pb.bmp, l, t, w, h) }.getOrNull()
    }

    // ---------- 글자 찾기 ----------
    private var textIndex: List<List<TextRun>>? = null
    private var indexing = false
    private val indexWaiters = ArrayList<(List<List<TextRun>>?) -> Unit>()
    var searchHits: List<Hit> = emptyList(); private set
    var searchCur = -1; private set
    private val hitPaint = Paint().apply { color = 0x66FFD400 }
    private val hitCurPaint = Paint().apply { color = 0x88FF8A00.toInt() }
    private val hitCurLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE8590C.toInt() }

    /** 모든 쪽의 글자 위치를 (처음 한 번) 렌더 스레드에서 읽어 온다. 지원하지 않는 문서면 null */
    fun withTextIndex(cb: (List<List<TextRun>>?) -> Unit) {
        textIndex?.let { cb(it); return }
        val r = renderer ?: return cb(null)
        indexWaiters += cb
        if (indexing) return
        indexing = true
        val gen = generation
        val n = pw.size
        renderHandler.post {
            if (gen != generation) return@post
            val res = runCatching {
                val first = r.pageText(0)
                if (first == null) null
                else List(n) { i -> TextSearch.parse(if (i == 0) first else r.pageText(i)) }
            }
            main.post {
                indexing = false
                if (gen != generation) { indexWaiters.clear(); return@post }
                val idx = res.getOrNull()
                textIndex = idx
                val ws = ArrayList(indexWaiters); indexWaiters.clear()
                ws.forEach { it(idx) }
            }
        }
    }

    fun setSearch(hits: List<Hit>, cur: Int) {
        searchHits = hits; searchCur = cur
        invalidate()
    }

    /** 찾은 곳 k 가 화면 가운데(조금 위)에 오게 옮긴다. 너무 작게 보이면 읽을 만큼 확대 */
    fun showHit(k: Int) {
        val h = searchHits.getOrNull(k) ?: return
        searchCur = k
        val p = h.page
        if (p !in tops.indices || width == 0) return
        val k1 = pageW(p) / pw[p]
        // 글자 높이가 화면에서 14dp 보다 작으면 그만큼 키운다
        val textPx = h.bounds.height() * k1 * zoom
        if (textPx < 14 * dp) { zoom = (zoom * 14 * dp / textPx.coerceAtLeast(1f)).coerceAtMost(maxZoom); relayout() }
        val left = offsetX() + (marginBase + (fitW - pageW(p)) / 2) * zoom
        val cx = h.bounds.centerX(); val cy = h.bounds.centerY()
        val screenX = left + cx * k1 * zoom - sx
        // 가로는 화면 밖일 때만 옮긴다(세로 스크롤 위주로 읽으니까)
        if (screenX < width * 0.1f || screenX > width * 0.9f) sx = left + cx * k1 * zoom - width / 2f
        sy = (tops[p] + cy * k1) * zoom - height * 0.4f
        clampScroll(); reportPage(); invalidate()
        listener?.onViewChanged()
    }

    fun pageCount() = pw.size
    fun pageSizeOf(p: Int) = RectF(0f, 0f, pw[p], ph[p])

    private fun drawInk(c: Canvas, i: Int, r: RectF) {
        val list = ink.pages[i]
        val live = active?.takeIf { it.page == i }?.stroke
        val k = r.width() / pw[i]
        c.save()
        c.clipRect(r)
        c.translate(r.left, r.top)
        c.scale(k, k)
        list?.forEach { it.draw(c, inkPaint) }
        live?.draw(c, inkPaint)
        val a = active
        if (a != null && a.page == i && a.erased != null) {
            eraserPaint.strokeWidth = 1.5f * dp / k
            c.drawCircle(eraserX, eraserY, max(6f, toolWidth) * dp / k, eraserPaint)
        }
        if (searchHits.isNotEmpty()) {
            hitCurLine.strokeWidth = 2f * dp / k
            searchHits.forEachIndexed { n, h ->
                if (h.page != i) return@forEachIndexed
                for (rc in h.rects) {
                    c.drawRect(rc, if (n == searchCur) hitCurPaint else hitPaint)
                    if (n == searchCur) c.drawRect(rc, hitCurLine)
                }
            }
        }
        val u = ExtrasPainter.unit(pw[i], ph[i])
        if (extras.cues.isNotEmpty() && showCues) {
            val cur = slideCue ?: extras.currentCue()
            extras.cues.forEachIndexed { n, q -> if (q.page == i) painter.drawCue(c, q, n + 1, q === cur, u) }
        }
        for (m in extras.memos) if (m.page == i) painter.drawMemo(c, m, u)
        c.restore()
    }

    // ---------- 현재 쪽 ----------
    private var lastPage = -1
    val page get() = max(0, lastPage)

    private fun reportPage(force: Boolean = false) {
        if (tops.isEmpty()) return
        val mid = (sy + height / 3f) / zoom
        var cur = 0
        for (i in tops.indices) { if (tops[i] <= mid) cur = i else break }
        if (cur != lastPage || force) { lastPage = cur; listener?.onPageChanged(cur, tops.size) }
    }

    private fun scrollByPx(dx: Float, dy: Float) {
        sx += dx; sy += dy
        clampScroll()
        reportPage()
        invalidate()
    }

    fun goToPage(i: Int) {
        if (i !in tops.indices) return
        sy = tops[i] * zoom - 8 * dp
        clampScroll(); reportPage(); invalidate()
    }

    // ---------- 확대 ----------
    fun setZoom(z: Float, fx: Float = width / 2f, fy: Float = height / 2f) {
        val nz = z.coerceIn(minZoom, maxZoom)
        if (abs(nz - zoom) < 0.001f || tops.isEmpty()) return
        val oldOx = offsetX()
        val cx = (sx + fx - oldOx) / zoom
        val cy = (sy + fy) / zoom
        zoom = nz
        relayout()
        sx = cx * zoom - fx + offsetX()
        sy = cy * zoom - fy
        clampScroll()
        reportPage()
        invalidate()
        listener?.onViewChanged()
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (mode != Mode.MULTI) return true
            setZoom(zoom * d.scaleFactor, d.focusX, d.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    // ---------- 입력 ----------
    private class Active(val page: Int, val pointerId: Int, val stroke: Stroke?, val erased: MutableList<Stroke>?, val finger: Boolean, val t0: Long) {
        /** 부분 지우개가 이번 손놀림에서 새로 만든 조각 */
        val added = ArrayList<Stroke>()
    }
    private var active: Active? = null
    private enum class Mode { NONE, DRAW, PAN, MULTI, WAIT, EXTRA, PLACE, MEMO_SCALE, BOX }
    /** 큐 도구로 그리는 중인 네모(문서 단위) */
    private val box = RectF()
    private var boxPage = -1
    private var pinchDist0 = 1f
    private var memoScale0 = 1f
    private fun dist(e: MotionEvent): Float =
        if (e.pointerCount < 2) 1f else kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)).coerceAtLeast(1f)
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var tapPage = -1
    private var tapDoc = FloatArray(2)
    private var tapMemo: Memo? = null
    private var tapCue: Cue? = null
    private var memoStart = FloatArray(2)
    private var dragging = false
    private val hitRect = RectF()

    /** 화면 좌표에서 메모(위에 그려진 것부터)나 큐 깃발을 찾는다 */
    private fun hitExtra(p: Int, x: Float, y: Float): Boolean {
        val d = toDoc(p, x, y)
        val u = ExtrasPainter.unit(pw[p], ph[p])
        val grow = 6f * dp * pw[p] / pageRect(p, tmp).width() // 손가락이라 조금 넉넉하게
        tapMemo = null; tapCue = null
        for (k in extras.memos.indices.reversed()) {
            val m = extras.memos[k]
            if (m.page != p) continue
            painter.memoBounds(m, u, hitRect).inset(-grow, -grow)
            if (hitRect.contains(d[0], d[1])) { tapMemo = m; break }
        }
        if (tapMemo == null && showCues) extras.cues.forEachIndexed { n, q ->
            if (tapCue != null || q.page != p) return@forEachIndexed
            painter.cueBadge(q, n + 1, u, hitRect).inset(-grow, -grow)
            if (hitRect.contains(d[0], d[1])) tapCue = q
        }
        if (tapMemo == null && tapCue == null) return false
        tapPage = p; tapDoc = d; dragging = false
        tapMemo?.let { memoStart[0] = it.x; memoStart[1] = it.y }
        return true
    }

    fun extrasPageW(p: Int) = pw[p]
    fun extrasPageH(p: Int) = ph[p]

    /** 문서의 그 쪽·높이가 화면 위쪽 1/4 에 오도록 옮긴다 */
    fun scrollToDoc(p: Int, y: Float) {
        if (p !in tops.indices) return
        sy = (tops[p] + y * pageW(p) / pw[p]) * zoom - height / 4f
        clampScroll(); reportPage(); invalidate()
    }
    private var mode = Mode.NONE
    private var gesturing = false
    private var lastX = 0f
    private var lastY = 0f
    private var focusX = 0f
    private var focusY = 0f
    private var velocity: VelocityTracker? = null
    private val scroller = OverScroller(context)

    private fun isFinger(e: MotionEvent, idx: Int) = e.getToolType(idx) == MotionEvent.TOOL_TYPE_FINGER
    private fun isPen(e: MotionEvent, idx: Int) =
        e.getToolType(idx) == MotionEvent.TOOL_TYPE_STYLUS || e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER

    private fun canDraw(e: MotionEvent, idx: Int): Boolean {
        if (tool == "hand") return false
        if (isPen(e, idx)) return true
        if (e.getToolType(idx) == MotionEvent.TOOL_TYPE_MOUSE) return true
        return !penSeen
    }

    private fun pageAt(x: Float, y: Float): Int {
        val (a, b) = visibleRange()
        for (i in a..b) if (pageRect(i, tmp).contains(x, y)) return i
        return -1
    }

    private fun toDoc(i: Int, x: Float, y: Float): FloatArray {
        val r = pageRect(i, tmp)
        val s = pw[i] / r.width()
        return floatArrayOf((x - r.left) * s, (y - r.top) * s)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (pw.isEmpty()) return false
        scaleDetector.onTouchEvent(e)
        val idx = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                if (isPen(e, 0) && !penSeen) penSeen = true
                velocity?.recycle(); velocity = VelocityTracker.obtain()
                velocity?.addMovement(e)
                lastX = e.x; lastY = e.y
                if (isFinger(e, 0) && e.getTouchMajor(0) > palmPx) { mode = Mode.WAIT; return true }
                downX = e.x; downY = e.y
                val hp = pageAt(e.x, e.y)
                if (hp >= 0 && hitExtra(hp, e.x, e.y)) { mode = Mode.EXTRA; return true }
                if (hp >= 0 && tool == "memo") {
                    tapPage = hp; tapDoc = toDoc(hp, e.x, e.y); mode = Mode.PLACE; return true
                }
                if (hp >= 0 && tool == "cue") {
                    tapPage = hp; tapDoc = toDoc(hp, e.x, e.y)
                    box.set(tapDoc[0], tapDoc[1], tapDoc[0], tapDoc[1]); boxPage = hp
                    mode = Mode.BOX; invalidate(); return true
                }
                if (canDraw(e, 0)) {
                    val p = pageAt(e.x, e.y)
                    if (p >= 0) { startDraw(e, p); return true }
                }
                mode = Mode.PAN; gesturing = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == Mode.DRAW && active?.finger == false) return true // 펜으로 쓰는 중 손가락은 무시
                if (isFinger(e, idx) && e.getTouchMajor(idx) > palmPx && mode == Mode.DRAW) return true
                if (mode == Mode.DRAW) cancelDraw()
                if (mode == Mode.BOX) { boxPage = -1; invalidate() }
                // 메모 위에 손가락을 대고 두 번째 손가락을 놓으면 그 메모의 크기를 바꾼다
                val m = tapMemo
                if (mode == Mode.EXTRA && m != null && !m.collapsed) {
                    if (dragging) { m.x = memoStart[0]; m.y = memoStart[1] }
                    pinchDist0 = dist(e); memoScale0 = m.scale
                    mode = Mode.MEMO_SCALE
                    return true
                }
                if (mode == Mode.EXTRA && dragging) listener?.onExtrasChanged()
                if (mode == Mode.MEMO_SCALE) return true
                mode = Mode.MULTI; gesturing = true
                computeFocus(e, -1)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                when (mode) {
                    Mode.DRAW -> moveDraw(e)
                    Mode.EXTRA -> {
                        val far = abs(e.x - downX) + abs(e.y - downY) > slop
                        val m = tapMemo
                        if (m != null && (dragging || far)) {
                            dragging = true
                            val d = toDoc(tapPage, e.x, e.y)
                            m.x = (memoStart[0] + d[0] - tapDoc[0]).coerceIn(0f, pw[tapPage] - 20f)
                            m.y = (memoStart[1] + d[1] - tapDoc[1]).coerceIn(0f, ph[tapPage] - 20f)
                            invalidate()
                        } else if (far) { mode = Mode.PAN; gesturing = true; lastX = e.x; lastY = e.y }
                    }
                    Mode.BOX -> {
                        val d = toDoc(boxPage, e.x, e.y)
                        val x = d[0].coerceIn(0f, pw[boxPage]); val y = d[1].coerceIn(0f, ph[boxPage])
                        box.set(minOf(tapDoc[0], x), minOf(tapDoc[1], y), maxOf(tapDoc[0], x), maxOf(tapDoc[1], y))
                        invalidate()
                    }
                    Mode.MEMO_SCALE -> tapMemo?.let { m ->
                        if (e.pointerCount >= 2) {
                            m.scale = (memoScale0 * dist(e) / pinchDist0).coerceIn(Memo.MIN_SCALE, Memo.MAX_SCALE)
                            invalidate()
                        }
                    }
                    Mode.PLACE -> if (abs(e.x - downX) + abs(e.y - downY) > slop) { mode = Mode.PAN; gesturing = true; lastX = e.x; lastY = e.y }
                    Mode.PAN -> { scrollByPx(lastX - e.x, lastY - e.y); lastX = e.x; lastY = e.y }
                    Mode.MULTI -> {
                        val ox = focusX; val oy = focusY
                        computeFocus(e, -1)
                        scrollByPx(ox - focusX, oy - focusY)
                    }
                    else -> {}
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.MEMO_SCALE) {
                    listener?.onExtrasChanged(); mode = Mode.WAIT
                } else if (mode == Mode.MULTI) {
                    computeFocus(e, idx)
                    if (e.pointerCount - 1 < 2) mode = Mode.WAIT // 남은 손가락으로 필기되지 않도록
                } else if (mode == Mode.DRAW && active?.pointerId == e.getPointerId(idx)) {
                    commitDraw(); mode = Mode.WAIT
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.DRAW -> commitDraw()
                    Mode.EXTRA -> {
                        val m = tapMemo; val q = tapCue
                        if (m != null && dragging) listener?.onExtrasChanged()
                        else if (m != null) {
                            val u = ExtrasPainter.unit(pw[tapPage], ph[tapPage])
                            val fold = m.collapsed || painter.foldZone(m, u, hitRect).contains(tapDoc[0], tapDoc[1])
                            listener?.onMemoTap(m, fold)
                        } else if (q != null) listener?.onCueTap(q)
                    }
                    Mode.PLACE -> listener?.onPlace(tool, tapPage, tapDoc[0], tapDoc[1])
                    Mode.BOX -> {
                        val p = boxPage; boxPage = -1
                        val min = 24f * ExtrasPainter.unit(pw[p], ph[p])
                        if (box.width() >= min && box.height() >= min) listener?.onBoxDrawn(p, RectF(box))
                        else listener?.onHint("손가락을 누른 채 끌어서 네모를 그려 주세요")
                    }
                    Mode.PAN -> fling()
                    else -> {}
                }
                endGesture()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.BOX) boxPage = -1
                if (mode == Mode.MEMO_SCALE) listener?.onExtrasChanged()
                if (mode == Mode.DRAW) cancelDraw()
                endGesture()
            }
        }
        return true
    }

    private fun endGesture() {
        mode = Mode.NONE
        gesturing = false
        velocity?.recycle(); velocity = null
        listener?.onViewChanged()
        invalidate()
    }

    private fun computeFocus(e: MotionEvent, skip: Int) {
        var x = 0f; var y = 0f; var n = 0
        for (i in 0 until e.pointerCount) { if (i == skip) continue; x += e.getX(i); y += e.getY(i); n++ }
        if (n > 0) { focusX = x / n; focusY = y / n }
    }

    private fun fling() {
        val v = velocity ?: return
        v.computeCurrentVelocity(1000)
        val vx = -v.xVelocity; val vy = -v.yVelocity
        if (abs(vx) < 50 && abs(vy) < 50) return
        scroller.fling(sx.toInt(), sy.toInt(), vx.toInt(), vy.toInt(),
            0, max(0f, contentW() - width).toInt(), 0, max(0f, contentH * zoom - height).toInt())
        settling = true
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat()
            clampScroll(); reportPage()
            postInvalidateOnAnimation()
        } else if (settling) {
            settling = false
            listener?.onViewChanged()
            invalidate()
        }
    }

    // ---------- 필기 ----------
    private fun startDraw(e: MotionEvent, p: Int) {
        val (x, y) = toDoc(p, e.x, e.y).let { it[0] to it[1] }
        val finger = !isPen(e, 0)
        if (tool == "eraser" || tool == "cut") {
            active = Active(p, e.getPointerId(0), null, ArrayList(), finger, e.eventTime)
            eraseAt(p, x, y)
        } else {
            val pr = isPen(e, 0) && e.pressure > 0
            val s = Stroke(tool, toolColor, toolWidth, pr)
            s.add(x, y, if (pr) e.pressure.coerceIn(0f, 1f) else 0.5f)
            active = Active(p, e.getPointerId(0), s, null, finger, e.eventTime)
        }
        mode = Mode.DRAW
        invalidate()
    }

    private fun moveDraw(e: MotionEvent) {
        val a = active ?: return
        val pi = e.findPointerIndex(a.pointerId)
        if (pi < 0) return
        val r = pageRect(a.page, tmp)
        val s = pw[a.page] / r.width()
        val minD = 0.6f * s
        fun addPt(px: Float, py: Float, pr: Float) {
            val x = (px - r.left) * s; val y = (py - r.top) * s
            val st = a.stroke
            if (st != null) {
                if (abs(x - st.lastX()) + abs(y - st.lastY()) < minD) return
                st.add(x, y, if (st.pressure) pr.coerceIn(0f, 1f) else 0.5f)
            } else eraseAt(a.page, x, y)
        }
        for (h in 0 until e.historySize) addPt(e.getHistoricalX(pi, h), e.getHistoricalY(pi, h), e.getHistoricalPressure(pi, h))
        addPt(e.getX(pi), e.getY(pi), e.getPressure(pi))
        invalidate()
    }

    private var eraserX = 0f
    private var eraserY = 0f
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99505050.toInt() }

    private fun eraseAt(page: Int, x: Float, y: Float) {
        val a = active ?: return
        eraserX = x; eraserY = y
        val r = max(6f, toolWidth) * dp * (pw[page] / pageRect(page, tmp).width())
        val list = ink.pages[page] ?: return
        var changed = false
        if (tool == "cut") {
            var i = 0
            while (i < list.size) {
                val s = list[i]
                val pieces = s.cut(x, y, r)
                if (pieces == null) { i++; continue }
                list.removeAt(i)
                // 이번 손놀림에서 만든 조각을 다시 자르면 원본 목록에는 넣지 않는다
                if (!a.added.remove(s)) a.erased?.add(s)
                list.addAll(i, pieces); a.added.addAll(pieces)
                i += pieces.size
                changed = true
            }
        } else {
            val it = list.iterator()
            while (it.hasNext()) { val s = it.next(); if (s.hits(x, y, r)) { a.erased?.add(s); it.remove(); changed = true } }
        }
        if (changed) invalidate()
    }

    private fun commitDraw() {
        val a = active ?: return
        active = null
        if (a.erased != null) {
            if (a.erased.isNotEmpty() || a.added.isNotEmpty()) push(Action(a.page, a.added.toList(), a.erased.toList()))
        } else if (a.stroke != null) {
            ink.list(a.page) += a.stroke
            push(Action(a.page, listOf(a.stroke), emptyList()))
        }
        invalidate()
    }

    private fun cancelDraw() {
        val a = active ?: return
        active = null
        if (a.added.isNotEmpty()) ink.list(a.page).removeAll(a.added.toSet())
        if (!a.erased.isNullOrEmpty()) ink.list(a.page).addAll(a.erased)
        invalidate()
    }

    // ---------- 실행 취소 ----------
    private class Action(val page: Int, val add: List<Stroke>, val remove: List<Stroke>)
    private val undo = ArrayList<Action>()
    private val redo = ArrayList<Action>()

    private fun push(a: Action) {
        undo += a
        if (undo.size > 200) undo.removeAt(0)
        redo.clear()
        changed()
    }

    private fun apply(a: Action, reverse: Boolean) {
        val l = ink.list(a.page)
        val add = if (reverse) a.remove else a.add
        val rem = (if (reverse) a.add else a.remove).toSet()
        l.removeAll { it in rem }
        l.addAll(add)
        // 보이지 않는 쪽이면 그 쪽으로 이동
        val (v0, v1) = visibleRange()
        if (a.page !in v0..v1) goToPage(a.page)
        invalidate()
    }

    private fun changed() {
        listener?.onHistoryChanged(undo.isNotEmpty(), redo.isNotEmpty())
        listener?.onInkChanged()
    }

    fun undo() { val a = undo.removeLastOrNull() ?: return; apply(a, true); redo += a; changed() }
    fun redo() { val a = redo.removeLastOrNull() ?: return; apply(a, false); undo += a; changed() }

    fun clearPage(i: Int = page) {
        val l = ink.pages[i] ?: return
        if (l.isEmpty()) return
        val removed = l.toList()
        l.clear()
        push(Action(i, emptyList(), removed))
        invalidate()
    }
}
