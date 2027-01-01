package com.masgzy.anything.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/**
 * SAF 目录管理（「目录」tab 的数据通道）。
 *
 * 授权闭环参照 NPatch（GPL-3.0，见 README 致谢）：
 * 裸 [Intent.ACTION_OPEN_DOCUMENT_TREE] 选择 → 回调里
 * [takePersistableUriPermission]（READ）→ uri 字符串进
 * SharedPreferences（AppSettings.searchDirs）；重启后不集中校验，
 * 而是「用时重取权限 + exists() 探测」，失败即视为授权过期。
 *
 * 与 NPatch 的单输出目录不同，这里支持多目录，且要回答两个它没有的问题：
 *  1. treeUri 能否映射回物理路径（可映射且已授所有文件访问时，
 *     直接走引擎 StartScan 常规 File 遍历，快一个数量级）；
 *  2. 不可映射时，每个目录查询一次元数据，完成遍历后再提交给引擎。
 */
object SafDirs {

    /** 防止提供器返回无界的目录树。超过上限不能提交残缺的替换清单。 */
    const val MAX_ENTRIES = 80_000

    /** 可全文抽取的扩展名（与引擎解析分发对齐：内置 OOXML/PDF + 宿主旧版 Office）。 */
    private val DOC_EXTS = setOf("docx", "pptx", "xlsx", "pdf", "doc", "xls", "ppt", "wps")

    // ---- 授权生命周期 ----

    /** 重取持久化授权（NPatch 同款「用时重取」）。false = 系统已回收授权。 */
    fun retake(context: Context, uriStr: String): Boolean = try {
        context.contentResolver.takePersistableUriPermission(Uri.parse(uriStr), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** 授权是否仍有效：权限可重取 + 目录仍存在（被删/被移走 → 失效）。 */
    fun isValid(context: Context, uriStr: String): Boolean = runCatching {
        val uri = Uri.parse(uriStr)
        if (!retake(context, uriStr)) return false
        DocumentFile.fromTreeUri(context, uri)?.exists() == true
    }.getOrDefault(false)

    /** 释放授权并从持久化列表语义上移除（UI 删除动作）。 */
    fun release(context: Context, uriStr: String) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriStr),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    // ---- treeUri → 物理路径映射 ----

    /**
     * 尝试把 tree URI 映射为物理路径。ExternalStorageProvider 的树形
     * documentId 形如 "primary:Download/App"，主存储可还原为
     * /storage/emulated/0/Download/App；其余卷（外置 SD 卡等）返回 null，
     * 走 SAF 遍历通道。
     */
    fun treeToPath(context: Context, uriStr: String): String? = runCatching {
        val uri = Uri.parse(uriStr)
        if (uri.authority != "com.android.externalstorage.documents") return@runCatching null
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val sep = docId.indexOf(':')
        if (sep <= 0) return@runCatching null
        val volume = docId.substring(0, sep)
        val rel = docId.substring(sep + 1)
        if (volume != "primary") return@runCatching null
        val base = Environment.getExternalStorageDirectory() ?: return@runCatching null
        if (rel.isEmpty()) base.absolutePath
        else "${base.absolutePath}/$rel"
    }.getOrNull()

    /** 目录展示名：树 id 尾段（"primary:" 根 → 主存储）。 */
    fun displayName(uriStr: String): String = runCatching {
        val docId = DocumentsContract.getTreeDocumentId(Uri.parse(uriStr))
        val sep = docId.indexOf(':')
        val rel = if (sep >= 0) docId.substring(sep + 1) else docId
        rel.substringAfterLast('/').ifEmpty { "主存储" }
    }.getOrDefault(uriStr)

    /** 相对路径（用于列表副标题），如 Download/App。 */
    fun subPath(uriStr: String): String = runCatching {
        val docId = DocumentsContract.getTreeDocumentId(Uri.parse(uriStr))
        val sep = docId.indexOf(':')
        if (sep >= 0) docId.substring(sep + 1).ifEmpty { "（根目录）" } else docId
    }.getOrDefault("")

    // ---- SAF 遍历 → Ingest 条目 ----

    class SyncFailure(message: String) : Exception(message)
    data class Feed(val json: String, val unreadable: Int, val failed: List<String>)

    private val columns = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
    )

