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
    private lateinit var colorRow: LinearLayout
    private lateinit var widthRow: LinearLayout

    private var loaded = false
    private var extrasLoaded: Extras? = null
    private var extrasDirty = false
    private var prevTool = "pen"
    private lateinit var cueBtn: TextView
    private lateinit var checkBtn: TextView
    private lateinit var panel: LinearLayout
    private lateinit var cueList: LinearLayout
    private lateinit var cueSummary: TextView
    private lateinit var cueBar: View
    private lateinit var cueBarBox: FrameLayout
    private lateinit var topBar: View
    private lateinit var topLine: View
    private lateinit var dock: View
    private lateinit var body: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var cueBanner: View
    /** 영역을 다시 그리는 중인 큐(없으면 새 큐) */
    private var cueEdit: Cue? = null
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
        tools.addView(iconBtn("🔍 찾기") { openSearch() })
        tools.addView(divider())
        for ((k, label) in listOf("hand" to "이동", "pen" to "펜", "hl" to "형광펜", "cut" to "지우개", "eraser" to "획 지우개", "memo" to "📝 메모")) {
            val t = iconBtn(label) { setTool(k) }
            toolBtns[k] = t
            tools.addView(t)
        }
        tools.addView(divider())
        colorRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tools.addView(colorRow)
        widthRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tools.addView(widthRow)
        cueBtn = iconBtn("🎬 큐 진행") { toggleCuePanel() }
        tools.addView(cueBtn)
        tools.addView(iconBtn("▶ 진행 모드") { startSlide(null) }.apply { setTextColor(ACCENT) })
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
        topBar = bar
        topLine = View(this).apply { setBackgroundColor(Color.parseColor("#e3e0da")) }
        root.addView(topLine, LinearLayout.LayoutParams(-1, 1))

        frame = FrameLayout(this)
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
        checkBtn = iconBtn("✓ 확인") { toggleCheck() }
        dock.addView(checkBtn)
        dock.addView(divider())
        dock.addView(iconBtn("－") { view.setZoom(view.zoom / 1.25f) })
        dock.addView(iconBtn("맞춤") { view.setZoom(1f) })
        dock.addView(iconBtn("＋") { view.setZoom(view.zoom * 1.25f) })
        frame.addView(dock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, dpi(14f)) })
        this.dock = dock

        // 큐 만들기 중 위쪽 안내 띠
        cueBanner = buildCueBanner()
        cueBanner.visible(false)
        frame.addView(cueBanner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(dpi(8f), dpi(10f), dpi(8f), 0) })

        searchBar = buildSearchBar()
        searchBar.visible(false)
        frame.addView(searchBar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(dpi(8f), dpi(10f), dpi(8f), 0) })

        body = LinearLayout(this)
        body.addView(frame, LinearLayout.LayoutParams(0, -1, 1f))
        panel = buildCuePanel()
        body.addView(panel, LinearLayout.LayoutParams(dpi(300f), -1))
        panel.visible(getSharedPreferences("tools", MODE_PRIVATE).getBoolean("cueOpen", false))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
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
        if (k == "memo" || k == "cue") {
            if (view.tool != "memo" && view.tool != "cue") prevTool = view.tool
            view.tool = k
            applyTool()
            if (k == "memo") toast("메모를 붙일 곳을 누르세요")
            return
        }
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
        if (::cueBanner.isInitialized) cueBanner.visible(t == "cue")
        if (t != "cue") cueEdit = null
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
        if (loaded && keyCode == android.view.KeyEvent.KEYCODE_F && event.isCtrlPressed) { openSearch(); return true }
        if (loaded && slideOn) when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_PAGE_UP -> { slideGo(slideIdx - 1); return true }
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_PAGE_DOWN -> { slideDoneNext(); return true }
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
                    refreshCues(); refreshCheck()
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
            askMemo("메모", "") { text ->
                val u = ExtrasPainter.unit(view.extrasPageW(page), view.extrasPageH(page))
                val mx = x.coerceAtMost(view.extrasPageW(page) - ExtrasPainter().memoWidth(u))
                view.extras.newMemo(page, maxOf(0f, mx), y, text)
                extrasChanged()
            }
        }
    }

    override fun onMemoTap(m: Memo, fold: Boolean) {
        if (fold) { m.collapsed = !m.collapsed; extrasChanged(); return }
        choose("메모", listOf("edit" to "고치기", "fold" to "접어 두기", "del" to "삭제")) { k ->
            when (k) {
                "edit" -> askMemo("메모 고치기", m.text) { m.text = it; m.at = System.currentTimeMillis(); extrasChanged() }
                "fold" -> { m.collapsed = true; extrasChanged() }
                "del" -> confirm("이 메모를 지울까요?", "삭제") { view.extras.memos.remove(m); extrasChanged() }
            }
        }
    }

    /** 여러 줄 메모 입력 창 */
    private fun askMemo(title: String, value: String, onOk: (String) -> Unit) {
        val input = android.widget.EditText(this).apply {
            setText(value); textSize = 17f; minLines = 3; maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "예: 내빈 2명 추가 — 호명 순서 맨 끝에"
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply { setPadding(dpi(20f), dpi(8f), dpi(20f), 0); addView(input) }
        val d = android.app.AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("확인") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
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

    // ---------------- 큐 진행 ----------------
    private fun buildCuePanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
        val line = View(context).apply { setBackgroundColor(Color.parseColor("#e3e0da")) }
        val inner = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // 머리
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16f), dpi(10f), dpi(4f), 0) }
        head.addView(TextView(context).apply { text = "🎬 큐 진행"; textSize = 17f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.parseColor("#1b1b1b")) },
            LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(iconBtn("✕") { toggleCuePanel() })
        inner.addView(head)
        cueSummary = TextView(context).apply { textSize = 13f; setTextColor(Color.parseColor("#77736b")); setPadding(dpi(16f), 0, dpi(16f), dpi(8f)) }
        inner.addView(cueSummary)
        cueBarBox = FrameLayout(context).apply { background = rounded(Color.parseColor("#eeeeee"), dp(3f)) }
        cueBar = View(context).apply { background = rounded(ACCENT, dp(3f)) }
        cueBarBox.addView(cueBar, FrameLayout.LayoutParams(0, -1))
        inner.addView(cueBarBox, LinearLayout.LayoutParams(-1, dpi(6f)).apply { setMargins(dpi(16f), 0, dpi(16f), dpi(10f)) })
        inner.addView(View(context).apply { setBackgroundColor(Color.parseColor("#eeeeee")) }, LinearLayout.LayoutParams(-1, 1))
        cueList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(android.widget.ScrollView(context).apply { addView(cueList) }, LinearLayout.LayoutParams(-1, 0, 1f))
        inner.addView(TextView(context).apply {
            text = "+ 큐 추가 (네모로 영역 그리기)"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(ACCENT)
            setPadding(0, dpi(12f), 0, dpi(12f))
            setOnClickListener { startCueDraw(null) }
        })
        inner.addView(TextView(context).apply {
            text = "▶ 진행 모드 (전체 화면)"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(ACCENT)
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(Color.parseColor("#e6eefc"), dp(12f))
            setPadding(0, dpi(13f), 0, dpi(13f))
            setOnClickListener { startSlide(null) }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dpi(12f), 0, dpi(12f), dpi(8f)) })
        inner.addView(TextView(context).apply {
            text = "✓ 완료하고 다음 큐로"; textSize = 17f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(ACCENT, dp(12f))
            setPadding(0, dpi(16f), 0, dpi(16f))
            setOnClickListener { nextCue() }
        }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dpi(12f), 0, dpi(12f), dpi(12f)) })
        orientation = LinearLayout.HORIZONTAL
        addView(line, LinearLayout.LayoutParams(1, -1))
        addView(inner, LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun toggleCuePanel() {
        val open = !panel.isShown
        panel.visible(open)
        getSharedPreferences("tools", MODE_PRIVATE).edit().putBoolean("cueOpen", open).apply()
        cueBtn.background = rounded(if (open) Color.parseColor("#e6eefc") else Color.TRANSPARENT, dp(10f))
        cueBtn.setTextColor(if (open) ACCENT else Color.parseColor("#1b1b1b"))
        if (open) refreshCues()
    }

    private fun refreshCues() {
        if (!loaded) return
        val ex = view.extras
        val cur = ex.currentCue()
        val done = ex.cues.count { it.done }
        cueSummary.text = if (ex.cues.isEmpty()) "아직 큐가 없습니다" else "${ex.cues.size}개 중 ${done}개 완료"
        cueBarBox.post {
            val w = if (ex.cues.isEmpty()) 0 else cueBarBox.width * done / ex.cues.size
            cueBar.layoutParams = cueBar.layoutParams.apply { width = w }
            cueBar.requestLayout()
        }
        val open = panel.isShown
        cueBtn.background = rounded(if (open) Color.parseColor("#e6eefc") else Color.TRANSPARENT, dp(10f))
        cueBtn.setTextColor(if (open) ACCENT else Color.parseColor("#1b1b1b"))
        cueList.removeAllViews()
        if (ex.cues.isEmpty()) {
            cueList.addView(TextView(this).apply {
                textSize = 14f; setTextColor(Color.parseColor("#77736b")); setLineSpacing(0f, 1.4f)
                setPadding(dpi(16f), dpi(16f), dpi(16f), dpi(16f))
                text = "행사 순서를 큐로 만들어 두면, 진행 모드에서 한 화면에 하나씩 크게 보며 넘길 수 있습니다.\n\n" +
                    "‘+ 큐 추가’를 누른 뒤 문서에서 그 순서에 해당하는 부분을 손가락으로 끌어 네모로 감싸세요. " +
                    "쪽 전체를 하나의 큐로 만들 수도 있습니다.\n\n큐 없이 ‘▶ 진행 모드’를 누르면 쪽마다 큐를 만들어 줍니다."
            })
        }
        ex.cues.forEachIndexed { k, q -> cueList.addView(cueRow(q, k + 1, q === cur)) }
        if (slideOn) refreshSlide()
    }

    private fun cueRow(q: Cue, no: Int, now: Boolean): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dpi(if (now) 12f else 16f), dpi(10f), dpi(12f), dpi(10f))
        if (now) setBackgroundColor(Color.parseColor("#eef4ff"))
        if (now) addView(View(context).apply { setBackgroundColor(ACCENT) }, LinearLayout.LayoutParams(dpi(4f), dpi(36f)).apply { rightMargin = dpi(8f) })
        val box = TextView(context).apply {
            gravity = Gravity.CENTER; textSize = 13f
            setTextColor(if (q.done) Color.WHITE else if (now) ACCENT else Color.parseColor("#77736b"))
            text = if (q.done) "✓" else "$no"
            background = if (q.done) rounded(Color.parseColor("#1d9a45"), dp(6f))
                else rounded(Color.WHITE, dp(6f), dpi(2f), if (now) ACCENT else Color.parseColor("#c9c5bd"))
            setOnClickListener { q.done = !q.done; extrasChanged(); refreshCues() }
        }
        addView(box, LinearLayout.LayoutParams(dpi(30f), dpi(30f)).apply { rightMargin = dpi(10f) })
        val done = q.done
        if (q.time.isNotEmpty()) addView(TextView(context).apply {
            text = q.time; textSize = 13f
            setTextColor(if (now) ACCENT else Color.parseColor("#77736b"))
            if (now) setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(dpi(48f), -2))
        addView(TextView(context).apply {
            text = if (now) "${q.title}  · 지금" else q.title
            textSize = 15f
            setTextColor(if (done) Color.parseColor("#9a968e") else Color.parseColor("#1b1b1b"))
            if (done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            if (now) setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(context).apply { text = "${q.page + 1}쪽"; textSize = 12f; setTextColor(Color.parseColor("#a5a199")) })
        setOnClickListener { view.scrollToDoc(q.page, q.y) }
        setOnLongClickListener { cueMenu(q); true }
    }

    override fun onCueTap(c: Cue) = cueMenu(c)

    private fun cueMenu(q: Cue) {
        val no = view.extras.cues.indexOf(q) + 1
        choose("$no. " + listOf(q.time, q.title).filter { it.isNotEmpty() }.joinToString(" "),
            listOf("done" to if (q.done) "완료 취소" else "완료로 표시", "edit" to "시각·내용 고치기",
                "region" to "영역 다시 그리기", "slide" to "▶ 이 큐부터 진행 모드", "del" to "삭제")) { k ->
            when (k) {
                "done" -> { q.done = !q.done; extrasChanged(); refreshCues() }
                "edit" -> askCue(q, null, null, null) { t, title -> q.time = t; q.title = title; extrasChanged(); refreshCues() }
                "region" -> { view.scrollToDoc(q.page, q.y); startCueDraw(q) }
                "slide" -> startSlide(q)
                "del" -> confirm("이 큐를 지울까요?", "삭제") { view.extras.cues.remove(q); extrasChanged(); refreshCues() }
            }
        }
    }

    private fun nextCue() {
        if (!loaded) return
        val ex = view.extras
        val cur = ex.currentCue()
        if (cur == null) { toast(if (ex.cues.isEmpty()) "먼저 ‘+ 큐 추가’로 큐를 만드세요" else "모든 큐를 마쳤습니다"); return }
        cur.done = true
        extrasChanged(); refreshCues()
        ex.currentCue()?.let { view.scrollToDoc(it.page, it.y) }
    }

    // ----- 큐 만들기: 손가락으로 네모 그리기 -----
    private lateinit var cueBannerText: TextView

    private fun buildCueBanner(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(0xF7FFFFFF.toInt(), dp(14f), 1, Color.parseColor("#b9cdf3"))
        elevation = dp(4f)
        setPadding(dpi(14f), dpi(4f), dpi(4f), dpi(4f))
        cueBannerText = TextView(context).apply {
            textSize = 14f; setTextColor(Color.parseColor("#1b1b1b")); setLineSpacing(0f, 1.2f)
        }
        addView(cueBannerText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        addView(iconBtn("쪽 전체") { wholePageCue() }.apply {
            setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); background = rounded(ACCENT, dp(10f))
        }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(4f) })
        addView(iconBtn("취소") { cancelCueTool() })
    }

    /** 큐 도구를 켠다. edit 가 있으면 그 큐의 영역만 다시 그린다 */
    private fun startCueDraw(edit: Cue?) {
        if (!loaded) return
        closeSearch()
        setTool("cue")
        cueEdit = edit
        cueBannerText.text = (if (edit == null) "큐로 만들 부분을 손가락으로 끌어 네모로 감싸세요"
            else "‘${edit.title}’ 큐의 새 영역을 네모로 감싸세요") + "\n두 손가락으로 이동·확대할 수 있습니다"
    }

    private fun cancelCueTool() {
        cueEdit = null
        if (view.tool == "cue") { view.tool = prevTool; applyTool() }
    }

    private fun wholePageCue() {
        val p = view.page
        if (p < view.pageCount()) onBoxDrawn(p, view.pageSizeOf(p))
    }

    override fun onBoxDrawn(page: Int, r: RectF) {
        val edit = cueEdit?.takeIf { it in view.extras.cues }
        val preview = view.cropRegion(page, r)
        askCue(edit, preview, "${page + 1}쪽", onRedraw = {}) { time, title ->
            if (edit != null) {
                edit.page = page; edit.setRegion(r); edit.time = time; edit.title = title
                view.extras.sortCues()
            } else view.extras.newCue(page, r, time, title)
            cueEdit = null
            view.tool = prevTool; applyTool()
            extrasChanged(); refreshCues()
            if (!panel.isShown && !slideOn) toggleCuePanel()
        }
    }

    /**
     * 큐 입력 창: 고른 영역 미리보기 + 시각(선택) + 내용.
     * onRedraw 가 있으면 ‘다시 그리기’ 버튼을 두고, 취소하면 큐 도구를 끈다.
     */
    private fun askCue(q: Cue?, preview: android.graphics.Bitmap?, fallbackTitle: String?, onRedraw: (() -> Unit)?, onOk: (String, String) -> Unit) {
        val time = android.widget.EditText(this).apply {
            hint = "시각 (예: 11:00, 비워도 됨)"; setSingleLine(); textSize = 17f; setText(q?.time ?: "")
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_TIME
        }
        val title = android.widget.EditText(this).apply {
            hint = if (fallbackTitle != null) "내용 (예: 개회 선언, 비우면 ‘$fallbackTitle’)" else "내용 (예: 개회 선언)"
            setSingleLine(); textSize = 17f; setText(q?.title ?: "")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dpi(20f), dpi(8f), dpi(20f), 0)
            if (preview != null) addView(android.widget.ImageView(context).apply {
                setImageBitmap(preview); adjustViewBounds = true
                maxHeight = dpi(220f); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                background = rounded(Color.WHITE, dp(4f), dpi(2f), ACCENT)
                setPadding(dpi(2f), dpi(2f), dpi(2f), dpi(2f))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(8f) })
            addView(time); addView(title)
        }
        val b = android.app.AlertDialog.Builder(this)
            .setTitle(if (onRedraw != null) (if (q == null) "이 부분을 큐로 만들까요?" else "큐 영역 바꾸기") else "큐 고치기")
            .setView(box)
            .setPositiveButton("확인") { _, _ ->
                val t = title.text.toString().trim().ifEmpty { fallbackTitle ?: "" }
                if (t.isNotEmpty()) onOk(time.text.toString().trim().take(20), t.take(200))
                else toast("내용을 적어 주세요")
            }
        if (onRedraw != null) {
            b.setNeutralButton("다시 그리기") { _, _ -> onRedraw() }
            b.setNegativeButton("취소") { _, _ -> cancelCueTool() }
        } else b.setNegativeButton("취소", null)
        val d = b.create()
        if (onRedraw == null) d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        (if (q == null) time else title).requestFocus()
    }

    // ----- 진행 모드(슬라이드): 지금 큐 영역을 화면 가득 -----
    private var slideOn = false
    private var slideIdx = 0
    private var slideBackZoom = 1f
    private val slideViews = ArrayList<View>()
    private lateinit var sNow: TextView
    private lateinit var sTitle: TextView
    private lateinit var sNext: TextView
    private lateinit var sCount: TextView
    private lateinit var sTool: TextView
    private lateinit var sBar: View
    private lateinit var sBarBox: FrameLayout
    private var sList: LinearLayout? = null
    private var sListScroll: android.widget.ScrollView? = null

    private fun startSlide(from: Cue?) {
        if (!loaded || slideOn) return
        val ex = view.extras
        if (ex.cues.isEmpty()) {
            confirm("아직 큐가 없습니다.\n\n모든 쪽(${view.pageCount()}쪽)을 한 쪽씩 큐로 만들어 진행할까요?\n" +
                "(원하는 부분만 큐로 만들려면 ‘🎬 큐 진행’ → ‘+ 큐 추가’)", "쪽마다 큐 만들기") {
                for (p in 0 until view.pageCount()) ex.newCue(p, view.pageSizeOf(p), "", "${p + 1}쪽")
                extrasChanged(); refreshCues(); startSlide(null)
            }
            return
        }
        cancelCueTool()
        closeSearch()
        if (view.tool == "memo") { view.tool = prevTool; applyTool() }
        slideBackZoom = view.zoom
        slideOn = true
        slideIdx = ex.cues.indexOf(from ?: ex.currentCue() ?: ex.cues[0]).coerceAtLeast(0)
        topBar.visible(false); topLine.visible(false); dock.visible(false); panel.visible(false)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        view.showCues = false
        view.tool = "hand"; applyTool()
        buildSlideUi()
        slideGo(slideIdx)
    }

    private fun exitSlide() {
        if (!slideOn) return
        slideOn = false
        val q = view.slideCue
        view.slideCue = null
        view.showCues = true
        removeSlideUi()
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        topBar.visible(true); topLine.visible(true); dock.visible(true)
        panel.visible(getSharedPreferences("tools", MODE_PRIVATE).getBoolean("cueOpen", false))
        view.tool = getSharedPreferences("tools", MODE_PRIVATE).getString("tool", "pen") ?: "pen"
        applyTool()
        view.post {
            view.setZoom(slideBackZoom)
            if (q != null) view.scrollToDoc(q.page, q.y)
        }
        refreshCues()
    }

    private fun removeSlideUi() {
        for (v in slideViews) (v.parent as? android.view.ViewGroup)?.removeView(v)
        slideViews.clear()
        sList = null; sListScroll = null
        body.orientation = LinearLayout.HORIZONTAL
        frame.layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
    }

    private fun slideBtn(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = if (primary) 18f else 16f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, if (primary) Typeface.BOLD else Typeface.NORMAL)
        background = rounded(if (primary) ACCENT else Color.parseColor("#33363d"), dp(12f))
        minHeight = dpi(56f); setPadding(dpi(14f), 0, dpi(14f), 0)
        setOnClickListener { onClick() }
    }

    /** 세로 화면이면 아래 패널, 가로 화면이면 오른쪽 패널(목록 포함) */
    private fun buildSlideUi() {
        removeSlideUi()
        val dm = resources.displayMetrics
        val portrait = dm.heightPixels > dm.widthPixels

        // 위쪽 떠 있는 막대: 끝내기 · 큐 n/N · 펜/이동
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xE61b1d22.toInt(), dp(14f))
            elevation = dp(4f)
            setPadding(dpi(4f), dpi(2f), dpi(4f), dpi(2f))
        }
        fun topBtn(label: String, onClick: () -> Unit) = iconBtn(label, onClick).apply { setTextColor(Color.WHITE) }
        top.addView(topBtn("✕ 끝내기") { exitSlide() })
        sCount = topBtn("") { slideGo(slideIdx) }.apply { setTypeface(typeface, Typeface.BOLD) }
        top.addView(sCount)
        sTool = topBtn("") {
            view.tool = if (view.tool == "pen") "hand" else "pen"
            applyTool(); refreshSlideTool()
        }
        top.addView(sTool)
        frame.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dpi(10f), dpi(10f), 0, 0) })
        slideViews += top

        // 진행 패널
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#17191e"))
            setPadding(dpi(18f), dpi(14f), dpi(18f), dpi(14f))
        }
        sNow = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#8fb4ff")); setTypeface(typeface, Typeface.BOLD) }
        p.addView(sNow)
        sTitle = TextView(this).apply {
            textSize = if (portrait) 22f else 24f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dpi(4f), 0, dpi(4f))
        }
        p.addView(sTitle)
        sNext = TextView(this).apply { textSize = 14f; setTextColor(Color.parseColor("#a3a7b0")); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        p.addView(sNext)
        sBarBox = FrameLayout(this).apply { background = rounded(Color.parseColor("#33363d"), dp(3f)) }
        sBar = View(this).apply { background = rounded(ACCENT, dp(3f)) }
        sBarBox.addView(sBar, FrameLayout.LayoutParams(0, -1))
        p.addView(sBarBox, LinearLayout.LayoutParams(-1, dpi(6f)).apply { setMargins(0, dpi(10f), 0, dpi(12f)) })

        if (!portrait) {
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val sc = android.widget.ScrollView(this).apply { addView(list); isVerticalScrollBarEnabled = false }
            p.addView(sc, LinearLayout.LayoutParams(-1, 0, 1f).apply { bottomMargin = dpi(12f) })
            sList = list; sListScroll = sc
        }

        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(slideBtn("◀ 이전", false) { slideGo(slideIdx - 1) }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        if (portrait) row.addView(slideBtn("☰ 목록", false) { slideListDialog() }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        row.addView(slideBtn("✓ 완료·다음 ▶", true) { slideDoneNext() }, LinearLayout.LayoutParams(0, -2, 1f))
        p.addView(row)

        if (portrait) {
            body.orientation = LinearLayout.VERTICAL
            frame.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            body.addView(p, LinearLayout.LayoutParams(-1, -2))
        } else {
            body.orientation = LinearLayout.HORIZONTAL
            frame.layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            body.addView(p, LinearLayout.LayoutParams(dpi(320f), -1))
        }
        slideViews += p
        refreshSlideTool()
    }

    private fun refreshSlideTool() {
        if (!slideOn) return
        sTool.text = if (view.tool == "pen") "✏️ 펜 켜짐" else "✋ 이동"
        sTool.background = rounded(if (view.tool == "pen") ACCENT else Color.TRANSPARENT, dp(10f))
    }

    private fun slideGo(i: Int) {
        val cues = view.extras.cues
        if (cues.isEmpty()) { exitSlide(); return }
        slideIdx = i.coerceIn(0, cues.size - 1)
        view.showRegion(cues[slideIdx])
        refreshSlide()
    }

    private fun slideDoneNext() {
        val cues = view.extras.cues
        if (cues.isEmpty()) return
        cues[slideIdx.coerceIn(0, cues.size - 1)].done = true
        extrasChanged()
        if (slideIdx < cues.size - 1) slideGo(slideIdx + 1)
        else { refreshSlide(); toast("마지막 큐까지 마쳤습니다") }
    }

    private fun slideListDialog() {
        val cues = view.extras.cues
        choose("큐 목록", cues.mapIndexed { k, q ->
            "$k" to ((if (q.done) "✓ " else if (k == slideIdx) "▶ " else "   ") + "${k + 1}. " +
                listOf(q.time, q.title).filter { it.isNotEmpty() }.joinToString("  "))
        }) { slideGo(it.toInt()) }
    }

    private fun cueLine(q: Cue) = listOf(q.time, q.title).filter { it.isNotEmpty() }.joinToString("  ")

    private fun refreshSlide() {
        if (!slideOn) return
        val cues = view.extras.cues
        if (cues.isEmpty()) return
        val k = slideIdx.coerceIn(0, cues.size - 1)
        val q = cues[k]
        sCount.text = "큐 ${k + 1} / ${cues.size}"
        sNow.text = (if (q.done) "완료 ✓" else "지금") + " · ${k + 1} / ${cues.size} · ${q.page + 1}쪽"
        sTitle.text = cueLine(q)
        sTitle.setTextColor(if (q.done) Color.parseColor("#9ad3a8") else Color.WHITE)
        sNext.text = cues.getOrNull(k + 1)?.let { "다음 ▸ " + cueLine(it) } ?: "다음 ▸ 없음 (마지막 큐)"
        val done = cues.count { it.done }
        sBarBox.post {
            sBar.layoutParams = sBar.layoutParams.apply { width = sBarBox.width * done / cues.size }
            sBar.requestLayout()
        }
        val list = sList ?: return
        list.removeAllViews()
        var curRow: View? = null
        cues.forEachIndexed { n, c ->
            val now = n == k
            val r = TextView(this).apply {
                text = (if (c.done) "✓  " else "${n + 1}.  ") + cueLine(c)
                textSize = 15f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setTextColor(when { now -> Color.WHITE; c.done -> Color.parseColor("#6f747d"); else -> Color.parseColor("#c9ccd2") })
                if (now) { setTypeface(typeface, Typeface.BOLD); background = rounded(Color.parseColor("#2a3550"), dp(8f)) }
                setPadding(dpi(10f), dpi(9f), dpi(10f), dpi(9f))
                setOnClickListener { slideGo(n) }
            }
            list.addView(r)
            if (now) curRow = r
        }
        curRow?.let { r -> sListScroll?.post { sListScroll?.smoothScrollTo(0, (r.top - dpi(60f)).coerceAtLeast(0)) } }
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
            loaded && view.tool == "cue" -> cancelCueTool()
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
        addView(iconBtn("목록") { searchList() })
        addView(iconBtn("✕") { closeSearch() })
    }

    private fun openSearch() {
        if (!loaded) return
        if (view.tool == "cue") cancelCueTool()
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
