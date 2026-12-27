package com.masgzy.anything

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.masgzy.anything.rust.RustEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 独立句柄和空数据目录，不修改应用正在使用的索引。 */
@RunWith(AndroidJUnit4::class)
class SearchPageNativeTest {
    @Test
    fun pageAcrossJniUsesFilteredGlobalOrder() {
        assertEquals(2, RustEngine.abiVersion())
        val handle = RustEngine.newEngine(1, "")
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