    /** 一次查询取齐当前目录所有条目的元数据；不为每个文件再跨进程查询 4–5 次。 */
    suspend fun collectEntries(
        context: Context,
        uriStrs: List<String>,
        file: File,
        extractDoc: (name: String, data: ByteArray) -> String?,
        canReuse: ((String, String, Long, Long) -> Boolean)? = null,
        merge: Boolean = false,
        onProgress: (Int) -> Unit = {},
    ): Feed = file.outputStream().use { output ->
        val stage = SafStage(output)
        val failed = mutableListOf<String>()
        val coroutine = currentCoroutineContext()
        for (uriStr in uriStrs) {
            coroutine.ensureActive()
            val tree = Uri.parse(uriStr)
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            // 与 buildDocumentUriUsingTree 完全同源。不能直接 startsWith(treeUri)，A 会误匹配 AB。
            val prefix = DocumentsContract.buildDocumentUriUsingTree(tree, rootId).toString().substringBeforeLast('/')
            val error = stage.source(prefix) {
                if (!isValid(context, uriStr)) throw SyncFailure("授权已失效，请重新添加")
                collectTree(context, tree, rootId, stage, extractDoc, canReuse, onProgress)
            }
            if (error != null) {
                val reason = (error as? SyncFailure)?.message ?: "无法读取，请检查授权或文件提供器"
                failed += "${displayName(uriStr)}：$reason"
            }
            onProgress(stage.count)
        }
        coroutine.ensureActive()
        if (stage.sources.isEmpty()) throw SyncFailure(failed.firstOrNull() ?: "没有可同步的目录")
        val manifest = JSONObject().put("file", file.name).put("merge", merge).put("count", stage.count)
            .put("sources", JSONArray(stage.sources)).put("preserve", JSONArray(stage.preserve))
        Feed(JSONObject().put("saf_stage", manifest).toString(), stage.unreadable, failed)
    }

    private suspend fun collectTree(
        context: Context, tree: Uri, rootId: String, stage: SafStage,
        extractDoc: (String, ByteArray) -> String?, canReuse: ((String, String, Long, Long) -> Boolean)?,
        onProgress: (Int) -> Unit,
    ): Int {
        val coroutine = currentCoroutineContext()
        var unreadable = 0
        val visited = hashSetOf(rootId)
        val queue = ArrayDeque<String>()
        queue.add(rootId)
        while (queue.isNotEmpty()) {
            coroutine.ensureActive()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, queue.removeFirst())
            val cursor = context.contentResolver.query(children, columns, null, null, null)
                ?: throw SyncFailure("无法读取授权目录，请检查文件提供器后重试")
            cursor.use {
                if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) || it.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                    throw SyncFailure("文件提供器未返回完整清单，请稍后重试")
                }
                val idCol = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val nameCol = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val mimeCol = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val sizeCol = it.getColumnIndex(Document.COLUMN_SIZE)
                val timeCol = it.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (it.moveToNext()) {
                    coroutine.ensureActive()
                    val id = it.getString(idCol)?.takeIf(String::isNotEmpty) ?: throw SyncFailure("目录条目缺少标识，请稍后重试")
                    val name = it.getString(nameCol)?.takeIf(String::isNotEmpty) ?: throw SyncFailure("目录条目缺少名称，请稍后重试")
                    val folder = it.getString(mimeCol) == Document.MIME_TYPE_DIR
                    if (!visited.add(id)) continue
                    if (stage.count >= MAX_ENTRIES) throw SyncFailure("授权目录超过 $MAX_ENTRIES 项，请缩小范围后重试")
                    val size = if (sizeCol < 0 || it.isNull(sizeCol)) 0L else it.getLong(sizeCol)
                    val mtime = if (timeCol < 0 || it.isNull(timeCol)) 0L else it.getLong(timeCol)
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    val path = uri.toString()
                    val obj = JSONObject().put("path", path).put("name", name)
                        .put("size", size).put("mtime", mtime).put("kind", if (folder) "folder" else "file")
                    if (folder) queue.add(id)
                    else if (size in 1..SafDocument.MAX_BYTES && name.substringAfterLast('.', "").lowercase() in DOC_EXTS) {
                        if (mtime > 0 && canReuse?.invoke(path, name, size, mtime) == true) {
                            obj.put("reuse_content", true)
                        } else {
                            val bytes = try {
                                context.contentResolver.openInputStream(uri)?.use { stream -> SafDocument.read(stream, size) }
                            } catch (_: IOException) { null }
                            coroutine.ensureActive()
                            if (bytes == null) unreadable++ else {
                                val text = extractDoc(name, bytes)
                                if (!text.isNullOrEmpty()) obj.put("content", text)
                            }
                        }
                    }
                    stage.append(obj.toString())
                    if (stage.count % 100 == 0) onProgress(stage.count)
                }
            }
        }
        return unreadable
    }
}
