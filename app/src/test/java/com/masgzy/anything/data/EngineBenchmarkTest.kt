package com.masgzy.anything.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

class EngineBenchmarkTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun reportsNearestRankLatencyWithoutInventingEmptySamples() {
        val latency = BenchmarkLatency.of((20L downTo 1L).toList())
        assertEquals(BenchmarkLatency(20, 20, 10, 19, 20), latency)
        assertThrows(IllegalArgumentException::class.java) { BenchmarkLatency.of(emptyList()) }
    }

    @Test fun searchArgumentsUseCaseSensitiveNativeWireNames() {
        val query = "安卓基准正文\"\\\n"
        for (content in listOf(false, true)) {
            val arguments = benchmarkSearchArguments(query, content)
            assertEquals(query, arguments["query"])
            assertEquals(if (content) "content" else "name", arguments["tab"])
            // Rust SortKey uses SCREAMING_SNAKE_CASE; lowercase `original` is invalid.
            assertEquals("ORIGINAL", arguments["sort"])
            assertEquals(false, arguments["descending"])
            assertEquals(emptyList<String>(), arguments["extensions"])
            assertEquals(0, arguments["offset"])
            assertEquals(50, arguments["limit"])
        }
    }

    @Test fun generatesOfficeZipWithExpectedContentAndNoUserInput() {
        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(benchmarkDocx(7))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml"), entries.keys)
        assertTrue(entries.getValue("word/document.xml").contains(BENCHMARK_CONTENT_TOKEN))
    }

    @Test fun usesSeparateIndexAndClosesBeforeDeletingOnlyItsOwnFiles() = runBlocking {
        val parent = temporary.newFolder("cache")
        val production = File(parent, "engine_index").apply { mkdir() }
        val sentinel = File(production, "keep").apply { writeText("production") }
        lateinit var owned: File
        var closed = false
        val runner = EngineBenchmarkRunner(parent, "test environment", { index ->
            owned = checkNotNull(index.parentFile)
            assertNotEquals(production.canonicalFile, index.canonicalFile)
            object : FakeBenchmarkEngine() {
                override fun close() { assertTrue(index.exists()); closed = true }
            }
        })
        val result = runner.run(EngineBenchmarkSize.Quick, AtomicBoolean(false))
        assertTrue(result.report, result.completed)
        assertTrue(result.cleaned)
        assertTrue(closed)
        assertFalse(owned.exists())
        assertEquals("production", sentinel.readText())
        assertTrue(result.report.contains("不代表用户真实文档"))
        assertTrue(result.report.contains("成功 12/12"))
        assertTrue(result.report.contains("同词热查询 20 次"))
    }

    @Test fun cancellationKeepsCleanupAndDoesNotStartLaterStages() = runBlocking {
        val parent = temporary.newFolder("cancel-cache")
        val cancelled = AtomicBoolean(false)
        var closed = false
        var extractions = 0
        val engine = object : FakeBenchmarkEngine() {
            override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats {
                cancelled.set(true)
                throw CancellationException("cancelled in native scan")
            }
            override fun extract(name: String, bytes: ByteArray): String { extractions++; return "" }
            override fun close() { closed = true }
        }
        val result = EngineBenchmarkRunner(parent, "test", { engine }).run(EngineBenchmarkSize.Quick, cancelled)
        assertFalse(result.completed)
        assertTrue(result.cleaned)
        assertTrue(closed)
        assertEquals(0, extractions)
        assertTrue(parent.listFiles().orEmpty().isEmpty())
    }

    @Test fun closeFailurePreservesOwnedDirectoryInsteadOfRacingNativeWriter() = runBlocking {
        val parent = temporary.newFolder("close-failure")
        val engine = object : FakeBenchmarkEngine() {
            override fun close() { throw IllegalStateException("writer still running") }
        }
        val result = EngineBenchmarkRunner(parent, "test", { engine }).run(EngineBenchmarkSize.Quick, AtomicBoolean(false))
        assertFalse(result.cleaned)
        assertTrue(parent.listFiles().orEmpty().single().isDirectory)
        assertTrue(result.report.contains("清理未完成"))
    }

    @Test fun mismatchedNativeCountsCannotBeReportedAsCompletedBenchmark() = runBlocking {
        val parent = temporary.newFolder("wrong-stats")
        val engine = object : FakeBenchmarkEngine() {
            override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean) =
                BenchmarkScanStats(3, 3, 3, 0, 0, 0, 0, 1)
        }
        val result = EngineBenchmarkRunner(parent, "test", { engine }).run(EngineBenchmarkSize.Quick, AtomicBoolean(false))
        assertFalse(result.completed)
        assertTrue(result.cleaned)
        assertTrue(result.report.contains("文件数不符"))
    }

    @Test fun alreadyCancelledRunCreatesNoWorkspaceOrNativeHandle() = runBlocking {
        val parent = temporary.newFolder("pre-cancelled")
        val runner = EngineBenchmarkRunner(parent, "test", { error("must not create") })
        val result = runner.run(EngineBenchmarkSize.Quick, AtomicBoolean(true))
        assertFalse(result.completed)
        assertTrue(result.cleaned)
        assertTrue(parent.listFiles().orEmpty().isEmpty())
    }

    @Test fun changedDocumentMustBeReindexedBeforeReportingSuccess() = runBlocking {
        val parent = temporary.newFolder("missing-changed-document")
        var scans = 0
        val engine = object : FakeBenchmarkEngine() {
            override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats {
                val stats = super.scan(root, incremental, cancelled)
                return if (++scans == 3) stats.copy(docsIndexed = 0) else stats
            }
        }
        val result = EngineBenchmarkRunner(parent, "test", { engine }).run(EngineBenchmarkSize.Quick, AtomicBoolean(false))
        assertFalse(result.completed)
        assertTrue(result.cleaned)
        assertTrue(result.report.contains("变更 DOCX 未重新入库"))
    }

    @Test fun structuredCoroutineCancellationAlsoClosesAndCleansBeforeReturning() = runBlocking {
        val parent = temporary.newFolder("coroutine-cancel")
        var closed = false
        val engine = object : FakeBenchmarkEngine() {
            override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats =
                suspendCancellableCoroutine { /* Represents a suspended native completion callback. */ }
            override fun close() { closed = true }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            EngineBenchmarkRunner(parent, "test", { engine }).run(EngineBenchmarkSize.Quick, AtomicBoolean(false))
        }
        job.cancelAndJoin()
        assertTrue(closed)
        assertTrue(parent.listFiles().orEmpty().isEmpty())
    }

    @Test fun workspaceCleanupDeletesNestedSymlinkButNeverItsTarget() {
        val parent = temporary.newFolder("symlink-cache")
        val external = temporary.newFolder("external")
        val sentinel = File(external, "keep").apply { writeText("do not remove") }
        val owned = BenchmarkWorkspace.create(parent)
        java.nio.file.Files.createSymbolicLink(File(owned.corpus, "link").toPath(), external.toPath())
        assertTrue(owned.remove())
        assertEquals("do not remove", sentinel.readText())
    }

    private open class FakeBenchmarkEngine : BenchmarkEngine {
        override val version = "fake only for lifecycle unit tests"
        private var scans = 0
        override suspend fun scan(root: File, incremental: Boolean, cancelled: AtomicBoolean): BenchmarkScanStats {
            scans++
            return when (scans) {
                1 -> BenchmarkScanStats(1000, 1000, 1000, 0, 0, 12, 12, 1)
                2 -> BenchmarkScanStats(1000, 1000, 0, 0, 0, 12, 0, 1)
                else -> BenchmarkScanStats(1000, 1000, 1, 1, 1, 12, 1, 1)
            }
        }
        override fun extract(name: String, bytes: ByteArray) = BENCHMARK_CONTENT_TOKEN
        override fun search(query: String, content: Boolean, cancelled: AtomicBoolean) = BenchmarkSearchResult(12, 12, true)
        override fun close() = Unit
    }
}
