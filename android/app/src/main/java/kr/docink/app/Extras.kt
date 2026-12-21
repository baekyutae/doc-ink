package kr.docink.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** 포스트잇 메모. 위치는 그 쪽의 문서 단위(왼쪽 위 기준) */
class Memo(
    val id: String,
    val page: Int,
    var x: Float,
    var y: Float,
    var text: String,
    var collapsed: Boolean = false,
    var at: Long = System.currentTimeMillis(),
    var scale: Float = 1f, // 두 손가락으로 키우고 줄인 배율
    var pt: Float = DEFAULT_PT, // 글씨 크기(포인트, 문서 기준). 10pt = 예전 ‘보통’
) {
    /** 10pt 를 1 로 하는 글씨 배율 */
    val textScale get() = pt / DEFAULT_PT
    internal var layout: StaticLayout? = null
    internal var layoutKey = ""

    fun toJson(): JSONObject = JSONObject().put("id", id).put("page", page)
        .put("x", x.toDouble()).put("y", y.toDouble()).put("text", text)
        .put("collapsed", collapsed).put("at", at).put("scale", scale.toDouble()).put("pt", pt.toDouble())

    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 3f
        const val DEFAULT_PT = 10f
        const val MIN_PT = 6f
        const val MAX_PT = 40f
        fun fromJson(o: JSONObject): Memo? {
            val text = o.optString("text").takeIf { it.isNotEmpty() } ?: return null
            val x = o.optDouble("x").toFloat(); val y = o.optDouble("y").toFloat()
            if (!x.isFinite() || !y.isFinite()) return null
            return Memo(o.optString("id").ifEmpty { newId() }, o.optInt("page"), x, y, text.take(2000),
                o.optBoolean("collapsed"), o.optLong("at", System.currentTimeMillis()),
                o.optDouble("scale", 1.0).toFloat().takeIf { it.isFinite() }?.coerceIn(Memo.MIN_SCALE, Memo.MAX_SCALE) ?: 1f,
                // v0.3.20 은 배율(ts)로 저장했다 → 포인트로 바꿔 읽는다
                (if (o.has("pt")) o.optDouble("pt", 10.0) else o.optDouble("ts", 1.0) * DEFAULT_PT)
                    .toFloat().takeIf { it.isFinite() }?.coerceIn(MIN_PT, MAX_PT) ?: DEFAULT_PT)
        }
    }
}

/**
 * 행사 진행 순서(큐) = 슬라이드 한 장.
 * 그 쪽 안의 네모 영역(문서 단위)에 묶인다. w·h 가 0 이면 옛 방식(높이만)으로, 불러올 때 영역으로 바꾼다.
 */
class Cue(
    val id: String,
    var page: Int,
    var y: Float,
    var time: String,
    var title: String,
    var done: Boolean = false,
    var x: Float = 0f,
    var w: Float = 0f,
    var h: Float = 0f,
) {
    fun hasRegion() = w > 0f && h > 0f
    fun region(out: RectF): RectF = out.apply { set(x, y, x + w, y + h) }
    fun setRegion(r: RectF) { x = r.left; y = r.top; w = r.width(); h = r.height() }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("page", page).put("y", y.toDouble())
        .put("x", x.toDouble()).put("w", w.toDouble()).put("h", h.toDouble())
        .put("time", time).put("title", title).put("done", done)

    companion object {
        fun fromJson(o: JSONObject): Cue? {
            val title = o.optString("title").takeIf { it.isNotEmpty() } ?: return null
            fun f(k: String) = o.optDouble(k, 0.0).toFloat().takeIf { it.isFinite() } ?: 0f
            return Cue(o.optString("id").ifEmpty { newId() }, o.optInt("page"), f("y"),
                o.optString("time").take(20), title.take(200), o.optBoolean("done"),
                f("x"), maxOf(0f, f("w")), maxOf(0f, f("h")))
        }
    }
}

private fun newId() = java.lang.Long.toString(System.nanoTime(), 36)

/** 한 문서의 메모·쪽 확인·큐 */
class Extras {
    val memos = ArrayList<Memo>()
    val checked = java.util.TreeSet<Int>()
    val cues = ArrayList<Cue>()

    fun newMemo(page: Int, x: Float, y: Float, text: String) = Memo(newId(), page, x, y, text).also { memos += it }
    fun newCue(page: Int, r: RectF, time: String, title: String) =
        Cue(newId(), page, r.top, time, title, x = r.left, w = r.width(), h = r.height()).also { cues += it; sortCues() }

