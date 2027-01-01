package com.masgzy.anything

import androidx.test.platform.app.InstrumentationRegistry
import com.masgzy.anything.data.EngineBenchmarkSize
import com.masgzy.anything.data.benchmarkSearchArguments
import com.masgzy.anything.data.runAndroidEngineBenchmark
import com.masgzy.anything.rust.RustEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Runs inside Android, not Ubuntu/JVM: validates the packaged JNI and actual filesystem/parser. */
class EngineBenchmarkAndroidTest {
    @Test fun benchmarkSearchPayloadIsAcceptedByRealNativeEngine() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "benchmark-search-contract-${UUID.randomUUID()}")
        check(directory.mkdir())
        val handle = RustEngine.newEngine(1, directory.absolutePath)
        try {
            check(handle != 0L)
            for (content in listOf(false, true)) {
                val request = JSONObject(benchmarkSearchArguments("安卓\"\\\n基准", content))
                assertEquals("ORIGINAL", request.getString("sort"))
                assertEquals(0, request.getJSONArray("extensions").length())
                val response = RustEngine.searchPageCancellable(handle, request.toString(), AtomicBoolean(false))
                val page = JSONObject(checkNotNull(response))
                assertEquals(0, page.getJSONArray("hits").length())
                assertEquals(0L, page.getLong("total"))
            }
        } finally {
            RustEngine.close(handle)
            assertTrue(directory.deleteRecursively())
        }
    }

    @Test fun realJniBenchmarkUsesPrivateHandleAndLeavesAnotherLiveIndexUntouched() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sentinelDirectory = File(context.cacheDir, "benchmark-sentinel-${UUID.randomUUID()}")
        check(sentinelDirectory.mkdir())
        val handle = RustEngine.newEngine(1, sentinelDirectory.absolutePath)
        try {
            val before = JSONObject(RustEngine.stats(handle))
            val result = runAndroidEngineBenchmark(context, EngineBenchmarkSize.Quick, AtomicBoolean(false)) {}
            assertTrue(result.report, result.completed)
            assertTrue(result.report, result.cleaned)
            assertTrue(result.report.contains("成功 12/12"))
            assertTrue(result.report.contains("无变更增量"))
            assertTrue(result.report.contains("少量变更增量"))
            val after = JSONObject(RustEngine.stats(handle))
            // finished_at is generated on each stats() call, not the timestamp of a mutation.
            listOf("files", "indexed", "added", "updated", "removed", "docs_indexed", "external").forEach { key ->
                assertEquals(key, before.getLong(key), after.getLong(key))
            }
        } finally {
            RustEngine.close(handle)
            assertTrue(sentinelDirectory.deleteRecursively())
        }
    }

    @Test fun cancellationAfterNativeIndexingCleansPrivateCorpusAndIndex() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun ownedDirectories() = context.cacheDir.listFiles().orEmpty()
            .filter { it.name.startsWith("engine-benchmark-") }.map { it.name }.toSet()
        val before = ownedDirectories()
        val cancelled = AtomicBoolean(false)
        val result = runAndroidEngineBenchmark(context, EngineBenchmarkSize.Quick, cancelled) { stage ->
            if (stage == "单独测量 DOCX 字节解析") cancelled.set(true)
        }
        assertFalse(result.report, result.completed)
        assertTrue(result.report, result.cleaned)
        assertTrue(result.report.contains("已取消"))
        assertEquals(before, ownedDirectories())
    }
}
