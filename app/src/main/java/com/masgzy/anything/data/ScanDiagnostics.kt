package com.masgzy.anything.data

/** Native scan wall-clock stages, not UI frame timings or aggregate worker CPU time. */
data class ScanDiagnostics(
    val walkMs: Long,
    val parseMs: Long,
    val finalizeMs: Long,
    val attempted: Long,
    val failed: Long,
    val skipped: Long,
    val reused: Long,
    val indexed: Long,
) {
    fun report(): String =
        "遍历 ${walkMs} ms · 正文 ${parseMs} ms · 收尾 ${finalizeMs} ms\n" +
            "尝试 $attempted · 入库 $indexed · 复用 $reused · 无正文/失败 $failed · 退避 $skipped\n" +
            "正文阶段含解析、分词和批量提交；退避不是成功收录，文件变化或重建会重试。异步快照落盘不在收尾计时内。"
}
