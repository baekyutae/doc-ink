package kr.docink.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 필기 한 획. 좌표·굵기는 문서 페이지 단위.
 * 저장 형식은 웹 버전과 같다: {kind, color:"#rrggbb", width, pr, pts:[[x,y,p],...]}
 */
class Stroke(
    val kind: String, // "pen" | "hl"
    val color: Int,
    val width: Float,
    val pressure: Boolean,
) {
    var pts = FloatArray(96) // x, y, p 반복
    var n = 0 // 점 개수
    private var path: Path? = null
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE

    fun add(x: Float, y: Float, p: Float) {
        if (n * 3 + 3 > pts.size) pts = pts.copyOf(pts.size * 2)
        pts[n * 3] = x; pts[n * 3 + 1] = y; pts[n * 3 + 2] = p
        n++
        minX = min(minX, x); minY = min(minY, y); maxX = max(maxX, x); maxY = max(maxY, y)
        path = null
    }

    fun lastX() = pts[(n - 1) * 3]
    fun lastY() = pts[(n - 1) * 3 + 1]

    private fun buildPath(): Path {
        val p = Path()
        p.moveTo(pts[0], pts[1])
        if (n == 1) { p.lineTo(pts[0] + 0.01f, pts[1]); return p }
        for (i in 1 until n - 1) {
            val x = pts[i * 3]; val y = pts[i * 3 + 1]
            val nx = pts[(i + 1) * 3]; val ny = pts[(i + 1) * 3 + 1]
            p.quadTo(x, y, (x + nx) / 2, (y + ny) / 2)
        }
        p.lineTo(pts[(n - 1) * 3], pts[(n - 1) * 3 + 1])
        return p
    }

    /** 캔버스가 이미 문서 단위로 변환돼 있다고 보고 그린다 */
    fun draw(c: Canvas, paint: Paint) {
        if (n == 0) return
        paint.color = color
        if (kind == "hl") paint.alpha = 92 else paint.alpha = 255
        if (!pressure || n < 2) {
            paint.strokeWidth = width
            c.drawPath(path ?: buildPath().also { path = it }, paint)
        } else {
            for (i in 1 until n) {
                val pr = (pts[(i - 1) * 3 + 2] + pts[i * 3 + 2]) / 2
                paint.strokeWidth = width * (0.35f + pr * 1.1f)
                c.drawLine(pts[(i - 1) * 3], pts[(i - 1) * 3 + 1], pts[i * 3], pts[i * 3 + 1], paint)
            }
        }
    }

    /**
     * 부분 지우개: 원(x, y, r) 안에 든 부분만 잘라 낸다.
     * 닿지 않으면 null, 닿으면 남은 조각들(없을 수도 있음)을 돌려준다.
     */
    fun cut(x: Float, y: Float, r0: Float): List<Stroke>? {
        val r = r0 + width / 2
        if (x < minX - r || x > maxX + r || y < minY - r || y > maxY + r) return null
        if (!hits(x, y, r0)) return null
        // 점 사이가 성기면 지우개가 점 사이를 지나칠 수 있어 잘게 나눈 뒤 자른다
        val step = max(0.5f, r0 / 2)
        val r2 = r * r
        val out = ArrayList<Stroke>()
        var cur: Stroke? = null
        fun visit(px: Float, py: Float, pp: Float) {
            val dx = px - x; val dy = py - y
            if (dx * dx + dy * dy <= r2) { cur = null; return }
            val c = cur ?: Stroke(kind, color, width, pressure).also { cur = it; out += it }
            c.add(px, py, pp)
        }
        visit(pts[0], pts[1], pts[2])
        for (i in 1 until n) {
            val ax = pts[(i - 1) * 3]; val ay = pts[(i - 1) * 3 + 1]; val ap = pts[(i - 1) * 3 + 2]
            val bx = pts[i * 3]; val by = pts[i * 3 + 1]; val bp = pts[i * 3 + 2]
            val len = kotlin.math.hypot(bx - ax, by - ay)
            val k = if (len > step) kotlin.math.ceil(len / step).toInt() else 1
            for (j in 1 until k) {
                val t = j.toFloat() / k
                visit(ax + (bx - ax) * t, ay + (by - ay) * t, ap + (bp - ap) * t)
            }
            visit(bx, by, bp)
        }
        return out.filter { it.n >= 2 || it.width > 3f }
    }

    fun hits(x: Float, y: Float, r0: Float): Boolean {
        val r = r0 + width / 2
        if (x < minX - r || x > maxX + r || y < minY - r || y > maxY + r) return false
        if (n == 1) return hypot(pts[0] - x, pts[1] - y) <= r
        for (i in 1 until n) {
            val ax = pts[(i - 1) * 3]; val ay = pts[(i - 1) * 3 + 1]
            val bx = pts[i * 3]; val by = pts[i * 3 + 1]
            val dx = bx - ax; val dy = by - ay
            val l = dx * dx + dy * dy
            var t = if (l > 0) ((x - ax) * dx + (y - ay) * dy) / l else 0f
            t = t.coerceIn(0f, 1f)
            if (hypot(ax + t * dx - x, ay + t * dy - y) <= r) return true
        }
        return false
    }

    fun toJson(): JSONObject {
        val a = JSONArray()
        for (i in 0 until n) a.put(JSONArray().put(r(pts[i * 3])).put(r(pts[i * 3 + 1])).put(r(pts[i * 3 + 2])))
        return JSONObject().put("kind", kind).put("color", String.format("#%06x", color and 0xffffff))
            .put("width", width.toDouble()).put("pr", pressure).put("pts", a)
    }

    private fun r(v: Float) = Math.round(v * 100) / 100.0

    companion object {
        fun fromJson(o: JSONObject): Stroke? {
            val kind = o.optString("kind").takeIf { it == "pen" || it == "hl" } ?: return null
            val color = runCatching { Color.parseColor(o.optString("color")) }.getOrNull() ?: return null
            val width = o.optDouble("width", 2.0).toFloat().takeIf { it.isFinite() && it > 0 && it < 200 } ?: return null
            val s = Stroke(kind, color, width, o.optBoolean("pr"))
            val a = o.optJSONArray("pts") ?: return null
            for (i in 0 until a.length()) {
                val p = a.optJSONArray(i) ?: continue
                val x = p.optDouble(0).toFloat(); val y = p.optDouble(1).toFloat()
                if (x.isFinite() && y.isFinite()) s.add(x, y, p.optDouble(2, 0.5).toFloat().coerceIn(0f, 1f))
            }
            return if (s.n > 0) s else null
        }
    }
}

/** 페이지별 필기 묶음 */
class InkBook {
    val pages = HashMap<Int, MutableList<Stroke>>()

    fun list(i: Int) = pages.getOrPut(i) { ArrayList() }

    fun inkPageCount() = pages.values.count { it.isNotEmpty() }

    fun toJson(): JSONObject {
        val o = JSONObject()
        for ((k, v) in pages) if (v.isNotEmpty()) o.put(k.toString(), JSONArray().apply { v.forEach { put(it.toJson()) } })
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): InkBook {
            val b = InkBook()
            for (k in o.keys()) {
                val page = k.toIntOrNull() ?: continue
                val a = o.optJSONArray(k) ?: continue
                val l = b.list(page)
                for (i in 0 until a.length()) Stroke.fromJson(a.optJSONObject(i) ?: continue)?.let { l += it }
            }
            return b
        }
    }
}
