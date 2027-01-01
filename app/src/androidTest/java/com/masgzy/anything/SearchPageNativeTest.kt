package com.masgzy.anything

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.masgzy.anything.rust.RustEngine
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/** 独立句柄和应用可写的缓存目录，不依赖 Android 对系统临时目录的访问权限。 */
@RunWith(AndroidJUnit4::class)
class SearchPageNativeTest {
    @get:Rule val temp = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test
    fun stagedTreeAndFailedSiblingRemainSearchable() {
        val handle = RustEngine.newEngine(1, temp.root.absolutePath)
        try {
            val prefix = "content://provider/tree/A/document"
            val other = "content://provider/tree/AB/document"
            val item = JSONObject().put("name", "文档.pdf").put("kind", "file").put("size", 100).put("mtime", 8)
                .put("path", "$prefix/A%2F1").put("content", "原始正文")
            RustEngine.ingest(handle, "[$item]")
            item.put("path", "$other/AB%2F1").put("content", "新增正文")
            File(temp.root, "saf-1.jsonl").writeText("$item\n")
            val manifest = """{"saf_stage":{"file":"saf-1.jsonl","count":1,"merge":false,
                "sources":["$other"],"preserve":["$prefix"]}}"""
            assertEquals(2L, JSONObject(RustEngine.ingest(handle, manifest)).getLong("indexed"))
            assertEquals(2L, JSONObject(RustEngine.search(handle, "正文", 10)).getLong("total_content"))
        } finally {
            RustEngine.close(handle)
        }
    }

    @Test
    fun cancelledJniRequestDoesNotReturnAnEmptyPageOrCancelTheNextRequest() {
        val handle = RustEngine.newEngine(1, temp.root.absolutePath)
        try {
            RustEngine.addDocumentText(handle, "/d/test.txt", "正文关键词")
            val request = """{"tab":"content","query":"正文关键词","sort":"ORIGINAL",
                "descending":false,"extensions":[],"limit":1,"offset":0}"""
            assertNull(RustEngine.searchPageCancellable(handle, request, AtomicBoolean(true)))
            val next = JSONObject(checkNotNull(RustEngine.searchPageCancellable(handle, request, AtomicBoolean())))
            assertEquals(1L, next.getLong("total"))
            assertEquals("/d/test.txt", next.getJSONArray("hits").getJSONObject(0).getString("path"))
        } finally {
            RustEngine.close(handle)
        }
    }

    @Test
    fun safContentReuseAcrossJni() {
        val handle = RustEngine.newEngine(1, temp.root.absolutePath)
        try {
            val item = """"path":"content://tree/doc","name":"原件.pdf","kind":"file","size":10,"mtime":8"""
            RustEngine.ingest(handle, """[{$item,"content":"山川河流"}]""")
            assertTrue(RustEngine.canReuseSaf(handle, "content://tree/doc", "原件.pdf", 10, 8))
            assertFalse(RustEngine.canReuseSaf(handle, "content://tree/doc", "原件.pdf", 10, 9))
            val result = RustEngine.ingest(handle, """{"saf":[{$item,"reuse_content":true}]}""")
            assertEquals(0L, JSONObject(result).getLong("docs_indexed"))
            assertEquals(1L, JSONObject(RustEngine.search(handle, "山川", 10)).getLong("total_content"))
        } finally {
            RustEngine.close(handle)
        }
    }

    @Test
    fun pageAcrossJniUsesFilteredGlobalOrder() {
        assertEquals(3, RustEngine.abiVersion())
        val handle = RustEngine.newEngine(1, temp.root.absolutePath)
        try {
            RustEngine.ingest(handle, """[
                {"path":"/d/10","name":"报告10.PDF","kind":"file","size":10,"mtime":1},
                {"path":"/d/2","name":"报告2.pdf","kind":"file","size":2,"mtime":1},
                {"path":"/d/1","name":"报告1.jpg","kind":"file","size":1,"mtime":1}
            ]""")
            val request = JSONObject("""{
                "tab":"name","query":"dir:d 报告","sort":"NATURAL_NAME","descending":false,
                "extensions":["pdf"],"limit":1,"offset":0
            }""")
            fun load() = JSONObject(RustEngine.searchPage(handle, request.toString()))
            val first = load()
            assertEquals(2L, first.getLong("total"))
            assertTrue(first.getBoolean("total_exact"))
            assertTrue(first.getBoolean("has_more"))
            assertTrue(first.getLong("elapsed_ms") >= 0)
            assertEquals("报告2.pdf", first.getJSONArray("hits").getJSONObject(0).getString("name"))
            request.put("offset", 1)
            val last = load()
            assertFalse(last.getBoolean("has_more"))
            assertEquals("/d/10", last.getJSONArray("hits").getJSONObject(0).getString("path"))
        } finally {
            RustEngine.close(handle)
        }
    }
}