    /** 옛 큐(높이만 있음)를 ‘그 높이 ~ 같은 쪽 다음 큐(또는 쪽 끝)’ 영역으로 바꾼다. 바뀐 게 있으면 true */
    fun migrateCues(pageW: (Int) -> Float, pageH: (Int) -> Float, pages: Int): Boolean {
        var changed = false
        sortCues()
        for ((k, q) in cues.withIndex()) {
            if (q.hasRegion() || q.page !in 0 until pages) continue
            val next = cues.drop(k + 1).firstOrNull { it.page == q.page && it.y > q.y + 1 }
            val top = (q.y - 6f).coerceAtLeast(0f)
            val bottom = next?.y ?: pageH(q.page)
            q.x = 0f; q.y = top; q.w = pageW(q.page); q.h = (bottom - top).coerceAtLeast(40f)
            changed = true
        }
        return changed
    }

    fun sortCues() = cues.sortWith(compareBy({ it.page }, { it.y }, { it.x }))
    /** 아직 안 한 첫 큐 = 지금 할 큐 */
    fun currentCue(): Cue? = cues.firstOrNull { !it.done }

    fun toJson(): JSONObject = JSONObject()
        .put("memos", JSONArray().apply { memos.forEach { put(it.toJson()) } })
        .put("checked", JSONArray().apply { checked.forEach { put(it) } })
        .put("cues", JSONArray().apply { cues.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): Extras {
            val e = Extras()
            o.optJSONArray("memos")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let(Memo::fromJson)?.let { e.memos += it } }
            o.optJSONArray("checked")?.let { a -> for (i in 0 until a.length()) a.optInt(i, -1).takeIf { it >= 0 }?.let { e.checked += it } }
            o.optJSONArray("cues")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let(Cue::fromJson)?.let { e.cues += it } }
            e.sortCues()
            return e
        }
    }
}

/**
 * 메모·큐 표시 그리기. 캔버스는 이미 그 쪽의 문서 단위로 바뀌어 있다.
 * 크기는 쪽의 짧은 변(793 = A4 짧은 변, 96dpi)을 기준으로 맞춰 확대와 함께 커진다.
 */
class ExtrasPainter {
    companion object {
        fun unit(pw: Float, ph: Float) = min(pw, ph) / 793f
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    private val YELLOW = 0xFFFFF59A.toInt()
    private val YELLOW_EDGE = 0xFFE3CF4A.toInt()
    private val BLUE = 0xFF2F6FDE.toInt()

    fun memoWidth(u: Float) = 210f * u
    /** 글씨가 커지면 메모 폭도 같이 넓혀 한 줄 글자 수가 너무 줄지 않게(글씨가 메모 밖으로 나가지 않는다) */
    fun memoWidth(m: Memo, u: Float) = memoWidth(u) * kotlin.math.sqrt(m.textScale).coerceIn(1f, 2.2f)
    /** 화면 배율·핀치 배율을 모두 넣은 펼친 메모 폭(문서 단위) */
    fun memoOuterWidth(m: Memo, u0: Float) = memoWidth(m, u0 * m.scale)
    fun iconSize(u: Float) = 26f * u
    private fun headerH(u: Float) = 18f * u
    private fun pad(u: Float) = 9f * u

    /** 메모가 차지하는 사각형(문서 단위) */
    fun memoBounds(m: Memo, u0: Float, out: RectF): RectF {
        val u = u0 * m.scale
        if (m.collapsed) return out.apply { set(m.x, m.y, m.x + iconSize(u), m.y + iconSize(u)) }
        val l = layoutOf(m, u)
        return out.apply { set(m.x, m.y, m.x + memoWidth(m, u), m.y + headerH(u) + l.height + pad(u) * 1.6f) }
    }

    /** 펼친 메모의 오른쪽 위 ‘접기’ 영역 */
    fun foldZone(m: Memo, u0: Float, out: RectF): RectF =
        foldZoneScaled(m, u0 * m.scale, out)

    private fun foldZoneScaled(m: Memo, u: Float, out: RectF): RectF =
        out.apply { set(m.x + memoWidth(m, u) - 30f * u, m.y, m.x + memoWidth(m, u), m.y + 26f * u) }

    private fun layoutOf(m: Memo, u: Float): StaticLayout {
        val key = "${m.text.hashCode()}:$u:${m.textScale}"
        m.layout?.takeIf { m.layoutKey == key }?.let { return it }
        text.textSize = 13.5f * u * m.textScale
        text.color = 0xFF2B2A27.toInt()
        val w = (memoWidth(m, u) - 2 * pad(u)).toInt().coerceAtLeast(10)
        val l = StaticLayout.Builder.obtain(m.text, 0, m.text.length, TextPaint(text), w)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.15f).build()
        m.layout = l; m.layoutKey = key
        return l
    }

