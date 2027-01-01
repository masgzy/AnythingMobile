package com.masgzy.anything.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil

/** Controlled inputs, never a claim about the user's actual document corpus. */
internal enum class EngineBenchmarkSize(val label: String, val files: Int, val documents: Int, val reserveBytes: Long) {
    Quick("快速", 1_000, 12, 32L * 1024 * 1024),
    Standard("标准", 12_000, 90, 192L * 1024 * 1024),
}

internal data class BenchmarkScanStats(
    val files: Long,
    val indexed: Long,
    val added: Long,
    val updated: Long,
    val removed: Long,
    val docsFound: Long,
    val docsIndexed: Long,
    val durationMs: Long,
    val cancelled: Boolean = false,
    val details: String = "",
)

internal data class BenchmarkSearchResult(val returned: Int, val total: Long, val exact: Boolean)

/** Keep the benchmark on the same case-sensitive JNI wire enums as production search. */
internal fun benchmarkSearchArguments(query: String, content: Boolean): Map<String, Any> = linkedMapOf(
    "query" to query,
    "tab" to (if (content) SearchTab.CONTENT else SearchTab.NAME).wireName,
    "sort" to SearchSortKey.ORIGINAL.name,
    "descending" to false,
    "extensions" to emptyList<String>(),
    "offset" to 0,
    "limit" to 50,
)

/** All methods refer to one privately owned handle. No EngineRepository dependency is allowed. */
internal interface BenchmarkEngine {
    val version: String
    suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats
    fun extract(name: String, bytes: ByteArray): String
    fun search(query: String, content: Boolean, cancelled: AtomicBoolean): BenchmarkSearchResult
    /** Must cancel/join native work and wait for snapshot writes before returning. */
    fun close()
}

internal data class BenchmarkLatency(val count: Int, val firstNs: Long, val p50Ns: Long, val p95Ns: Long, val maxNs: Long) {
    companion object {
        fun of(values: List<Long>): BenchmarkLatency {
            require(values.isNotEmpty() && values.all { it >= 0 })
            val sorted = values.sorted()
            return BenchmarkLatency(values.size, values.first(), sorted[ceil(sorted.size * .5).toInt() - 1],
                sorted[ceil(sorted.size * .95).toInt() - 1], sorted.last())
        }
    }
}

internal data class EngineBenchmarkResult(val report: String, val completed: Boolean, val cleaned: Boolean)

/** A unique sibling of the production data directory, never an existing directory or a scan root. */
internal class BenchmarkWorkspace private constructor(val directory: File) {
    val corpus = File(directory, "corpus")
    val index = File(directory, "index")

    fun remove(): Boolean {
        // Defense in depth: reject replacement symlinks or a changed parent before recursive removal.
        if (directory.canonicalFile != directory.absoluteFile || directory.parentFile?.canonicalFile != parent) return false
        fun removeWithoutFollowingLinks(file: File): Boolean {
            if (file.canonicalFile != file.absoluteFile) return file.delete()
            if (file.isDirectory) {
                val children = file.listFiles() ?: return false
                if (!children.map(::removeWithoutFollowingLinks).all { it }) return false
            }
            return file.delete()
        }
        return removeWithoutFollowingLinks(directory)
    }

    private val parent = checkNotNull(directory.parentFile).canonicalFile

    companion object {
        fun create(parent: File): BenchmarkWorkspace {
            check(parent.isDirectory || parent.mkdirs()) { "无法创建测试缓存目录" }
            val canonicalParent = parent.canonicalFile
            val directory = File(canonicalParent, "engine-benchmark-${UUID.randomUUID()}")
            check(directory.mkdir()) { "无法创建独立测试目录" }
            return BenchmarkWorkspace(directory).also { owned ->
                if (!owned.corpus.mkdir() || !owned.index.mkdir()) {
                    owned.remove()
                    error("无法创建测试子目录")
                }
            }
        }
    }
}

internal const val BENCHMARK_CONTENT_TOKEN = "安卓基准正文"

/** Minimal valid OOXML generated locally, without copyrighted/user-provided document content. */
internal fun benchmarkDocx(number: Int): ByteArray {
    val body = buildString {
        repeat(64) { append("<w:p><w:r><w:t>$BENCHMARK_CONTENT_TOKEN 合同会议记录 $number 第 $it 段。Controlled Android benchmark document.</w:t></w:r></w:p>") }
    }
    val entries = linkedMapOf(
        "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""",
        "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
        "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr/></w:body></w:document>""",
    )
    return ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }.toByteArray()
}

