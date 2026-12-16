package kr.docink.app

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * 앱 내부 저장소(파일)에 문서·필기·폴더를 보관한다.
 *
 *   files/docs/<id>/source     원본 문서
 *   files/docs/<id>/meta.json  목록용 정보
 *   files/docs/<id>/ink.json   필기 (웹 버전과 같은 형식)
 *   files/docs/<id>/thumb.jpg  첫 페이지 미리보기
 *   files/folders.json         폴더 목록
 *
 * 백업 파일은 웹 버전 doc-ink 와 같은 JSON 형식이라 서로 옮길 수 있다.
 */
class Store(context: Context) {
    private val root = File(context.filesDir, "docs").apply { mkdirs() }
    private val foldersFile = File(context.filesDir, "folders.json")

    data class Doc(
        val id: String,
        var name: String,
        val type: String, // "hwp" | "pdf"
        val size: Long,
        val addedAt: Long,
        var openedAt: Long,
        var inkedAt: Long = 0,
        var pages: Int = 0,
        var inkPages: Int = 0,
        var lastPage: Int = 0,
        var zoom: Float = 1f,
        var folder: String = "",
        var checked: Int = 0, // 확인 표시한 쪽 수
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("type", type).put("size", size)
            .put("addedAt", addedAt).put("openedAt", openedAt).put("inkedAt", inkedAt)
            .put("pages", pages).put("inkPages", inkPages).put("lastPage", lastPage)
            .put("zoom", zoom.toDouble()).put("folder", folder).put("checked", checked)

        companion object {
            fun fromJson(o: JSONObject): Doc? {
                val id = o.optString("id"); val name = o.optString("name"); val type = o.optString("type")
                if (id.isEmpty() || !id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || name.isEmpty() || type !in setOf("hwp", "pdf")) return null
                return Doc(
                    id = id, name = name, type = type, size = o.optLong("size"),
                    addedAt = o.optLong("addedAt", System.currentTimeMillis()),
                    openedAt = o.optLong("openedAt", System.currentTimeMillis()),
                    inkedAt = o.optLong("inkedAt"), pages = o.optInt("pages"), inkPages = o.optInt("inkPages"),
                    lastPage = o.optInt("lastPage"), zoom = o.optDouble("zoom", 1.0).toFloat().takeIf { it.isFinite() && it > 0 } ?: 1f,
                    folder = o.optString("folder"), checked = o.optInt("checked"),
                )
            }
        }
    }

    data class Folder(val id: String, var name: String, val createdAt: Long)

    private fun dir(id: String) = File(root, id)
    fun sourceFile(id: String) = File(dir(id), "source")
    fun thumbFile(id: String) = File(dir(id), "thumb.jpg")
    private fun metaFile(id: String) = File(dir(id), "meta.json")
    private fun inkFile(id: String) = File(dir(id), "ink.json")
    private fun extrasFile(id: String) = File(dir(id), "extras.json")

    // ---------- 문서 ----------
    @Synchronized
    fun listDocs(): List<Doc> = (root.listFiles() ?: emptyArray()).mapNotNull { d ->
        runCatching { Doc.fromJson(JSONObject(File(d, "meta.json").readText())) }.getOrNull()
            ?.takeIf { File(d, "source").exists() }
    }

    @Synchronized
    fun getDoc(id: String): Doc? = runCatching { Doc.fromJson(JSONObject(metaFile(id).readText())) }.getOrNull()

    @Synchronized
    fun putDoc(doc: Doc) {
        dir(doc.id).mkdirs()
        atomicWrite(metaFile(doc.id), doc.toJson().toString())
    }

    /** 일부만 고친다(동시에 여러 곳에서 불려도 안전) */
    @Synchronized
    fun patchDoc(id: String, f: (Doc) -> Unit) {
        val d = getDoc(id) ?: return
        f(d)
        putDoc(d)
    }

    fun newId(): String = "d" + java.lang.Long.toString(System.currentTimeMillis(), 36) +
        java.lang.Long.toString((Math.random() * 1e9).toLong(), 36).take(5)

    /** 원본을 저장하고 문서를 만든다 */
    fun addDoc(name: String, type: String, input: InputStream, folder: String): Doc {
        val id = newId()
        dir(id).mkdirs()
        val f = sourceFile(id)
        input.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        val now = System.currentTimeMillis()
        val doc = Doc(id, name, type, f.length(), now, now, folder = folder)
        putDoc(doc)
        return doc
    }

    @Synchronized
    fun deleteDoc(id: String) {
        dir(id).deleteRecursively()
    }

    // ---------- 필기 ----------
    fun readInk(id: String): JSONObject =
        runCatching { JSONObject(inkFile(id).readText()) }.getOrElse { JSONObject() }