    fun drawMemo(c: Canvas, m: Memo, u0: Float) {
        memoBounds(m, u0, r)
        val u = u0 * m.scale
        // 그림자
        fill.color = 0x33000000
        c.drawRoundRect(r.left + 1.5f * u, r.top + 2.5f * u, r.right + 1.5f * u, r.bottom + 2.5f * u, 3f * u, 3f * u, fill)
        fill.color = YELLOW
        c.drawRoundRect(r, 3f * u, 3f * u, fill)
        line.color = YELLOW_EDGE; line.strokeWidth = 0.8f * u
        c.drawRoundRect(r, 3f * u, 3f * u, line)
        if (m.collapsed) {
            // 접힌 메모: 줄 세 개짜리 쪽지 모양
            line.color = 0xFF8A7A10.toInt(); line.strokeWidth = 1.6f * u
            val s = iconSize(u)
            for (k in 0 until 3) {
                val yy = m.y + s * (0.32f + k * 0.18f)
                c.drawLine(m.x + s * 0.24f, yy, m.x + s * (if (k == 2) 0.55f else 0.76f), yy, line)
            }
            return
        }
        // 머리줄: 시각 + 접기 표시
        text.textSize = 9.5f * u; text.color = 0xFF8A7A10.toInt()
        val p = pad(u)
        val t = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.KOREAN).format(java.util.Date(m.at))
        c.drawText("메모 · $t", m.x + p, m.y + 13f * u, text)
        line.color = 0xFF8A7A10.toInt(); line.strokeWidth = 1.4f * u
        c.drawLine(m.x + memoWidth(m, u) - 20f * u, m.y + 10f * u, m.x + memoWidth(m, u) - 10f * u, m.y + 10f * u, line)
        c.save()
        c.translate(m.x + p, m.y + headerH(u))
        layoutOf(m, u).draw(c)
        c.restore()
    }

    private val dash = android.graphics.DashPathEffect(floatArrayOf(6f, 4f), 0f)

    /** 큐 번호표(영역 왼쪽 위). 누르는 자리 */
    fun cueBadge(cue: Cue, no: Int, u: Float, out: RectF): RectF {
        text.textSize = 11f * u
        val w = text.measureText(cueLabel(cue, no)) + 14f * u
        val left = cue.x.coerceAtLeast(0f)
        val top = cue.y - 20f * u
        return out.apply { set(left, maxOf(0f, top), left + w, maxOf(0f, top) + 18f * u) }
    }

    private fun cueLabel(c: Cue, no: Int) = if (c.time.isNotEmpty()) "$no  ${c.time}" else "$no"

    /** 큐 영역 테두리 + 번호표 */
    fun drawCue(c: Canvas, cue: Cue, no: Int, current: Boolean, u: Float) {
        val col = when {
            current -> BLUE
            cue.done -> 0xFFB5B1A8.toInt()
            else -> 0xFF5B8DEF.toInt()
        }
        cue.region(r)
        if (current) { fill.color = 0x142F6FDE; c.drawRect(r, fill) }
        line.color = col
        line.strokeWidth = (if (current) 2.4f else 1.3f) * u
        line.pathEffect = if (current) null else dash
        c.drawRect(r, line)
        line.pathEffect = null
        cueBadge(cue, no, u, r)
        fill.color = col
        c.drawRoundRect(r, 4f * u, 4f * u, fill)
        text.textSize = 11f * u; text.color = Color.WHITE
        c.drawText(cueLabel(cue, no), r.left + 7f * u, r.top + 13f * u, text)
    }

    /** PDF 내보내기용: 그 쪽의 메모만 그린다 */
    fun drawPage(c: Canvas, e: Extras, page: Int, pw: Float, ph: Float) {
        val u = unit(pw, ph)
        e.memos.filter { it.page == page }.forEach { drawMemo(c, it, u) }
    }
}
