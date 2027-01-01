package com.masgzy.anything.data

import org.junit.Assert.assertTrue
import org.junit.Test

class ScanDiagnosticsTest {
    @Test fun distinguishesWrittenReusedAndDeferredDocuments() {
        val report = ScanDiagnostics(10, 20, 3, 4, 1, 2, 85, 3).report()
        assertTrue(report.contains("遍历 10 ms · 正文 20 ms · 收尾 3 ms"))
        assertTrue(report.contains("尝试 4 · 入库 3 · 复用 85 · 无正文/失败 1 · 退避 2"))
        assertTrue(report.contains("退避不是成功收录"))
        assertTrue(report.contains("异步快照"))
    }
}
