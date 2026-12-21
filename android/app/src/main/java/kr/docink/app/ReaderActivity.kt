package kr.docink.app

import android.app.Activity
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** 문서 보기 + 필기 화면 */
class ReaderActivity : Activity(), DocView.Listener {
    private lateinit var store: Store
    private lateinit var doc: Store.Doc
    private lateinit var view: DocView
    private val main = Handler(Looper.getMainLooper())

    private lateinit var status: TextView
    private lateinit var pageLabel: TextView
    private lateinit var undoBtn: TextView
    private lateinit var redoBtn: TextView
    private val toolBtns = HashMap<String, TextView>()

    private var loaded = false
    private var extrasLoaded: Extras? = null
    private var extrasDirty = false
    private var prevTool = "pen"
    private lateinit var checkBtn: TextView
    private lateinit var topBar: View
    private lateinit var topLine: View
    private lateinit var dock: View
    private lateinit var body: LinearLayout
    private lateinit var frame: FrameLayout
    private var docPassword: String? = null
    private val busy by lazy { Busy(this) }
    private var exported: java.io.File? = null
    private var inkDirty = false
    private var viewDirty = false
    private var closed = false

    // 도구별 색·굵기 (문서 단위; 웹판과 같은 값)
    private val penColors = listOf("#1b1b1b", "#d93025", "#1a5fd0", "#188038")
    private val hlColors = listOf("#ffd400", "#7ee36b", "#ff8ad8", "#66d4ff")
    private val penWidths = listOf(1.4f, 2.2f, 3.6f)
    private val hlWidths = listOf(10f, 16f, 24f)
    private val eraserWidths = listOf(8f, 16f, 30f)
    private var penColor = 0; private var hlColor = 0
    private var penW = 1; private var hlW = 1; private var erW = 1

    companion object {
        private const val ACCENT = 0xFF2F6FDE.toInt()
        private const val INK = 0xFF1B1B1B.toInt()
        private const val MUTED = 0xFF77736B.toInt()
        private const val LINE = 0xFFE3E0DA.toInt()
        private const val SELECTED = 0xFFE6EEFC.toInt()
        private const val REQ_SAVE_PDF = 11
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store(this)
        val d = intent.getStringExtra("id")?.let { store.getDoc(it) }
        if (d == null) { finish(); return }
        doc = d
        window.statusBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val p = getSharedPreferences("tools", MODE_PRIVATE)
        penColor = p.getInt("penColor", 0); hlColor = p.getInt("hlColor", 0)
        penW = p.getInt("penW", 1); hlW = p.getInt("hlW", 1); erW = p.getInt("erW", 1)
        setContentView(buildUi())
        view.tool = p.getString("tool", "pen") ?: "pen"
        applyTool()
        open(null)
    }

