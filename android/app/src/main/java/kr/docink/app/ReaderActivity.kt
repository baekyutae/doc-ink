package kr.docink.app

import android.app.Activity
import android.graphics.Color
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
    private lateinit var colorRow: LinearLayout
    private lateinit var widthRow: LinearLayout

    private var loaded = false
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
    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(4f), dpi(4f), dpi(8f), dpi(4f))
        }
        bar.addView(iconBtn("‹ 목록") { finish() })
        bar.addView(TextView(this).apply {
            text = doc.name; textSize = 15f; setTextColor(Color.parseColor("#3a3833"))
            setSingleLine(); ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dpi(6f), 0, dpi(10f), 0)
        }, LinearLayout.LayoutParams(dpi(170f), -2))

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        for ((k, label) in listOf("hand" to "이동", "pen" to "펜", "hl" to "형광펜", "cut" to "지우개", "eraser" to "획 지우개")) {
            val t = iconBtn(label) { setTool(k) }
            toolBtns[k] = t
            tools.addView(t)
        }
        tools.addView(divider())
        colorRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tools.addView(colorRow)
        widthRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tools.addView(widthRow)
        tools.addView(divider())
        undoBtn = iconBtn("↶ 취소") { view.undo() }
        redoBtn = iconBtn("↷ 다시") { view.redo() }
        tools.addView(undoBtn); tools.addView(redoBtn)
        tools.addView(iconBtn("쪽 지우기") {
            confirm("${view.page + 1}쪽의 필기를 모두 지웁니다. (‘취소’로 되돌릴 수 있습니다)", "지우기") { view.clearPage() }
        })
        tools.addView(divider())
        tools.addView(iconBtn("PDF 내보내기") { exportMenu() }.apply { setTextColor(ACCENT) })
        bar.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true
            addView(tools)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        root.addView(View(this).apply { setBackgroundColor(Color.parseColor("#e3e0da")) }, LinearLayout.LayoutParams(-1, 1))

        val frame = FrameLayout(this)
        view = DocView(this).also { it.listener = this }
        frame.addView(view, FrameLayout.LayoutParams(-1, -1))

        status = TextView(this).apply {
            textSize = 17f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#3a3833"))
            text = "문서를 여는 중…"
        }
        frame.addView(status, FrameLayout.LayoutParams(-1, -1))

        // 아래 오른쪽: 쪽 표시 + 확대
        val dock = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xEEFFFFFF.toInt(), dp(22f), 1, Color.parseColor("#d6d2ca"))
            setPadding(dpi(4f), dpi(2f), dpi(4f), dpi(2f))
            elevation = dp(3f)
        }
        dock.addView(iconBtn("◀ 이전") { turn(-1) })
        // 쪽 번호를 누르면 원하는 쪽으로 이동
        pageLabel = iconBtn("") { askPage() }.apply {
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(Color.parseColor("#f1efea"), dp(10f))
        }
        dock.addView(pageLabel)
        dock.addView(iconBtn("다음 ▶") { turn(1) })
        dock.addView(divider())
        dock.addView(iconBtn("－") { view.setZoom(view.zoom / 1.25f) })
        dock.addView(iconBtn("맞춤") { view.setZoom(1f) })
        dock.addView(iconBtn("＋") { view.setZoom(view.zoom * 1.25f) })
        frame.addView(dock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dpi(14f), dpi(14f)) })

        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun iconBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#1b1b1b"))
        minWidth = dpi(44f); minHeight = dpi(44f)
        setPadding(dpi(10f), 0, dpi(10f), 0)
        background = rounded(Color.TRANSPARENT, dp(10f))
        setOnClickListener { onClick() }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.parseColor("#e3e0da"))
        layoutParams = LinearLayout.LayoutParams(1, dpi(26f)).apply { setMargins(dpi(6f), 0, dpi(6f), 0) }
    }

    private fun setTool(k: String) {
        view.tool = k
        getSharedPreferences("tools", MODE_PRIVATE).edit().putString("tool", k).apply()
        applyTool()
    }

    /** 고른 도구에 맞춰 버튼 모양·색·굵기 줄을 다시 만든다 */
    private fun applyTool() {
        val t = view.tool
        for ((k, b) in toolBtns) {
            val on = k == t
            b.background = rounded(if (on) Color.parseColor("#e6eefc") else Color.TRANSPARENT, dp(10f))
            b.setTextColor(if (on) ACCENT else Color.parseColor("#1b1b1b"))
            b.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        colorRow.removeAllViews(); widthRow.removeAllViews()
        val prefs = getSharedPreferences("tools", MODE_PRIVATE).edit()
        when (t) {
            "pen", "hl" -> {
                val colors = if (t == "pen") penColors else hlColors
                val sel = if (t == "pen") penColor else hlColor
                colors.forEachIndexed { i, c ->
                    colorRow.addView(View(this).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL; setColor(Color.parseColor(c))
                            setStroke(dpi(if (i == sel) 3f else 1f), if (i == sel) ACCENT else Color.parseColor("#c9c5bd"))
                        }
                        setOnClickListener {
                            if (t == "pen") { penColor = i; prefs.putInt("penColor", i) } else { hlColor = i; prefs.putInt("hlColor", i) }
                            prefs.apply(); applyTool()
                        }
                    }, LinearLayout.LayoutParams(dpi(30f), dpi(30f)).apply { setMargins(dpi(5f), 0, dpi(5f), 0) })
                }
                view.toolColor = Color.parseColor(colors[sel])
                widths(if (t == "pen") penWidths else hlWidths, if (t == "pen") penW else hlW) { i ->
                    if (t == "pen") { penW = i; prefs.putInt("penW", i) } else { hlW = i; prefs.putInt("hlW", i) }
                    prefs.apply()
                }
                view.toolWidth = if (t == "pen") penWidths[penW] else hlWidths[hlW]
            }
            "eraser", "cut" -> {
                widths(eraserWidths, erW) { i -> erW = i; prefs.putInt("erW", i).apply() }
                view.toolWidth = eraserWidths[erW]
            }
        }
        colorRow.visible(colorRow.childCount > 0)
        widthRow.visible(widthRow.childCount > 0)
    }

    private fun widths(list: List<Float>, sel: Int, pick: (Int) -> Unit) {
        val labels = listOf("가늘게", "보통", "굵게")
        list.indices.forEach { i ->
            widthRow.addView(TextView(this).apply {
                text = labels[i]; textSize = 14f; gravity = Gravity.CENTER
                minHeight = dpi(40f); setPadding(dpi(9f), 0, dpi(9f), 0)
                setTextColor(if (i == sel) ACCENT else Color.parseColor("#55524c"))
                background = rounded(if (i == sel) Color.parseColor("#e6eefc") else Color.TRANSPARENT, dp(10f))
                setOnClickListener { pick(i); applyTool() }
            })
        }
    }

    private fun turn(d: Int) {
        if (!loaded) return
        view.goToPage((view.page + d).coerceIn(0, doc.pages - 1))
    }

    /** 음량 버튼으로도 쪽을 넘긴다 (위 = 이전, 아래 = 다음) */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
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
                    PdfExport.write(rd, InkBook.fromJson(JSONObject(inkJson)), pages, out) { n, total ->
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
        startActivity(android.content.Intent.createChooser(send, "PDF 보내기"))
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
                rd to book
            }
            main.post {
                if (closed) { r.getOrNull()?.first?.close(); return@post }
                r.onSuccess { (rd, book) ->
                    docPassword = password
                    status.visible(false)
                    view.load(rd, book, doc.lastPage.coerceIn(0, maxOf(0, rd.pageCount - 1)), doc.zoom)
                    loaded = true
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
        val inkPages = view.ink.inkPageCount()
        inkDirty = false; viewDirty = false
        Io.pool.execute {
            if (inkJson != null) store.writeInk(id, inkJson)
            store.patchDoc(id) {
                it.lastPage = page; it.zoom = zoom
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
        super.onDestroy()
    }

    override fun finish() {
        save()
        super.finish()
        overridePendingTransition(0, 0)
    }

    // ---------------- DocView 알림 ----------------
    override fun onPageChanged(page: Int, count: Int) {
        pageLabel.text = "${page + 1} / $count"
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

    override fun onRenderError(msg: String) {
        toast("쪽을 그리지 못했습니다: $msg")
    }
}
