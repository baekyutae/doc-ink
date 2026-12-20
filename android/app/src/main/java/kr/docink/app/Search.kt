package kr.docink.app

import android.graphics.RectF

/** 쪽 위의 글자 덩어리 하나(문서 단위). cx 는 글자 경계 x(런 왼쪽 기준, 글자 수 + 1 개) */
class TextRun(val x: Float, val y: Float, val w: Float, val h: Float, val cx: FloatArray, val text: String) {
    /** 코드포인트 단위로 자른 글자들 */
    val chars: IntArray = text.codePoints().toArray()

    /** i..j(포함) 번째 글자를 감싸는 네모 */
    fun span(i: Int, j: Int, out: RectF): RectF {
        val n = chars.size
        val l = cx.getOrNull(i) ?: (w * i / n.coerceAtLeast(1))
        val r = cx.getOrNull(j + 1) ?: (w * (j + 1) / n.coerceAtLeast(1))
        return out.apply { set(x + l, y, x + r, y + h) }
    }
}

/** 찾은 곳 하나: 쪽, 하이라이트할 네모들(문서 단위), 앞뒤 글자 미리보기 */
class Hit(val page: Int, val rects: List<RectF>, val snippet: String) {
    val bounds: RectF = RectF(rects[0]).also { b -> rects.forEach { b.union(it) } }
}

object TextSearch {
    /** 브리지의 줄 형식(`x y w h\t경계들\t글자`)을 읽는다 */
    fun parse(s: String?): List<TextRun> {
        if (s.isNullOrEmpty()) return emptyList()
        val out = ArrayList<TextRun>()
        for (line in s.split('\n')) {
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3 || parts[2].isEmpty()) continue
            val b = parts[0].split(' ').mapNotNull { it.toFloatOrNull() }
            if (b.size < 4) continue
            val cx = if (parts[1].isEmpty()) FloatArray(0)
                else parts[1].split(',').map { it.toFloatOrNull() ?: 0f }.toFloatArray()
            out += TextRun(b[0], b[1], b[2], b[3], cx, parts[2])
        }
        return out
    }

    private fun norm(c: Int): Int = Character.toLowerCase(c)

    /**
     * 한 쪽에서 query 를 모두 찾는다. 띄어쓰기는 무시한다(‘개회 선언’ = ‘개회선언’),
     * 영문 대소문자도 구분하지 않는다. 글자 덩어리가 나뉘어 있어도 이어서 찾는다.
     */
    fun find(page: Int, runs: List<TextRun>, query: String): List<Hit> {
        val q = query.codePoints().filter { !Character.isWhitespace(it) }.map { norm(it) }.toArray()
        if (q.isEmpty()) return emptyList()
        // 공백을 뺀 글자들을 한 줄로 늘어놓고, 각 글자가 어느 런의 몇 번째인지 기억
        val seq = ArrayList<Int>(); val runOf = ArrayList<Int>(); val idxOf = ArrayList<Int>()
        runs.forEachIndexed { r, run ->
            run.chars.forEachIndexed { i, c ->
                if (!Character.isWhitespace(c) && c != 0xA0) { seq += norm(c); runOf += r; idxOf += i }
            }
        }
        val hits = ArrayList<Hit>()
        var s = 0
        while (s + q.size <= seq.size) {
            var ok = true
            for (k in q.indices) if (seq[s + k] != q[k]) { ok = false; break }
            if (!ok) { s++; continue }
            // 같은 런에 속한 글자끼리 묶어 네모를 만든다
            val rects = ArrayList<RectF>()
            var k = s
            while (k < s + q.size) {
                val r = runOf[k]; val i0 = idxOf[k]
                var e = k
                while (e + 1 < s + q.size && runOf[e + 1] == r) e++
                rects += runs[r].span(i0, idxOf[e], RectF())
                k = e + 1
            }
            hits += Hit(page, rects, snippet(runs, runOf[s], runOf[s + q.size - 1]))
            s += q.size
        }
        return hits
    }

    /** 찾은 곳이 들어 있는 런과 그 앞뒤 런으로 한 줄 미리보기 */
    private fun snippet(runs: List<TextRun>, a: Int, b: Int): String {
        val y = runs[a].y
        val sb = StringBuilder()
        // 같은 줄(높이가 거의 같은)의 앞뒤 런까지
        var from = a
        while (from > 0 && kotlin.math.abs(runs[from - 1].y - y) < 2f && a - from < 3) from--
        var to = b
        while (to + 1 < runs.size && kotlin.math.abs(runs[to + 1].y - y) < 2f && to - b < 3) to++
        for (r in from..to) {
            // 표 칸처럼 떨어져 있는 덩어리 사이에는 띄어 쓴다
            if (r > from && runs[r].x > runs[r - 1].x + runs[r - 1].w + 2f) sb.append("  ")
            sb.append(runs[r].text)
        }
        return sb.toString().replace(Regex("[ \\t]{3,}"), "  ").trim().let { if (it.length > 60) it.take(60) + "…" else it }
    }
}