    // ---------------- 화면 ----------------
    /*
     * 화면 구성 (펜 앱들의 공통 틀을 따른다)
     * - 위 앱 막대: 문서 전체에 대한 일(목록, 찾기, 큐, 진행 모드, 내보내기, 더보기)만
     * - 왼쪽(또는 오른쪽) 떠 있는 도구판: 필기 도구 + 되돌리기. 고른 도구를 한 번 더 누르면 색·굵기 창
     * - 아래 떠 있는 쪽 막대: 쪽 넘김·확인·확대
     */
    private lateinit var palette: LinearLayout
    private var toolPopup: android.widget.PopupWindow? = null

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(4f), dpi(4f), dpi(4f), dpi(4f))
            minimumHeight = dpi(56f)
        }
        bar.addView(actionBtn(R.drawable.ic_arrow_back, "목록") { finish() })
        bar.addView(TextView(this).apply {
            text = doc.name; textSize = 16f; setTextColor(INK)
            setTypeface(typeface, Typeface.BOLD)
            setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dpi(8f), 0, dpi(12f), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(actionBtn(R.drawable.ic_search, "찾기") { openSearch() })
        bar.addView(actionBtn(R.drawable.ic_slideshow, "진행 모드") { startSlide() })
        bar.addView(actionBtn(R.drawable.ic_ios_share, "내보내기") { exportMenu() })
        bar.addView(actionBtn(R.drawable.ic_more_vert, null, "더보기") { moreMenu() })
        root.addView(bar)
        topBar = bar
        topLine = View(this).apply { setBackgroundColor(LINE) }
        root.addView(topLine, LinearLayout.LayoutParams(-1, 1))

        frame = FrameLayout(this)
        view = DocView(this).also { it.listener = this }
        frame.addView(view, FrameLayout.LayoutParams(-1, -1))

        status = TextView(this).apply {
            textSize = 17f; gravity = Gravity.CENTER; setTextColor(INK)
            text = "문서를 여는 중…"
        }
        frame.addView(status, FrameLayout.LayoutParams(-1, -1))

        // 필기 도구판
        palette = buildPalette()
        frame.addView(palette, paletteParams())

        // 아래 가운데: 쪽 넘김 + 확인 + 확대
        val dock = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xF2FFFFFF.toInt(), dp(24f), 1, LINE)
            setPadding(dpi(4f), dpi(2f), dpi(4f), dpi(2f))
            elevation = dp(4f)
        }
        dock.addView(dockBtn(R.drawable.ic_chevron_left, "이전") { turn(-1) })
        // 쪽 번호를 누르면 원하는 쪽으로 이동
        pageLabel = iconBtn("") { askPage() }.apply {
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(Color.parseColor("#f1efea"), dp(10f))
        }
        dock.addView(pageLabel)
        dock.addView(dockBtn(R.drawable.ic_chevron_right, "다음", iconEnd = true) { turn(1) })
        checkBtn = iconBtn("✓ 확인") { toggleCheck() }
        dock.addView(checkBtn)
        dock.addView(divider())
        dock.addView(dockBtn(R.drawable.ic_zoom_out, null, "축소") { view.setZoom(view.zoom / 1.25f) })
        dock.addView(iconBtn("맞춤") { view.setZoom(1f) })
        dock.addView(dockBtn(R.drawable.ic_zoom_in, null, "확대") { view.setZoom(view.zoom * 1.25f) })
        frame.addView(dock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, dpi(14f)) })
        this.dock = dock

        searchBar = buildSearchBar()
        searchBar.visible(false)
        frame.addView(searchBar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(dpi(8f), dpi(10f), dpi(8f), 0) })

        body = LinearLayout(this)
        body.addView(frame, LinearLayout.LayoutParams(0, -1, 1f))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun icon(res: Int, color: Int, sizeDp: Float = 24f): android.graphics.drawable.Drawable =
        getDrawable(res)!!.mutate().apply {
            setTint(color)
            val s = dpi(sizeDp); setBounds(0, 0, s, s)
        }

    /** 앱 막대 단추: 아이콘 + (있으면) 글자 */
    private fun actionBtn(res: Int, label: String?, desc: String? = label, onClick: () -> Unit) = TextView(this).apply {
        text = label ?: ""; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(INK)
        contentDescription = desc
        setCompoundDrawablesRelative(icon(res, INK), null, null, null)
        compoundDrawablePadding = if (label != null) dpi(6f) else 0
        minWidth = dpi(48f); minHeight = dpi(48f)
        setPadding(dpi(if (label != null) 12f else 12f), 0, dpi(if (label != null) 14f else 12f), 0)
        background = rounded(Color.TRANSPARENT, dp(24f))
        setOnClickListener { onClick() }
    }

    private fun setActionOn(b: TextView, on: Boolean) {
        val c = if (on) ACCENT else INK
        b.background = rounded(if (on) SELECTED else Color.TRANSPARENT, dp(24f))
        b.setTextColor(c)
        b.compoundDrawablesRelative[0]?.setTint(c)
    }

    /** 쪽 막대 단추 */
    private fun dockBtn(res: Int, label: String?, desc: String? = label, iconEnd: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label ?: ""; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(INK); contentDescription = desc
        val d = icon(res, INK, 22f)
        if (iconEnd) setCompoundDrawablesRelative(null, null, d, null) else setCompoundDrawablesRelative(d, null, null, null)
        compoundDrawablePadding = if (label != null) dpi(2f) else 0
        minWidth = dpi(44f); minHeight = dpi(44f)
        setPadding(dpi(8f), 0, dpi(8f), 0)
        background = rounded(Color.TRANSPARENT, dp(10f))
        setOnClickListener { onClick() }
    }

    private fun iconBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(INK)
        minWidth = dpi(44f); minHeight = dpi(44f)
        setPadding(dpi(10f), 0, dpi(10f), 0)
        background = rounded(Color.TRANSPARENT, dp(10f))
        setOnClickListener { onClick() }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(LINE)
        layoutParams = LinearLayout.LayoutParams(1, dpi(26f)).apply { setMargins(dpi(6f), 0, dpi(6f), 0) }
    }

    // ---------------- 도구판 ----------------
    private val paletteKeys = listOf("hand", "pen", "hl", "erase", "memo")

    /** 세로로 선 도구 단추(아이콘 위, 이름 아래) */
    private fun toolBtn(res: Int, label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 11f; gravity = Gravity.CENTER
        setTextColor(INK)
        setCompoundDrawablesRelative(null, icon(res, INK), null, null)
        compoundDrawablePadding = dpi(2f)
        setPadding(0, dpi(7f), 0, dpi(6f))
        background = rounded(Color.TRANSPARENT, dp(14f))
        setOnClickListener { onClick() }
    }

    private fun buildPalette(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = rounded(0xF7FFFFFF.toInt(), dp(20f), 1, LINE)
        elevation = dp(4f)
        setPadding(dpi(4f), dpi(6f), dpi(4f), dpi(6f))
        val items = listOf(
            Triple("hand", R.drawable.ic_pan_tool, "이동"),
            Triple("pen", R.drawable.ic_stylus, "펜"),
            Triple("hl", R.drawable.ic_ink_highlighter, "형광펜"),
            Triple("erase", R.drawable.ic_ink_eraser, "지우개"),
            Triple("memo", R.drawable.ic_sticky_note_2, "메모"),
        )
        for ((k, res, label) in items) {
            val b = toolBtn(res, label) { onToolTap(k) }
            b.setOnLongClickListener { if (k in listOf("pen", "hl", "erase")) { setTool(k); showToolOptions(k) }; true }
            toolBtns[k] = b
            addView(b, LinearLayout.LayoutParams(dpi(60f), -2).apply { bottomMargin = dpi(2f) })
        }
        addView(View(context).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(dpi(36f), 1).apply { setMargins(0, dpi(6f), 0, dpi(6f)) })
        undoBtn = toolBtn(R.drawable.ic_undo, "취소") { view.undo() }
        redoBtn = toolBtn(R.drawable.ic_redo, "다시") { view.redo() }
        addView(undoBtn, LinearLayout.LayoutParams(dpi(60f), -2))
        addView(redoBtn, LinearLayout.LayoutParams(dpi(60f), -2))
    }

    private fun paletteRight() = getSharedPreferences("tools", MODE_PRIVATE).getBoolean("paletteRight", false)

    private fun paletteParams() = FrameLayout.LayoutParams(-2, -2,
        (if (paletteRight()) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL).apply {
        setMargins(dpi(10f), 0, dpi(10f), 0)
    }

    /** 고른 도구를 다시 누르면 색·굵기 창, 다른 도구면 그 도구로 바꾼다 */
    private fun onToolTap(k: String) {
        val cur = paletteKeyOf(view.tool)
        if (k == cur && k in listOf("pen", "hl", "erase")) { showToolOptions(k); return }
        setTool(k)
    }

    private fun paletteKeyOf(t: String) = when (t) { "cut", "eraser" -> "erase"; else -> t }

    private fun setTool(k: String) {
        toolPopup?.dismiss()
        if (k == "memo") {
            if (view.tool != "memo") prevTool = view.tool
            view.tool = k
            applyTool()
            if (k == "memo") toast("메모를 붙일 곳을 누르세요")
            return
        }
        val prefs = getSharedPreferences("tools", MODE_PRIVATE)
        val t = if (k == "erase") prefs.getString("eraserType", "cut") ?: "cut" else k
        view.tool = t
        prefs.edit().putString("tool", t).apply()
        applyTool()
    }

    /** 고른 도구에 맞춰 도구판 모양과 펜 색·굵기를 맞춘다 */
    private fun applyTool() {
        val t = view.tool
        val sel = paletteKeyOf(t)
        for ((k, b) in toolBtns) {
            val on = k == sel
            // 펜·형광펜 아이콘은 지금 고른 색으로 칠해 둔다(무슨 색인지 한눈에)
            val tint = when (k) {
                "pen" -> Color.parseColor(penColors[penColor])
                "hl" -> darker(Color.parseColor(hlColors[hlColor]))
                else -> if (on) ACCENT else INK
            }
            b.compoundDrawablesRelative[1]?.setTint(tint)
            b.background = rounded(if (on) SELECTED else Color.TRANSPARENT, dp(14f), if (on) dpi(2f) else 0, if (on) ACCENT else Color.TRANSPARENT)
            b.setTextColor(if (on) ACCENT else INK)
            b.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        when (t) {
            "pen" -> { view.toolColor = Color.parseColor(penColors[penColor]); view.toolWidth = penWidths[penW] }
            "hl" -> { view.toolColor = Color.parseColor(hlColors[hlColor]); view.toolWidth = hlWidths[hlW] }
            "eraser", "cut" -> view.toolWidth = eraserWidths[erW]
        }
    }

    private fun darker(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv)
        hsv[2] *= 0.8f; hsv[1] = minOf(1f, hsv[1] * 1.1f)
        return Color.HSVToColor(hsv)
    }

    /** 도구 옆에 뜨는 작은 설정 창: 펜·형광펜은 색과 굵기, 지우개는 방식과 크기 */
    private fun showToolOptions(k: String) {
        toolPopup?.dismiss()
        val anchor = toolBtns[k] ?: return
        val prefs = getSharedPreferences("tools", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, dp(16f), 1, LINE)
            elevation = dp(8f)
            setPadding(dpi(14f), dpi(12f), dpi(14f), dpi(12f))
        }
        fun title(s: String) = TextView(this).apply {
            text = s; textSize = 13f; setTextColor(MUTED); setPadding(dpi(2f), 0, 0, dpi(6f))
        }
        lateinit var refresh: () -> Unit
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(content)
        refresh = {
            content.removeAllViews()
            if (k == "pen" || k == "hl") {
                val colors = if (k == "pen") penColors else hlColors
                val selC = if (k == "pen") penColor else hlColor
                content.addView(title("색"))
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                colors.forEachIndexed { i, c ->
                    row.addView(View(this).apply {
                        contentDescription = "색 ${i + 1}"
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL; setColor(Color.parseColor(c))
                            setStroke(dpi(if (i == selC) 3f else 1f), if (i == selC) ACCENT else Color.parseColor("#c9c5bd"))
                        }
                        setOnClickListener {
                            if (k == "pen") { penColor = i; prefs.edit().putInt("penColor", i).apply() }
                            else { hlColor = i; prefs.edit().putInt("hlColor", i).apply() }
                            applyTool(); refresh()
                        }
                    }, LinearLayout.LayoutParams(dpi(40f), dpi(40f)).apply { setMargins(dpi(4f), 0, dpi(4f), 0) })
                }
                content.addView(row)
                content.addView(title("굵기").apply { setPadding(dpi(2f), dpi(12f), 0, dpi(6f)) })
                val widths = if (k == "pen") penWidths else hlWidths
                val selW = if (k == "pen") penW else hlW
                content.addView(widthRow(widths.size, selW, Color.parseColor(colors[selC]), if (k == "pen") listOf(2f, 4f, 7f) else listOf(8f, 12f, 17f)) { i ->
                    if (k == "pen") { penW = i; prefs.edit().putInt("penW", i).apply() } else { hlW = i; prefs.edit().putInt("hlW", i).apply() }
                    applyTool(); refresh()
                })
            } else {
                content.addView(title("지우는 방식"))
                val type = prefs.getString("eraserType", "cut") ?: "cut"
                val row = LinearLayout(this)
                for ((v, label) in listOf("cut" to "닿은 부분만", "eraser" to "획 전체")) {
                    row.addView(TextView(this).apply {
                        text = label; textSize = 15f; gravity = Gravity.CENTER
                        val on = v == type
                        setTextColor(if (on) ACCENT else INK)
                        setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
                        background = rounded(if (on) SELECTED else Color.parseColor("#f4f2ee"), dp(10f), if (on) dpi(2f) else 0, ACCENT)
                        setPadding(dpi(14f), dpi(10f), dpi(14f), dpi(10f))
                        setOnClickListener {
                            prefs.edit().putString("eraserType", v).putString("tool", v).apply()
                            view.tool = v; applyTool(); refresh()
                        }
                    }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(6f) })
                }
                content.addView(row)
                content.addView(title("크기").apply { setPadding(dpi(2f), dpi(12f), 0, dpi(6f)) })
                content.addView(widthRow(eraserWidths.size, erW, Color.parseColor("#9a968e"), listOf(6f, 11f, 18f), dots = true) { i ->
                    erW = i; prefs.edit().putInt("erW", i).apply(); applyTool(); refresh()
                })
            }
        }
        refresh()
        val pop = android.widget.PopupWindow(box, -2, -2, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            elevation = dp(8f)
        }
        toolPopup = pop
        // 도구판 바로 옆(화면 안쪽)으로 띄운다
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val y = (loc[1] + anchor.height / 2 - box.measuredHeight / 2).coerceAtLeast(dpi(8f))
        val x = if (paletteRight()) loc[0] - box.measuredWidth - dpi(12f) else loc[0] + anchor.width + dpi(16f)
        pop.showAtLocation(frame, Gravity.NO_GRAVITY, x, y)
    }

    /** 굵기 고르기: 실제 굵기만큼의 선(또는 점) 세 개 */
    private fun widthRow(n: Int, sel: Int, color: Int, px: List<Float>, dots: Boolean = false, pick: (Int) -> Unit): View {
        val labels = listOf("가늘게", "보통", "굵게")
        val row = LinearLayout(this)
        for (i in 0 until n) {
            val on = i == sel
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = rounded(if (on) SELECTED else Color.parseColor("#f4f2ee"), dp(10f), if (on) dpi(2f) else 0, ACCENT)
                setPadding(0, dpi(8f), 0, dpi(6f))
                contentDescription = labels.getOrElse(i) { "$i" }
                setOnClickListener { pick(i) }
            }
            val sample = object : View(this) {
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color; strokeCap = android.graphics.Paint.Cap.ROUND; strokeWidth = dp(px[i])
                }
                override fun onDraw(c: android.graphics.Canvas) {
                    if (dots) c.drawCircle(width / 2f, height / 2f, dp(px[i]) / 2 + dp(2f), p)
                    else c.drawLine(dp(10f), height / 2f, width - dp(10f), height / 2f, p)
                }
            }
            cell.addView(sample, LinearLayout.LayoutParams(dpi(64f), dpi(24f)))
            cell.addView(TextView(this).apply {
                text = labels.getOrElse(i) { "" }; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(if (on) ACCENT else MUTED)
            })
            row.addView(cell, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(6f) })
        }
        return row
    }

    /** 자주 쓰지 않는 일은 더보기 메뉴로 */
    private fun moreMenu() {
        if (!loaded) return
        val right = paletteRight()
        choose("더보기", listOf(
            "clear" to "이 쪽 필기 모두 지우기",
            "side" to if (right) "도구판을 왼쪽으로 옮기기" else "도구판을 오른쪽으로 옮기기 (왼손잡이)",
        )) { k ->
            when (k) {
                "clear" -> confirm("${view.page + 1}쪽의 필기를 모두 지웁니다. (‘취소’로 되돌릴 수 있습니다)", "지우기") { view.clearPage() }
                "side" -> {
                    getSharedPreferences("tools", MODE_PRIVATE).edit().putBoolean("paletteRight", !right).apply()
                    palette.layoutParams = paletteParams()
                }
            }
        }
    }

    private fun turn(d: Int) {
        if (!loaded) return
        view.goToPage((view.page + d).coerceIn(0, doc.pages - 1))
    }

    /** 음량 버튼으로도 쪽을 넘긴다 (위 = 이전, 아래 = 다음) */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (loaded && keyCode == android.view.KeyEvent.KEYCODE_F && event.isCtrlPressed) { openSearch(); return true }
        if (loaded && slideOn) when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_PAGE_UP -> { slideGo(slidePage - 1); return true }
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_PAGE_DOWN -> { slideGo(slidePage + 1); return true }
        }
        if (loaded) when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_PAGE_UP -> { turn(-1); return true }
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_PAGE_DOWN -> { turn(1); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun askPage() {
        if (!loaded) return
        askText("몇 쪽으로 갈까요? (1~${doc.pages})", "${view.page + 1}", ok = "이동", number = true) { s ->
            s.toIntOrNull()?.let { view.goToPage((it - 1).coerceIn(0, doc.pages - 1)) }
        }
    }

    // ---------------- PDF 내보내기 ----------------
    private fun exportMenu() {
        if (!loaded) return
        val inked = view.ink.pages.filter { it.value.isNotEmpty() }.keys.sorted()
        val items = mutableListOf("all:share" to "전체 쪽 → 보내기 (카카오톡 등)", "all:save" to "전체 쪽 → 파일로 저장")
        if (inked.isNotEmpty() && inked.size < doc.pages) {
            items += "ink:share" to "필기한 쪽만(${inked.size}쪽) → 보내기"
            items += "ink:save" to "필기한 쪽만(${inked.size}쪽) → 파일로 저장"
        }
        choose("필기를 합친 PDF 만들기", items) { k ->
            val inkOnly = k.startsWith("ink")
            exportPdf(if (inkOnly) inked else (0 until doc.pages).toList(), inkOnly, k.endsWith("share"))
        }
    }

    private fun exportPdf(pages: List<Int>, inkOnly: Boolean, share: Boolean) {
        save()
        // 필기는 화면 스레드에서만 바뀌므로 지금 상태를 글로 떠서 작업 스레드에 넘긴다
        val inkJson = view.ink.toJson().toString()
        val exJson = view.extras.toJson().toString()
        val name = PdfExport.fileName(doc.name, inkOnly)
        val type = doc.type; val src = store.sourceFile(doc.id); val pw = docPassword
        busy.show("PDF 만드는 중…")
        Thread {
            val r = runCatching {
                val dir = PdfExport.dir(this)
                dir.listFiles()?.forEach { it.delete() } // 지난번에 만든 파일 정리
                val out = java.io.File(dir, name)
                val rd = Renderers.open(this, type, src, pw)
                try {
                    PdfExport.write(rd, InkBook.fromJson(JSONObject(inkJson)), Extras.fromJson(JSONObject(exJson)), pages, out) { n, total ->
                        main.post { busy.show("PDF 만드는 중… $n / $total 쪽") }
                    }
                } finally { rd.close() }
                out
            }
            main.post {
                busy.hide()
                r.onFailure { toast("PDF를 만들지 못했습니다: ${it.message}") }
                r.onSuccess { f ->
                    exported = f
                    if (share) sharePdf(f) else {
                        startActivityForResult(
                            android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                .setType("application/pdf").putExtra(android.content.Intent.EXTRA_TITLE, f.name),
                            REQ_SAVE_PDF
                        )
                    }
                }
            }
        }.start()
    }

    private fun sharePdf(f: java.io.File) {
        val uri = ShareProvider.uriFor(f)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .putExtra(android.content.Intent.EXTRA_SUBJECT, f.name)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(f.name, uri)
        val chooser = android.content.Intent.createChooser(send, "PDF 보내기")
            .putExtra(android.content.Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(this, LibraryActivity::class.java)))
        startActivity(chooser)
    }

    @Deprecated("framework")
    override fun onActivityResult(req: Int, res: Int, data: android.content.Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ_SAVE_PDF || res != RESULT_OK) return
        val uri = data?.data ?: return
        val f = exported ?: return
        Io.pool.execute {
            val r = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }
            main.post { toast(if (r.isSuccess) "PDF를 저장했습니다" else "저장 실패: ${r.exceptionOrNull()?.message}") }
        }
    }

    // ---------------- 열기 ----------------
    private fun open(password: String?) {
        status.visible(true); status.text = "문서를 여는 중…"
        val id = doc.id
        Io.pool.execute {
            val r = runCatching {
                val rd = Renderers.open(this, doc.type, store.sourceFile(id), password)
                val book = InkBook.fromJson(store.readInk(id))
                extrasLoaded = Extras.fromJson(store.readExtras(id))
                rd to book
            }
            main.post {
                if (closed) { r.getOrNull()?.first?.close(); return@post }
                r.onSuccess { (rd, book) ->
                    docPassword = password
                    status.visible(false)
                    view.load(rd, book, extrasLoaded ?: Extras(), doc.lastPage.coerceIn(0, maxOf(0, rd.pageCount - 1)), doc.zoom)
                    loaded = true
                    if (view.cuesMigrated) extrasChanged()
                    view.showCues = false // 큐 기능은 뺐다(저장된 큐 자료는 그대로 둔다)
                    refreshCheck()
                    doc.pages = rd.pageCount
                    Io.pool.execute { store.patchDoc(id) { it.pages = rd.pageCount; it.openedAt = System.currentTimeMillis() } }
                }.onFailure { e ->
                    val msg = e.message ?: ""
                    if (msg.contains("암호") || msg.contains("password", true) || msg.contains("encrypt", true)) {
                        status.text = "암호가 걸린 문서입니다"
                        askText(if (password == null) "문서 암호" else "암호가 맞지 않습니다. 다시 입력", password = true, ok = "열기") { open(it) }
                    } else {
                        status.text = "문서를 열지 못했습니다\n\n$msg"
                    }
                }
            }
        }
    }

    // ---------------- 저장 ----------------
    private val saveTask = Runnable { save() }

    private fun scheduleSave(delay: Long) {
        main.removeCallbacks(saveTask)
        main.postDelayed(saveTask, delay)
    }

    /** 필기·보던 쪽을 저장한다. 필기 직렬화는 화면 스레드에서, 쓰기는 작업 스레드에서 */
    private fun save() {
        main.removeCallbacks(saveTask)
        if (!loaded) return
        val id = doc.id
        val page = view.page; val zoom = view.zoom
        val inkJson: JSONObject? = if (inkDirty) view.ink.toJson() else null
        val exJson: JSONObject? = if (extrasDirty) view.extras.toJson() else null
        val checkedN = view.extras.checked.size
        extrasDirty = false
        val inkPages = view.ink.inkPageCount()
        inkDirty = false; viewDirty = false
        Io.pool.execute {
            if (inkJson != null) store.writeInk(id, inkJson)
            if (exJson != null) store.writeExtras(id, exJson)
            store.patchDoc(id) {
                it.lastPage = page; it.zoom = zoom; it.checked = checkedN
                if (inkJson != null) { it.inkPages = inkPages; it.inkedAt = System.currentTimeMillis() }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    override fun onDestroy() {
        closed = true
        main.removeCallbacksAndMessages(null)
        if (::view.isInitialized) view.release()
        for (b in thumbs.values) b.recycle()
        thumbs.clear()
        super.onDestroy()
    }

    override fun finish() {
        save()
        super.finish()
        overridePendingTransition(0, 0)
    }

    // ---------------- 메모 ----------------
    private fun extrasChanged() {
        extrasDirty = true
        view.invalidate()
        scheduleSave(800)
    }

    override fun onExtrasChanged() = extrasChanged()

    override fun onPlace(tool: String, page: Int, x: Float, y: Float) {
        // 한 번 붙이면 원래 도구로 돌아간다(실수로 계속 붙지 않게)
        view.tool = prevTool; applyTool()
        if (tool == "memo") {
            val last = getSharedPreferences("tools", MODE_PRIVATE).getFloat("memoPt", Memo.DEFAULT_PT)
            askMemo("메모", "", last) { text, pt ->
                val m = view.extras.newMemo(page, x, y, text)
                m.pt = pt
                keepMemoOnPage(m)
                getSharedPreferences("tools", MODE_PRIVATE).edit().putFloat("memoPt", pt).apply()
                extrasChanged()
            }
        }
    }

    override fun onMemoTap(m: Memo, fold: Boolean) {
        if (fold) { m.collapsed = !m.collapsed; extrasChanged(); return }
        choose("메모", listOf("edit" to "고치기", "fold" to "접어 두기", "del" to "삭제")) { k ->
            when (k) {
                "edit" -> askMemo("메모 고치기", m.text, m.pt) { t, pt ->
                    m.text = t; m.pt = pt; m.at = System.currentTimeMillis()
                    keepMemoOnPage(m)
                    extrasChanged()
                }
                "fold" -> { m.collapsed = true; extrasChanged() }
                "del" -> confirm("이 메모를 지울까요?", "삭제") { view.extras.memos.remove(m); extrasChanged() }
            }
        }
    }

    /** 글씨를 키워 메모가 넓어져도 쪽 오른쪽 밖으로 나가지 않게 */
    private fun keepMemoOnPage(m: Memo) {
        val pw = view.extrasPageW(m.page); val ph = view.extrasPageH(m.page)
        val w = ExtrasPainter().memoOuterWidth(m, ExtrasPainter.unit(pw, ph))
        m.x = m.x.coerceAtMost(pw - w).coerceAtLeast(0f)
    }

    /**
     * 여러 줄 메모 입력 창 + 글씨 크기(포인트).
     * 크기 조절은 입력 칸 위 한 줄에만 두고, 입력 칸 글씨가 고른 크기로 바로 바뀐다.
     */
    private fun askMemo(title: String, value: String, startPt: Float, onOk: (String, Float) -> Unit) {
        var pt = startPt.coerceIn(Memo.MIN_PT, Memo.MAX_PT)
        val input = android.widget.EditText(this).apply {
            setText(value); minLines = 3; maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "예: 내빈 2명 추가 — 호명 순서 맨 끝에"
            setSelection(text.length)
        }
        // PPT·한글 글꼴 크기 칸처럼: 숫자를 직접 치거나, ▾ 목록에서 고르거나, −/+ 로 한 칸씩
        val ptField = android.widget.EditText(this).apply {
            textSize = 16f; gravity = Gravity.CENTER; setTextColor(INK); setTypeface(typeface, Typeface.BOLD)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSelectAllOnFocus(true); isSingleLine = true
            background = rounded(Color.WHITE, dp(8f), dpi(1f), LINE)
            setPadding(dpi(4f), 0, dpi(4f), 0)
            contentDescription = "글씨 크기(포인트)"
        }
        val sizes = listOf(6f, 8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 32f, 36f, 40f)
        var typing = false
        fun fmt(v: Float) = if (v % 1f == 0f) v.toInt().toString() else "%.1f".format(v)
        fun apply(updateField: Boolean = true) {
            // 입력 칸은 17sp 를 10pt 로 보고 비례해서 보여 준다(너무 크면 칸이 넘치니 위아래를 묶어 둔다)
            input.textSize = (17f * pt / Memo.DEFAULT_PT).coerceIn(11f, 44f)
            if (updateField) { typing = true; ptField.setText(fmt(pt)); typing = false }
        }
        ptField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                if (typing) return
                val v = e?.toString()?.toFloatOrNull() ?: return
                if (v >= Memo.MIN_PT && v <= Memo.MAX_PT) { pt = v; apply(false) }
            }
        })
        fun commitField() {
            val v = ptField.text.toString().toFloatOrNull()
            pt = (v ?: pt).coerceIn(Memo.MIN_PT, Memo.MAX_PT); apply()
        }
        ptField.setOnEditorActionListener { _, _, _ -> commitField(); input.requestFocus(); true }
        ptField.setOnFocusChangeListener { _, f -> if (!f) commitField() }
        fun step(d: Float) {
            commitField()
            // 목록 크기 사이를 오가듯 한 칸씩(10→11→12→14…)
            pt = if (d > 0) sizes.firstOrNull { it > pt } ?: Memo.MAX_PT
                 else sizes.lastOrNull { it < pt } ?: Memo.MIN_PT
            apply()
        }
        fun stepBtn(label: String, d: Float) = TextView(this).apply {
            text = label; textSize = 20f; gravity = Gravity.CENTER; setTextColor(INK)
            background = rounded(Color.parseColor("#f4f2ee"), dp(10f))
            contentDescription = if (d > 0) "글씨 키우기" else "글씨 줄이기"
            setOnClickListener { step(d) }
        }
        val drop = TextView(this).apply {
            text = "pt ▾"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(MUTED)
            setPadding(dpi(6f), 0, dpi(8f), 0)
            contentDescription = "글씨 크기 목록"
            setOnClickListener { v ->
                val pm = android.widget.PopupMenu(this@ReaderActivity, v)
                sizes.forEachIndexed { i, z -> pm.menu.add(0, i, i, "${fmt(z)} pt") }
                pm.setOnMenuItemClickListener { pt = sizes[it.itemId]; apply(); true }
                pm.show()
            }
        }
        val sizeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply { text = "글씨 크기"; textSize = 14f; setTextColor(MUTED); setPadding(0, 0, dpi(10f), 0) })
            addView(stepBtn("−", -1f), LinearLayout.LayoutParams(dpi(44f), dpi(40f)))
            addView(ptField, LinearLayout.LayoutParams(dpi(60f), dpi(40f)).apply { leftMargin = dpi(6f) })
            addView(drop, LinearLayout.LayoutParams(-2, dpi(40f)))
            addView(stepBtn("+", 1f), LinearLayout.LayoutParams(dpi(44f), dpi(40f)))
        }
        apply()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(20f), dpi(8f), dpi(20f), 0)
            addView(sizeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(8f) })
            addView(input)
        }
        val d = android.app.AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("확인") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { onOk(it, pt) } }
            .setNegativeButton("취소", null).create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show(); input.requestFocus()
    }

    // ---------------- 쪽 확인 ----------------
    private fun toggleCheck() {
        if (!loaded) return
        val p = view.page
        if (!view.extras.checked.add(p)) view.extras.checked.remove(p)
        extrasChanged(); refreshCheck()
    }

    private fun refreshCheck() {
        if (!loaded || !::checkBtn.isInitialized) return
        val on = view.page in view.extras.checked
        checkBtn.text = if (on) "✓ 확인함" else "✓ 확인"
        checkBtn.setTextColor(if (on) Color.parseColor("#1d7a35") else Color.parseColor("#8a867e"))
        checkBtn.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        checkBtn.background = rounded(if (on) Color.parseColor("#e3f4e6") else Color.TRANSPARENT, dp(10f))
    }

    // ---------------- 진행 모드: 한 쪽을 화면 가득, 쪽 단위로 넘긴다 ----------------
    private var slideOn = false
    private var slidePage = 0
    private var slideBackZoom = 1f
    private val slideViews = ArrayList<View>()
    private lateinit var sPage: TextView
    private lateinit var sCheck: TextView
    private lateinit var sTool: TextView
    private lateinit var sListBtn: TextView
    // 진행 모드 쪽 목록(옆 패널)
    private var slideList: android.widget.ScrollView? = null
    private val slideRows = ArrayList<LinearLayout>()
    private val thumbs = HashMap<Int, android.graphics.Bitmap>()
    private var thumbLoading = false
    private var listOn: Boolean
        get() = getSharedPreferences("tools", MODE_PRIVATE).getBoolean("slideList", true)
        set(v) { getSharedPreferences("tools", MODE_PRIVATE).edit().putBoolean("slideList", v).apply() }

    /** 쪽 전체를 슬라이드 한 장으로(진행 모드 표시용, 저장하지 않는다) */
    private fun pageSlide(p: Int): Cue {
        val r = view.pageSizeOf(p)
        return Cue("page-$p", p, 0f, "", "${p + 1}쪽", x = 0f, w = r.width(), h = r.height())
    }

    private fun startSlide() {
        if (!loaded || slideOn || view.pageCount() == 0) return
        closeSearch()
        toolPopup?.dismiss()
        if (view.tool == "memo") { view.tool = prevTool; applyTool() }
        slideBackZoom = view.zoom
        slideOn = true
        slidePage = view.page
        topBar.visible(false); topLine.visible(false); dock.visible(false); palette.visible(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        view.tool = "hand"; applyTool()
        buildSlideUi()
        slideGo(slidePage)
    }

    private fun exitSlide() {
        if (!slideOn) return
        slideOn = false
        val p = slidePage
        view.slideCue = null
        removeSlideUi()
        for (b in thumbs.values) b.recycle()
        thumbs.clear()
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        topBar.visible(true); topLine.visible(true); dock.visible(true); palette.visible(true)
        view.tool = getSharedPreferences("tools", MODE_PRIVATE).getString("tool", "pen") ?: "pen"
        applyTool()
        view.post {
            view.setZoom(slideBackZoom)
            view.goToPage(p)
        }
    }

    private fun removeSlideUi() {
        // 옆 패널 때문에 frame 을 가로 줄로 옮겨 두었으면 제자리로
        if (frame.parent !== body) {
            (frame.parent as? android.view.ViewGroup)?.removeView(frame)
            body.addView(frame, 0, LinearLayout.LayoutParams(0, -1, 1f))
        }
        for (v in slideViews) (v.parent as? android.view.ViewGroup)?.removeView(v)
        slideViews.clear()
        slideList = null; slideRows.clear()
        body.orientation = LinearLayout.HORIZONTAL
        frame.layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
    }

    private fun slideBtn(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = if (primary) 19f else 17f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, if (primary) Typeface.BOLD else Typeface.NORMAL)
        background = rounded(if (primary) ACCENT else Color.parseColor("#33363d"), dp(12f))
        minHeight = dpi(56f); setPadding(dpi(16f), 0, dpi(16f), 0)
        setOnClickListener { onClick() }
    }

    /** 위: 끝내기 · 펜/이동, 아래: 이전 · 쪽 번호(눌러서 바로 가기) · 확인 · 다음 */
    private fun buildSlideUi() {
        removeSlideUi()
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xE61b1d22.toInt(), dp(14f))
            elevation = dp(4f)
            setPadding(dpi(4f), dpi(2f), dpi(4f), dpi(2f))
        }
        fun topBtn(label: String, onClick: () -> Unit) = iconBtn(label, onClick).apply { setTextColor(Color.WHITE) }
        top.addView(topBtn("✕ 끝내기") { exitSlide() })
        top.addView(topBtn("쪽 맞춤") { slideGo(slidePage) })
        sTool = topBtn("") {
            view.tool = if (view.tool == "pen") "hand" else "pen"
            applyTool(); refreshSlideTool()
        }
        top.addView(sTool)
        frame.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dpi(10f), dpi(10f), 0, 0) })
        slideViews += top

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#17191e"))
            setPadding(dpi(12f), dpi(10f), dpi(12f), dpi(10f))
        }
        sListBtn = slideBtn("☰ 쪽 목록", false) { listOn = !listOn; buildSlideUi(); slideGo(slidePage) }
        bar.addView(sListBtn, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        bar.addView(slideBtn("◀ 이전", false) { slideGo(slidePage - 1) }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        sPage = slideBtn("", false) { askSlidePage() }.apply {
            background = rounded(Color.parseColor("#2a3550"), dp(12f), 1, Color.parseColor("#4a6fbf"))
            contentDescription = "쪽 번호 눌러서 바로 가기"
        }
        bar.addView(sPage, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        sCheck = slideBtn("✓ 확인", false) {
            val p = slidePage
            if (!view.extras.checked.add(p)) view.extras.checked.remove(p)
            extrasChanged(); refreshSlide()
        }
        bar.addView(sCheck, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        bar.addView(slideBtn("다음 ▶", true) { slideGo(slidePage + 1) }, LinearLayout.LayoutParams(0, -2, 1f))

        body.orientation = LinearLayout.VERTICAL
        if (listOn) {
            // [문서 | 쪽 목록] 을 한 줄로, 그 아래 막대
            val row = LinearLayout(this)
            body.removeView(frame)
            row.addView(frame, LinearLayout.LayoutParams(0, -1, 1f))
            row.addView(buildSlideList(), LinearLayout.LayoutParams(dpi(if (isPortrait()) 112f else 150f), -1))
            body.addView(row, 0, LinearLayout.LayoutParams(-1, 0, 1f))
            slideViews += row
        } else {
            frame.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        body.addView(bar, LinearLayout.LayoutParams(-1, -2))
        slideViews += bar
        refreshSlideTool()
    }

    private fun refreshSlideTool() {
        if (!slideOn) return
        sTool.text = if (view.tool == "pen") "✏️ 펜 켜짐" else "✋ 이동"
        sTool.background = rounded(if (view.tool == "pen") ACCENT else Color.TRANSPARENT, dp(10f))
    }

    private fun slideGo(p: Int) {
        val n = view.pageCount()
        if (n == 0) return
        if (p >= n) { toast("마지막 쪽입니다"); return }
        if (p < 0) { toast("첫 쪽입니다"); return }
        slidePage = p
        view.showRegion(pageSlide(p), 6 * dp(1f))
        refreshSlide()
    }

    private fun askSlidePage() {
        askText("몇 쪽으로 갈까요? (1~${view.pageCount()})", "${slidePage + 1}", ok = "이동", number = true) { s ->
            val p = s.trim().toIntOrNull()
            if (p == null || p !in 1..view.pageCount()) toast("1~${view.pageCount()} 사이 숫자를 넣어 주세요")
            else slideGo(p - 1)
        }
    }

    private fun refreshSlide() {
        if (!slideOn) return
        sPage.text = "${slidePage + 1} / ${view.pageCount()}쪽"
        val on = slidePage in view.extras.checked
        sCheck.text = if (on) "✓ 확인함" else "✓ 확인"
        sCheck.setTextColor(if (on) Color.WHITE else Color.parseColor("#c9ccd2"))
        sCheck.background = rounded(if (on) Color.parseColor("#1d9a45") else Color.parseColor("#33363d"), dp(12f))
        sListBtn.background = rounded(if (listOn) Color.parseColor("#2a3550") else Color.parseColor("#33363d"), dp(12f))
        refreshSlideList()
    }

    private fun isPortrait() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT

    /** 옆 패널: 모든 쪽을 작은 그림으로. 누르면 그 쪽으로 바로 */
    private fun buildSlideList(): View {
        val n = view.pageCount()
        val thumbW = dpi(if (isPortrait()) 88f else 122f)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
        }
        slideRows.clear()
        for (p in 0 until n) {
            val sz = view.pageSizeOf(p)
            val h = (thumbW * sz.height() / sz.width().coerceAtLeast(1f)).toInt()
            val img = android.widget.ImageView(this).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_XY
                setBackgroundColor(Color.WHITE)
                thumbs[p]?.let { setImageBitmap(it) }
            }
            val label = TextView(this).apply {
                textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#c9ccd2"))
            }
            val rowV = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dpi(4f), dpi(4f), dpi(4f), dpi(2f))
                contentDescription = "${p + 1}쪽으로 가기"
                addView(img, LinearLayout.LayoutParams(thumbW, h))
                addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(2f) })
                setOnClickListener { slideGo(p) }
                tag = p
            }
            col.addView(rowV, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(6f) })
            slideRows += rowV
        }
        val sv = android.widget.ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#22252b"))
            isVerticalScrollBarEnabled = true
            addView(col)
        }
        slideList = sv
        loadNextThumb()
        return sv
    }

    private fun refreshSlideList() {
        val sv = slideList ?: return
        for ((p, r) in slideRows.withIndex()) {
            val cur = p == slidePage
            val done = p in view.extras.checked
            r.background = rounded(if (cur) ACCENT else Color.TRANSPARENT, dp(10f))
            (r.getChildAt(1) as TextView).apply {
                text = if (done) "${p + 1}쪽 ✓" else "${p + 1}쪽"
                setTextColor(when { cur -> Color.WHITE; done -> Color.parseColor("#6fd58e"); else -> Color.parseColor("#c9ccd2") })
                setTypeface(null, if (cur) Typeface.BOLD else Typeface.NORMAL)
            }
            (r.getChildAt(0) as android.widget.ImageView).alpha = if (done && !cur) 0.55f else 1f
        }
        // 지금 쪽이 보이도록(가운데쯤)
        sv.post {
            val r = slideRows.getOrNull(slidePage) ?: return@post
            val top = r.top; val bottom = r.bottom
            if (top < sv.scrollY || bottom > sv.scrollY + sv.height)
                sv.smoothScrollTo(0, (top - (sv.height - r.height) / 2).coerceAtLeast(0))
        }
    }

    /** 작은 그림을 하나씩 차례로(지금 쪽 가까운 것부터) */
    private fun loadNextThumb() {
        if (thumbLoading || !slideOn || slideList == null) return
        val n = view.pageCount()
        val p = (0 until n).sortedBy { kotlin.math.abs(it - slidePage) }.firstOrNull { it !in thumbs } ?: return
        thumbLoading = true
        val w = dpi(if (isPortrait()) 88f else 122f).coerceAtMost(240)
        view.thumb(p, w) { b ->
            thumbLoading = false
            if (b == null) return@thumb
            if (!slideOn) { b.recycle(); return@thumb }
            thumbs[p] = b
            (slideRows.getOrNull(p)?.getChildAt(0) as? android.widget.ImageView)?.setImageBitmap(b)
            loadNextThumb()
        }
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (slideOn) { buildSlideUi(); refreshSlide() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            slideOn -> exitSlide()
            ::searchBar.isInitialized && searchBar.isShown -> closeSearch()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ---------------- 글자 찾기 ----------------
    private lateinit var searchBar: View
    private lateinit var searchInput: android.widget.EditText
    private lateinit var searchCount: TextView
    private var searchQuery = ""
    private val searchTask = Runnable { runSearch(false) }

    private fun buildSearchBar(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(0xF7FFFFFF.toInt(), dp(14f), 1, Color.parseColor("#d6d2ca"))
        elevation = dp(5f)
        setPadding(dpi(12f), dpi(2f), dpi(4f), dpi(2f))
        addView(TextView(context).apply { text = "🔍"; textSize = 16f })
        searchInput = android.widget.EditText(context).apply {
            hint = "문서에서 찾기"; setSingleLine(); textSize = 17f
            background = null
            setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ ->
                main.removeCallbacks(searchTask)
                if (text.toString().trim() == searchQuery && view.searchHits.isNotEmpty()) searchStep(1) else runSearch(true)
                hideKeyboard()
                true
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    main.removeCallbacks(searchTask)
                    main.postDelayed(searchTask, 350) // 다 칠 때까지 잠깐 기다렸다가 찾는다
                }
            })
        }
        addView(searchInput, LinearLayout.LayoutParams(dpi(240f), -2))
        searchCount = TextView(context).apply {
            textSize = 14f; setTextColor(Color.parseColor("#77736b")); gravity = Gravity.CENTER
            minWidth = dpi(64f); setPadding(dpi(6f), 0, dpi(6f), 0)
            setOnClickListener { searchList() }
        }
        addView(searchCount)
        addView(iconBtn("▲") { searchStep(-1) })
        addView(iconBtn("▼") { searchStep(1) })
        addView(iconBtn("결과 목록") { searchList() })
        addView(iconBtn("✕") { closeSearch() })
    }

    private fun openSearch() {
        if (!loaded) return
        searchBar.visible(true)
        searchInput.requestFocus()
        searchInput.selectAll()
        val im = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        searchInput.post { im.showSoftInput(searchInput, 0) }
        // 글자 위치는 미리 읽어 둔다(첫 검색이 빠르게)
        view.withTextIndex { idx -> if (idx == null) searchCount.text = "지원 안 함" }
    }

    private fun closeSearch() {
        if (!::searchBar.isInitialized || !searchBar.isShown) return
        main.removeCallbacks(searchTask)
        hideKeyboard()
        searchBar.visible(false)
        searchQuery = ""
        view.setSearch(emptyList(), -1)
    }

    private fun hideKeyboard() {
        val im = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        im.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    /** 입력한 글자로 모든 쪽을 찾고, 지금 보는 쪽부터 가장 가까운 곳으로 간다 */
    private fun runSearch(fromEnter: Boolean) {
        if (!loaded) return
        val q = searchInput.text.toString().trim()
        searchQuery = q
        if (q.isEmpty()) { searchCount.text = ""; view.setSearch(emptyList(), -1); return }
        searchCount.text = "찾는 중…"
        view.withTextIndex { idx ->
            if (searchQuery != q) return@withTextIndex // 그 사이 글자가 바뀌었다
            if (idx == null) {
                searchCount.text = "지원 안 함"
                toast("PDF 문서는 아직 글자 찾기를 지원하지 않습니다 (한글 문서만 됩니다)")
                return@withTextIndex
            }
            val hits = idx.flatMapIndexed { p, runs -> TextSearch.find(p, runs, q) }
            if (hits.isEmpty()) {
                view.setSearch(emptyList(), -1)
                searchCount.text = "없음"
                searchCount.setTextColor(Color.parseColor("#d93025"))
                if (fromEnter) toast("‘$q’을(를) 찾지 못했습니다")
                return@withTextIndex
            }
            searchCount.setTextColor(Color.parseColor("#77736b"))
            val start = hits.indexOfFirst { it.page >= view.page }.let { if (it < 0) 0 else it }
            view.setSearch(hits, start)
            view.showHit(start)
            refreshSearchCount()
        }
    }

    private fun refreshSearchCount() {
        val n = view.searchHits.size
        searchCount.text = if (n == 0) "" else "${view.searchCur + 1} / $n"
    }

    private fun searchStep(d: Int) {
        val n = view.searchHits.size
        if (n == 0) { runSearch(true); return }
        val k = ((view.searchCur + d) % n + n) % n
        view.showHit(k)
        refreshSearchCount()
    }

    /** 찾은 곳을 쪽·앞뒤 글자와 함께 목록으로 보여 주고 고르면 그리로 간다 */
    private fun searchList() {
        val hits = view.searchHits
        if (hits.isEmpty()) return
        hideKeyboard()
        choose("‘$searchQuery’ ${hits.size}곳", hits.mapIndexed { k, h ->
            "$k" to ((if (k == view.searchCur) "▶ " else "") + "${h.page + 1}쪽 · ${h.snippet}")
        }) { k -> view.showHit(k.toInt()); refreshSearchCount() }
    }

    // ---------------- DocView 알림 ----------------
    override fun onPageChanged(page: Int, count: Int) {
        pageLabel.text = "${page + 1} / $count"
        refreshCheck()
        viewDirty = true
        scheduleSave(2000)
    }

    override fun onInkChanged() {
        inkDirty = true
        scheduleSave(800)
    }

    override fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean) {
        undoBtn.alpha = if (canUndo) 1f else 0.35f
        redoBtn.alpha = if (canRedo) 1f else 0.35f
    }

    override fun onViewChanged() {
        viewDirty = true
        scheduleSave(2000)
    }

    override fun onHint(msg: String) = toast(msg)

    override fun onRenderError(msg: String) {
        toast("쪽을 그리지 못했습니다: $msg")
    }
}
