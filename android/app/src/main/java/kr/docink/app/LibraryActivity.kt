package kr.docink.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.BufferedInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 시작 화면: 문서 목록, 폴더, 가져오기·백업 */
class LibraryActivity : Activity() {
    private lateinit var store: Store
    private val main = Handler(Looper.getMainLooper())
    private val busy by lazy { Busy(this) }

    private var docs: List<Store.Doc> = emptyList()
    private var folders: List<Store.Folder> = emptyList()
    private var shown: List<Store.Doc> = emptyList()
    private var folder = "" // "" = 전체
    private var query = ""
    private var sort = 0 // 0 최근 열람, 1 추가한 순, 2 이름
    private val sortNames = arrayOf("최근 본 순", "추가한 순", "이름 순")

    private lateinit var grid: GridView
    private lateinit var chips: LinearLayout
    private lateinit var empty: TextView
    private lateinit var sortBtn: Button
    private val adapter = DocAdapter()

    private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val thumbLoading = HashSet<String>()

    private var pendingBackupIds: Collection<String>? = null

    companion object {
        const val REQ_IMPORT = 1
        const val REQ_BACKUP_SAVE = 2
        const val REQ_BACKUP_LOAD = 3
        const val REQ_READER = 4
        private const val INK_BLUE = 0xFF2F6FDE.toInt()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store(this)
        window.statusBarColor = Color.parseColor("#f4f2ee")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        setContentView(buildUi())
        sort = getPreferences(MODE_PRIVATE).getInt("sort", 0)
        sortBtn.text = sortNames[sort]
        reload()
        if (b == null) handleIncoming(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        handleIncoming(i)
    }

    override fun onResume() {
        super.onResume()
        reload()
        // 설치 허용 설정에서 돌아왔으면 이어서 설치
        val f = pendingApk
        if (f != null && f.exists() && Updater.ensureInstallAllowedQuiet(this)) { pendingApk = null; Updater.install(this, f) }
        // 새 버전은 30분에 한 번만 조용히 확인
        val now = System.currentTimeMillis()
        if (now - lastCheck > 30 * 60_000L) { lastCheck = now; checkUpdate(manual = false) }
    }

    // ---------------- 앱 업데이트 ----------------
    private lateinit var updateBar: LinearLayout
    private lateinit var updateText: TextView
    private var latest: Updater.Release? = null
    private var dismissedCode = 0
    private var lastCheck = 0L
    private var pendingApk: java.io.File? = null
    private var downloading = false

    private fun checkUpdate(manual: Boolean) {
        if (manual) busy.show("새 버전을 확인하는 중…")
        Updater.check { rel, err ->
            if (manual) busy.hide()
            if (isFinishing) return@check
            if (rel == null) { if (manual) toast("확인하지 못했습니다: ${err ?: "인터넷 연결을 확인해 주세요"}"); return@check }
            val cur = Updater.currentCode(this)
            if (rel.code > cur) {
                latest = rel
                if (manual || rel.code != dismissedCode) {
                    updateText.text = "새 버전 v${rel.name} 이 있습니다 (지금 v${Updater.currentName(this)})"
                    updateBar.visible(true)
                }
                if (manual) startUpdate()
            } else {
                updateBar.visible(false)
                if (manual) toast("최신 버전입니다 (v${Updater.currentName(this)})")
            }
        }
    }

    private fun startUpdate() {
        val rel = latest ?: return checkUpdate(manual = true)
        if (downloading) return
        confirm("v${rel.name} (${rel.size / 1024 / 1024}MB)을 받아 설치할까요?\n\n문서와 필기는 그대로 남습니다.", "받기") {
            downloading = true
            busy.show("새 버전을 받는 중… 0%")
            Updater.download(this, rel, { p -> busy.show("새 버전을 받는 중… $p%") }) { f, err ->
                downloading = false
                busy.hide()
                if (f == null) { toast("받지 못했습니다: ${err ?: ""}"); return@download }
                updateBar.visible(false)
                if (Updater.ensureInstallAllowed(this)) Updater.install(this, f)
                else {
                    pendingApk = f
                    toast("‘이 출처 허용’을 켜고 뒤로 돌아오면 설치가 이어집니다")
                }
            }
        }
    }

    // ---------------- 화면 ----------------
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#f4f2ee"))
        }
        val pad = dpi(16f)