/**
 * Runs on the caller's worker dispatcher. All timings use the monotonic clock, include JNI and
 * host response decoding, and exclude corpus creation. Cancellation never abandons native cleanup.
 */
internal class EngineBenchmarkRunner(
    private val cacheDirectory: File,
    private val environment: String,
    private val createEngine: (File) -> BenchmarkEngine,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    suspend fun run(
        size: EngineBenchmarkSize,
        cancelled: AtomicBoolean,
        progress: (String) -> Unit = {},
    ): EngineBenchmarkResult {
        val lines = mutableListOf(environment, "Android 本机 JNI 引擎基准 · ${size.label}",
            "受控样本：${size.files} 个文件（含 ${size.documents} 个生成 DOCX）；不代表用户真实文档、PDF、旧版 Office 或 SAF 性能。")
        var workspace: BenchmarkWorkspace? = null
        var engine: BenchmarkEngine? = null
        var completed = false
        var cleaned = true
        var externallyCancelled: CancellationException? = null
        suspend fun checkpoint() {
            currentCoroutineContext().ensureActive()
            if (cancelled.get()) throw CancellationException("用户取消")
        }
        suspend fun stage(label: String) { checkpoint(); progress(label) }
        suspend fun scan(label: String, incremental: Boolean): BenchmarkScanStats {
            stage(label)
            val start = nanoTime()
            val stats = checkNotNull(engine).scan(checkNotNull(workspace).corpus, incremental, cancelled)
            val elapsed = nanoTime() - start
            check(!stats.cancelled) { "$label：引擎提前取消" }
            lines += "$label：宿主 ${ms(elapsed)} ms / 引擎 ${stats.durationMs} ms；遍历 ${stats.files}，现存 ${stats.indexed}，新增 ${stats.added} / 更新 ${stats.updated} / 删除 ${stats.removed}；文档候选 ${stats.docsFound} / 本轮入库 ${stats.docsIndexed}${stats.details}"
            return stats
        }
        try {
            stage("准备独立临时样本")
            check(cacheDirectory.usableSpace >= size.reserveBytes) { "可用空间不足，需至少 ${size.reserveBytes / 1024 / 1024} MiB 余量" }
            val ownedWorkspace = BenchmarkWorkspace.create(cacheDirectory)
            workspace = ownedWorkspace
            val root = ownedWorkspace.corpus
            var bytes = 0L
            repeat(size.files - size.documents) { i ->
                checkpoint()
                val dir = File(root, "group-${i % 40}").apply { check(isDirectory || mkdir()) }
                val data = "Android benchmark metadata sample $i".toByteArray()
                File(dir, "bench-file-$i.dat").writeBytes(data)
                bytes += data.size
            }
            repeat(size.documents) { i ->
                checkpoint()
                val data = benchmarkDocx(i)
                File(root, "bench-document-$i.docx").writeBytes(data)
                bytes += data.size
            }
            lines += "已生成 ${size.files} 文件，源数据 $bytes 字节（不含文件系统块、索引和快照占用）；索引工作线程上限 2。"
            stage("创建独立 RustEngine")
            val openStart = nanoTime()
            val ownedEngine = createEngine(ownedWorkspace.index)
            engine = ownedEngine
            lines += "引擎 ${ownedEngine.version}；独立句柄初始化 ${ms(nanoTime() - openStart)} ms"
            val full = scan("首次文件与全文建索引", false)
            check(full.files == size.files.toLong() && full.indexed == size.files.toLong()) { "首次文件数不符，结果不完整" }
            check(full.docsIndexed == size.documents.toLong()) { "DOCX 入库数量不符，不能报告为成功" }

            stage("单独测量 DOCX 字节解析")
            val parsing = mutableListOf<Long>()
            var parsed = 0
            var characters = 0L
            // Load each input before the timer; extractDoc itself includes JNI and native temporary I/O.
            repeat(size.documents) { i ->
                checkpoint()
                val data = File(root, "bench-document-$i.docx").readBytes()
                val start = nanoTime()
                val text = ownedEngine.extract("bench-document-$i.docx", data)
                parsing += nanoTime() - start
                if (text.contains(BENCHMARK_CONTENT_TOKEN)) parsed++
                characters += text.length
            }
            lines += "独立 DOCX 解析：成功 $parsed/${size.documents}，返回 $characters UTF-16 字符；总计 ${ms(parsing.sum())} ms；${latency(BenchmarkLatency.of(parsing))}"
            check(parsed == size.documents) { "DOCX 解析验证失败" }

            val unchanged = scan("无变更增量", true)
            check(unchanged.added == 0L && unchanged.updated == 0L && unchanged.removed == 0L && unchanged.docsIndexed == 0L) { "无变更增量出现重新入库或变更" }
            stage("在临时样本中增加、修改、删除各 1 项")
            File(root, "bench-added.dat").writeText("new controlled sample")
            // Size changes avoid dependence on filesystem mtime granularity.
            File(root, "bench-document-0.docx").appendBytes(byteArrayOf(0, 0, 0, 0))
            check(File(root, "group-0/bench-file-0.dat").delete()) { "无法删除测试样本" }
            val changed = scan("少量变更增量（各 1 项）", true)
            check(changed.added == 1L && changed.updated == 1L && changed.removed == 1L && changed.indexed == size.files.toLong()) { "少量变更计数不符" }
            check(changed.docsIndexed == 1L) { "变更 DOCX 未重新入库" }

            for (content in listOf(false, true)) {
                stage(if (content) "正文分页搜索" else "文件名分页搜索")
                val query = if (content) BENCHMARK_CONTENT_TOKEN else "bench-file"
                val timings = mutableListOf<Long>()
                var result: BenchmarkSearchResult? = null
                repeat(21) {
                    checkpoint()
                    val start = nanoTime()
                    result = ownedEngine.search(query, content, cancelled)
                    timings += nanoTime() - start
                    check(checkNotNull(result).returned > 0) { "搜索没有返回预期命中" }
                }
                val page = checkNotNull(result)
                lines += "${if (content) "正文" else "名称"}搜索（limit=50，首轮 1 次 + 同词热查询 20 次）：首轮 ${ms(timings.first())} ms；热查询 ${latency(BenchmarkLatency.of(timings.drop(1)))}；末次返回 ${page.returned} / 总数${if (page.exact) "" else "下界"} ${page.total}"
            }
            checkpoint()
            completed = true
        } catch (e: CancellationException) {
            lines += "已取消：未完成的阶段不计为成功。"
            // A UI cancel token returns a partial report; structured coroutine cancellation propagates.
            if (!currentCoroutineContext().isActive) externallyCancelled = e
        } catch (e: Exception) {
            lines += "测试未完成：${e.message ?: e.javaClass.simpleName}"
        } catch (e: LinkageError) {
            lines += "JNI 不可用：${e.javaClass.simpleName}；请确认 APK 包含设备 ABI 的 libanything.so。"
        } finally {
            withContext(NonCancellable) {
                progress("释放独立引擎并清理临时目录")
                var closed = true
                try { engine?.close() } catch (_: Exception) { closed = false } catch (_: LinkageError) { closed = false }
                // Never remove an index that may still be owned by a native writer.
                cleaned = if (closed) workspace?.let { runCatching { it.remove() }.getOrDefault(false) } ?: true else false
                lines += if (cleaned) "测试资源已释放，临时样本和索引已清理。" else "清理未完成：为避免与原生写入竞争已保留测试缓存，不影响生产索引。"
            }
        }
        externallyCancelled?.let { throw it }
        lines += "说明：扫描计时到完成回调，异步快照落盘可能延至下一次扫描/最终关闭；解析计时含 JNI 与引擎临时文件 I/O，不含样本生成；搜索是相同词的缓存热查询，不是冷启动磁盘基准。"
        return EngineBenchmarkResult(lines.joinToString("\n"), completed, cleaned)
    }
}

private fun ms(ns: Long): String = String.format(Locale.ROOT, "%.2f", ns / 1_000_000.0)
private fun latency(value: BenchmarkLatency): String = "${value.count} 次 P50 ${ms(value.p50Ns)} / P95 ${ms(value.p95Ns)} / 最慢 ${ms(value.maxNs)} ms"
