package com.masgzy.anything.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 正文只经过定长缓冲区和私有临时文件，不在 Java 堆或 JNI 字符串中拼接整棵树。 */
internal class SafStage(private val output: FileOutputStream) {
    private class WriteFailure(cause: IOException) : IOException(cause)
    private val writer = output.writer(Charsets.UTF_8).buffered(64 * 1024)
    val sources = linkedSetOf<String>()
    val preserve = linkedSetOf<String>()
    var count = 0
        private set
    var unreadable = 0
        private set

    /** 每棵树是一个回滚点。提供器失败只丢弃该树；临时文件写入失败不能继续使用。 */
    suspend fun source(prefix: String, read: suspend () -> Int): Exception? {
        currentCoroutineContext().ensureActive()
        if (prefix in sources || prefix in preserve) return null
        val start = output.channel.position()
        val before = count
        val skipped = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: WriteFailure) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            writer.flush()
            output.channel.truncate(start).position(start)
            count = before
            preserve += prefix
            return e
        }
        writer.flush()
        sources += prefix
        unreadable += skipped
        return null
    }

    fun append(json: String) {
        try {
            writer.write(json)
            writer.write("\n")
        } catch (e: IOException) {
            throw WriteFailure(e)
        }
        count++
    }

    companion object {
        private const val PREFIX = "saf-"
        private const val SUFFIX = ".jsonl"

        /** 仅在本进程首次创建共享引擎前清理上次异常退出遗留的暂存文件。 */
        fun clearAbandoned(directory: File) {
            directory.listFiles()?.forEach { file ->
                val name = file.name
                if (name.startsWith(PREFIX) && name.endsWith(SUFFIX) &&
                    name.removePrefix(PREFIX).removeSuffix(SUFFIX).toULongOrNull() != null && file.isFile
                ) file.delete()
            }
        }

        suspend fun <T> useFile(directory: File, block: suspend (File) -> T): T {
            val file = File(directory, "$PREFIX${System.nanoTime().toULong()}$SUFFIX")
            if (!file.createNewFile()) throw IOException("无法创建目录暂存文件")
            try {
                return block(file)
            } finally {
                file.delete()
            }
        }
    }
}