        // 머리줄
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, dpi(12f), pad, dpi(4f))
        }
        head.addView(TextView(this).apply {
            text = "doc-ink"; textSize = 24f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1b1b1b"))
        })
        // 지금 버전. 누르면 새 버전을 확인한다
        head.addView(TextView(this).apply {
            text = "v" + Updater.currentName(this@LibraryActivity) + " · 업데이트 확인"
            textSize = 13f; setTextColor(Color.parseColor("#8a867e"))
            setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(10f))
            setOnClickListener { checkUpdate(manual = true) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(button("백업") { backupMenu() })
        head.addView(button("+ 문서 가져오기", primary = true) { pickFiles() }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(8f) })
        root.addView(head)

        // 새 버전 알림 띠
        updateBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Color.parseColor("#e6eefc"), dp(12f), 1, Color.parseColor("#b9cdf3"))
            setPadding(dpi(16f), dpi(6f), dpi(6f), dpi(6f))
            updateText = TextView(context).apply { textSize = 15f; setTextColor(Color.parseColor("#1b1b1b")) }
            addView(updateText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button("업데이트", primary = true) { startUpdate() })
            addView(button("나중에") { visible(false); dismissedCode = latest?.code ?: 0 }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(6f) })
            visible(false)
        }
        root.addView(updateBar, LinearLayout.LayoutParams(-1, -2).apply { setMargins(pad, dpi(4f), pad, dpi(4f)) })

        // 검색·정렬
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(pad, dpi(6f), pad, dpi(6f)) }
        val search = EditText(this).apply {
            hint = "문서 이름 검색"; setSingleLine(); textSize = 16f
            background = rounded(Color.WHITE, dp(10f), 1, Color.parseColor("#dedad2"))
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(8f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s.toString().trim(); applyFilter() }
            })
        }
        bar.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        sortBtn = button(sortNames[0]) {
            sort = (sort + 1) % sortNames.size
            sortBtn.text = sortNames[sort]
            getPreferences(MODE_PRIVATE).edit().putInt("sort", sort).apply()
            applyFilter()
        }
        bar.addView(sortBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(8f) })
        root.addView(bar)

        // 폴더 칩
        chips = LinearLayout(this).apply { setPadding(pad, dpi(2f), pad, dpi(6f)) }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })

        // 목록
        val frame = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dpi(190f)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dpi(14f); verticalSpacing = dpi(16f)
            setPadding(pad, dpi(8f), pad, dpi(24f)); clipToPadding = false
            selector = rounded(Color.TRANSPARENT, 0f)
            adapter = this@LibraryActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> openDoc(shown[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> docMenu(shown[pos]); true }
        }
        frame.addView(grid)
        empty = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 17f; setTextColor(Color.parseColor("#77736b"))
            setLineSpacing(0f, 1.4f)
        }
        frame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        return root
    }

    private fun button(label: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f; stateListAnimator = null
        minHeight = dpi(44f); minimumHeight = dpi(44f); minWidth = 0; minimumWidth = 0
        setPadding(dpi(14f), 0, dpi(14f), 0)
        if (primary) {
            setTextColor(Color.WHITE); background = rounded(INK_BLUE, dp(10f))
        } else {
            setTextColor(Color.parseColor("#1b1b1b")); background = rounded(Color.WHITE, dp(10f), 1, Color.parseColor("#dedad2"))
        }
        setOnClickListener { onClick() }
    }

    private fun renderChips() {
        chips.removeAllViews()
        fun chip(label: String, id: String, onLong: (() -> Unit)? = null) {
            val on = folder == id
            chips.addView(TextView(this).apply {
                text = label; textSize = 15f; gravity = Gravity.CENTER
                setPadding(dpi(14f), dpi(8f), dpi(14f), dpi(8f))
                setTextColor(if (on) Color.WHITE else Color.parseColor("#3a3833"))
                background = if (on) rounded(Color.parseColor("#2b2a27"), dp(18f)) else rounded(Color.WHITE, dp(18f), 1, Color.parseColor("#dedad2"))
                setOnClickListener { folder = id; renderChips(); applyFilter() }
                if (onLong != null) setOnLongClickListener { onLong(); true }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dpi(8f) })
        }
        chip("전체 ${docs.size}", "")
        for (f in folders) {
            val n = docs.count { it.folder == f.id }
            chip("${f.name} $n", f.id) { folderMenu(f) }
        }
        chips.addView(TextView(this).apply {
            text = "+ 폴더"; textSize = 15f; setTextColor(INK_BLUE)
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(8f))
            setOnClickListener { askText("새 폴더 이름", ok = "만들기") { name -> store.addFolder(name); reload() } }
        })
    }

    private fun reload() {
        Io.pool.execute {
            val d = store.listDocs(); val f = store.listFolders()
            main.post {
                docs = d; folders = f
                if (folder.isNotEmpty() && folders.none { it.id == folder }) folder = ""
                renderChips(); applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val q = query.lowercase()
        var l = docs.filter { (folder.isEmpty() || it.folder == folder) && (q.isEmpty() || it.name.lowercase().contains(q)) }
        l = when (sort) {
            1 -> l.sortedByDescending { it.addedAt }
            2 -> l.sortedWith(compareBy(java.text.Collator.getInstance(Locale.KOREAN)) { it.name })
            else -> l.sortedByDescending { maxOf(it.openedAt, it.inkedAt) }
        }
        shown = l
        adapter.notifyDataSetChanged()
        empty.visible(l.isEmpty())
        empty.text = when {
            docs.isEmpty() -> "아직 문서가 없습니다\n\n‘+ 문서 가져오기’를 누르거나\n카카오톡에서 파일을 ‘다른 앱으로 열기 → doc-ink’ 하세요"
            else -> "조건에 맞는 문서가 없습니다"
        }
    }

    private inner class DocAdapter : BaseAdapter() {
        private val fmt = SimpleDateFormat("M월 d일", Locale.KOREAN)
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = shown[p].id.hashCode().toLong()

        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val v = (convert as? LinearLayout) ?: makeCell()
            val d = shown[p]
            val img = v.getChildAt(0) as FrameLayout
            val iv = img.getChildAt(0) as ImageView
            val badge = img.getChildAt(1) as TextView
            val name = v.getChildAt(1) as TextView
            val meta = v.getChildAt(2) as TextView
            name.text = d.name
            badge.text = if (d.type == "pdf") "PDF" else "한글"
            val parts = ArrayList<String>()
            if (d.pages > 0) parts += "${d.pages}쪽"
            if (d.inkPages > 0) parts += "필기 ${d.inkPages}쪽"
            if (d.checked > 0) parts += "확인 ${d.checked}/${d.pages}"
            if (d.lastPage > 0) parts += "${d.lastPage + 1}쪽부터"
            if (parts.isEmpty()) parts += fmt.format(Date(d.addedAt))
            meta.text = parts.joinToString(" · ")
            iv.tag = d.id
            val bmp = thumbs.get(d.id + ":" + d.inkedAt + ":" + d.openedAt)
            if (bmp != null) iv.setImageBitmap(bmp) else { iv.setImageDrawable(null); loadThumb(d, iv) }
            return v
        }

        private fun makeCell(): LinearLayout = LinearLayout(this@LibraryActivity).apply {
            orientation = LinearLayout.VERTICAL
            val box = FrameLayout(context).apply {
                background = rounded(Color.WHITE, dp(8f), 1, Color.parseColor("#dedad2"))
                setPadding(dpi(1f), dpi(1f), dpi(1f), dpi(1f))
            }
            box.addView(ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, FrameLayout.LayoutParams(-1, -1))
            box.addView(TextView(context).apply {
                textSize = 11f; setTextColor(Color.WHITE)
                background = rounded(Color.parseColor("#99000000"), dp(6f))
                setPadding(dpi(6f), dpi(2f), dpi(6f), dpi(2f))
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dpi(6f), dpi(6f), 0, 0) })
            addView(box, LinearLayout.LayoutParams(-1, dpi(150f)))
            addView(TextView(context).apply {
                textSize = 15f; setTextColor(Color.parseColor("#1b1b1b")); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                setPadding(dpi(2f), dpi(6f), dpi(2f), 0)
            })
            addView(TextView(context).apply {
                textSize = 13f; setTextColor(Color.parseColor("#77736b")); setSingleLine()
                setPadding(dpi(2f), dpi(2f), dpi(2f), 0)
            })
        }
    }

    private fun loadThumb(d: Store.Doc, iv: ImageView) {
        val key = d.id + ":" + d.inkedAt + ":" + d.openedAt
        if (!thumbLoading.add(key)) return
        Io.pool.execute {
            val f = store.thumbFile(d.id)
            val bmp = if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else makeThumb(d)
            main.post {
                thumbLoading.remove(key)
                if (bmp != null) {
                    thumbs.put(key, bmp)
                    if (iv.tag == d.id) iv.setImageBitmap(bmp)
                }
            }
        }
    }

    /** 미리보기가 없으면 첫 쪽을 작게 그려 둔다 (목록 스레드에서) */
    private fun makeThumb(d: Store.Doc): Bitmap? = runCatching {
        val r = Renderers.open(this, d.type, store.sourceFile(d.id), null)
        try {
            val bmp = r.render(0, 360)
            val pages = r.pageCount
            Thumbs.save(store.thumbFile(d.id), bmp)
            if (d.pages != pages) store.patchDoc(d.id) { it.pages = pages }
            bmp
        } finally { r.close() }
    }.getOrNull()

    // ---------------- 문서 메뉴 ----------------
    private fun openDoc(d: Store.Doc) {
        startActivityForResult(Intent(this, ReaderActivity::class.java).putExtra("id", d.id), REQ_READER)
        overridePendingTransition(0, 0)
    }

    private fun docMenu(d: Store.Doc) {
        val items = mutableListOf("open" to "열기", "rename" to "이름 바꾸기", "move" to "폴더 옮기기", "backup" to "이 문서 백업", "delete" to "삭제")
        choose(d.name, items) { k ->
            when (k) {
                "open" -> openDoc(d)
                "rename" -> askText("새 이름", d.name) { n -> Io.pool.execute { store.patchDoc(d.id) { it.name = n.take(200) }; main.post { reload() } } }
                "move" -> {
                    val opts = listOf("" to "폴더 없음") + folders.map { it.id to it.name } + listOf("+" to "+ 새 폴더")
                    choose("폴더 옮기기", opts) { fid ->
                        if (fid == "+") askText("새 폴더 이름", ok = "만들기") { n ->
                            val f = store.addFolder(n); moveDoc(d, f.id)
                        } else moveDoc(d, fid)
                    }
                }
                "backup" -> saveBackup(listOf(d.id), d.name.substringBeforeLast('.'))
                "delete" -> confirm("‘${d.name}’ 문서와 필기를 지웁니다. 되돌릴 수 없습니다.", "삭제") {
                    Io.pool.execute { store.deleteDoc(d.id); main.post { reload() } }
                }
            }
        }
    }

    private fun moveDoc(d: Store.Doc, fid: String) =
        Io.pool.execute { store.patchDoc(d.id) { it.folder = fid }; main.post { reload() } }

    private fun folderMenu(f: Store.Folder) {
        choose(f.name, listOf("rename" to "폴더 이름 바꾸기", "backup" to "이 폴더 백업", "delete" to "폴더 삭제 (문서는 남김)")) { k ->
            when (k) {
                "rename" -> askText("폴더 이름", f.name) { n -> store.renameFolder(f.id, n); reload() }
                "backup" -> saveBackup(docs.filter { it.folder == f.id }.map { it.id }, f.name)
                "delete" -> confirm("‘${f.name}’ 폴더를 지웁니다. 안의 문서는 ‘전체’에 남습니다.", "삭제") {
                    Io.pool.execute { store.deleteFolder(f.id); main.post { reload() } }
                }
            }
        }
    }

    // ---------------- 백업 ----------------
    private fun backupMenu() {
        choose("백업", listOf("save" to "전체 백업 파일 만들기", "load" to "백업 파일 불러오기")) { k ->
            if (k == "save") saveBackup(null, "전체")
            else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_BACKUP_LOAD)
        }
    }

    private fun saveBackup(ids: Collection<String>?, label: String) {
        if (ids != null && ids.isEmpty()) { toast("백업할 문서가 없습니다"); return }
        pendingBackupIds = ids
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "doc-ink-$label-$day.json"),
            REQ_BACKUP_SAVE
        )
    }

    // ---------------- 가져오기 ----------------
    private fun pickFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "application/x-hwp", "application/haansofthwp",
                "application/vnd.hancom.hwp", "application/vnd.hancom.hwpx", "application/hwp+zip", "application/octet-stream", "application/zip"))
        startActivityForResult(i, REQ_IMPORT)
    }

    @Deprecated("framework")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data == null) return
        when (req) {
            REQ_IMPORT -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { c -> for (k in 0 until c.itemCount) uris += c.getItemAt(k).uri }
                if (uris.isEmpty()) data.data?.let { uris += it }
                importUris(uris, openSingle = true)
            }
            REQ_BACKUP_SAVE -> {
                val uri = data.data ?: return
                val ids = pendingBackupIds
                busy.show("백업 파일을 만드는 중…")
                Io.pool.execute {
                    val r = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { store.exportBackup(ids, it) } }
                    main.post { busy.hide(); toast(if (r.isSuccess) "백업 파일을 저장했습니다" else "백업 실패: ${r.exceptionOrNull()?.message}") }
                }
            }
            REQ_BACKUP_LOAD -> {
                val uri = data.data ?: return
                busy.show("백업을 불러오는 중…")
                Io.pool.execute {
                    val r = runCatching { contentResolver.openInputStream(uri)!!.use { store.importBackup(it.reader().readText()) } }
                    main.post {
                        busy.hide()
                        toast(r.fold({ "문서 ${it}개를 불러왔습니다" }, { "백업 파일을 읽지 못했습니다: ${it.message}" }))
                        reload()
                    }
                }
            }
        }
    }

    private fun handleIncoming(i: Intent?) {
        i ?: return
        val uris = ArrayList<Uri>()
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { uris += it }
            Intent.ACTION_SEND -> (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        }
        setIntent(Intent(this, LibraryActivity::class.java))
        if (uris.isNotEmpty()) importUris(uris, openSingle = true)
    }

    private fun displayName(u: Uri): String {
        runCatching {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        }
        return u.lastPathSegment?.substringAfterLast('/') ?: "문서"
    }

    private fun sizeOf(u: Uri): Long = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    /** 이름 끝의 겹친 확장자(카카오톡의 ".hwpx.hwpx")와 TalkFile_ 머리말을 정리한다 */
    private fun cleanName(n: String): String {
        var s = n.removePrefix("TalkFile_")
        val m = Regex("(\\.[A-Za-z0-9]{2,5})\\1$").find(s)
        if (m != null) s = s.removeSuffix(m.groupValues[1])
        return s.ifBlank { n }
    }

    /** 앞부분 바이트로 종류를 판단: %PDF → pdf, OLE·ZIP → 한글 */
    private fun sniff(head: ByteArray, name: String): String? {
        val lower = name.lowercase()
        if (head.size >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() && head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()) return "pdf"
        val ole = head.size >= 4 && head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte() && head[2] == 0x11.toByte() && head[3] == 0xE0.toByte()
        val zip = head.size >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        if (ole || zip) return "hwp"
        if (lower.endsWith(".pdf")) return "pdf"
        if (lower.endsWith(".hwp") || lower.endsWith(".hwpx")) return "hwp"
        return null
    }

    private fun importUris(uris: List<Uri>, openSingle: Boolean) {
        if (uris.isEmpty()) return
        busy.show("문서를 가져오는 중…")
        val target = folder
        Io.pool.execute {
            val added = ArrayList<Store.Doc>()
            val errors = ArrayList<String>()
            val existing = store.listDocs()
            for (u in uris) {
                val raw = displayName(u)
                val name = cleanName(raw)
                try {
                    val size = sizeOf(u)
                    val dup = existing.firstOrNull { (it.name == name || it.name == raw) && size > 0 && it.size == size }
                    if (dup != null) { added += dup; continue }
                    val input = BufferedInputStream(contentResolver.openInputStream(u) ?: throw java.io.IOException("열 수 없음"))
                    input.mark(16)
                    val head = ByteArray(8); val n = input.read(head)
                    input.reset()
                    val type = sniff(head.copyOf(maxOf(0, n)), name)
                    if (type == null) { input.close(); errors += "$name: 한글·PDF 파일이 아닙니다"; continue }
                    val d = store.addDoc(name, type, input, target)
                    // 첫 쪽 미리보기와 쪽수 — 못 그리면 깨진 파일로 보고 알린다
                    val r = runCatching { Renderers.open(this, type, store.sourceFile(d.id), null) }
                    r.onSuccess { rd ->
                        try {
                            val pages = rd.pageCount
                            runCatching { Thumbs.save(store.thumbFile(d.id), rd.render(0, 360)) }
                            store.patchDoc(d.id) { it.pages = pages }
                            d.pages = pages
                        } finally { rd.close() }
                    }
                    r.onFailure { e ->
                        val msg = e.message ?: ""
                        if (!msg.contains("암호") && !msg.contains("password", true)) {
                            store.deleteDoc(d.id); errors += "$name: 열 수 없는 파일입니다 ($msg)"; return@onFailure
                        }
                    }
                    if (store.getDoc(d.id) != null) added += d
                } catch (e: Throwable) {
                    errors += "$name: ${e.message}"
                }
            }
            main.post {
                busy.hide()
                reload()
                if (errors.isNotEmpty()) confirm(errors.joinToString("\n"), "확인") {}
                if (openSingle && added.size == 1 && errors.isEmpty()) openDoc(added[0])
                else if (added.size > 1) toast("문서 ${added.size}개를 가져왔습니다")
            }
        }
    }
}

/** 미리보기 그림 저장(JPEG) */
object Thumbs {
    fun save(f: File, bmp: Bitmap) {
        val w = 360
        val b = if (bmp.width > w) Bitmap.createScaledBitmap(bmp, w, maxOf(1, bmp.height * w / bmp.width), true) else bmp
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        tmp.renameTo(f)
    }
}