    fun writeInk(id: String, pages: JSONObject) {
        if (!dir(id).exists()) return
        atomicWrite(inkFile(id), pages.toString())
    }

    /** 메모·쪽 확인·큐 */
    fun readExtras(id: String): JSONObject =
        runCatching { JSONObject(extrasFile(id).readText()) }.getOrElse { JSONObject() }

    fun writeExtras(id: String, o: JSONObject) {
        if (!dir(id).exists()) return
        atomicWrite(extrasFile(id), o.toString())
    }

    // ---------- 폴더 ----------
    @Synchronized
    fun listFolders(): List<Folder> = runCatching {
        val a = JSONArray(foldersFile.readText())
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val id = o.optString("id"); val name = o.optString("name")
            if (id.isEmpty() || name.isEmpty()) null else Folder(id, name, o.optLong("createdAt"))
        }
    }.getOrElse { emptyList() }.sortedBy { it.name }

    @Synchronized
    fun saveFolders(list: List<Folder>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("createdAt", it.createdAt)) }
        atomicWrite(foldersFile, a.toString())
    }

    fun addFolder(name: String): Folder {
        val f = Folder("f" + java.lang.Long.toString(System.currentTimeMillis(), 36), name.take(60), System.currentTimeMillis())
        saveFolders(listFolders() + f)
        return f
    }

    fun renameFolder(id: String, name: String) =
        saveFolders(listFolders().map { if (it.id == id) it.copy(name = name.take(60)) else it })

    /** 폴더를 지우면 안의 문서는 "폴더 없음"으로 옮긴다 */
    fun deleteFolder(id: String) {
        listDocs().filter { it.folder == id }.forEach { d -> patchDoc(d.id) { it.folder = "" } }
        saveFolders(listFolders().filter { it.id != id })
    }

    // ---------- 백업 (웹 버전과 같은 형식) ----------
    fun exportBackup(ids: Collection<String>?, out: OutputStream) {
        val docs = listDocs().filter { ids == null || it.id in ids }
        val used = docs.map { it.folder }.toSet()
        val w = out.bufferedWriter()
        w.write("{\"app\":\"doc-ink\",\"version\":1,\"exportedAt\":${System.currentTimeMillis()},\"folders\":")
        val fa = JSONArray()
        listFolders().filter { ids == null || it.id in used }.forEach {
            fa.put(JSONObject().put("id", it.id).put("name", it.name).put("createdAt", it.createdAt))
        }
        w.write(fa.toString())
        w.write(",\"docs\":[")
        docs.forEachIndexed { i, d ->
            if (i > 0) w.write(",")
            w.write("{\"doc\":"); w.write(d.toJson().toString())
            w.write(",\"file\":\"")
            w.write(Base64.encodeToString(sourceFile(d.id).readBytes(), Base64.NO_WRAP))
            w.write("\",\"ink\":"); w.write(readInk(d.id).toString())
            w.write(",\"extras\":"); w.write(readExtras(d.id).toString()); w.write("}")
        }
        w.write("]}")
        w.flush()
    }

    /** 같은 id 문서가 있으면 필기를 백업 쪽으로 덮어쓴다. 반환: 가져온 문서 수 */
    fun importBackup(text: String): Int {
        val data = JSONObject(text)
        require(data.optString("app") == "doc-ink") { "doc-ink 백업 파일이 아니에요" }
        val fmap = HashMap<String, String>()
        val folders = listFolders().toMutableList()
        data.optJSONArray("folders")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val id = o.optString("id"); val name = o.optString("name")
                if (id.isEmpty() || name.isEmpty()) continue
                val same = folders.find { it.id == id || it.name == name }
                if (same != null) fmap[id] = same.id
                else { folders += Folder(id, name.take(60), o.optLong("createdAt", System.currentTimeMillis())); fmap[id] = id }
            }
        }
        saveFolders(folders)
        var n = 0
        val docs = data.optJSONArray("docs") ?: return 0
        for (i in 0 until docs.length()) {
            val item = docs.optJSONObject(i) ?: continue
            val d = Doc.fromJson(item.optJSONObject("doc") ?: continue) ?: continue
            val file = item.optString("file")
            dir(d.id).mkdirs()
            if (file.isNotEmpty()) sourceFile(d.id).writeBytes(Base64.decode(file, Base64.DEFAULT))
            if (!sourceFile(d.id).exists()) continue
            d.folder = fmap[d.folder] ?: ""
            putDoc(d)
            item.optJSONObject("ink")?.let { writeInk(d.id, it) }
            item.optJSONObject("extras")?.let { writeExtras(d.id, it) }
            thumbFile(d.id).delete()
            n++
        }
        return n
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }
}
