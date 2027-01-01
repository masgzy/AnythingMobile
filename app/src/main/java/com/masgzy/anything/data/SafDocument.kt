package com.masgzy.anything.data

import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 不依赖提供器的 available()，也不允许 readBytes() 按实际流长度无限扩容。 */
internal object SafDocument {
    const val MAX_BYTES = 20L * 1024 * 1024
    private const val CHUNK = 64 * 1024

    /** 只接受长度与目录元数据一致的完整文档；多读一个字节检查低报，绝不解析截断正文。 */
    suspend fun read(stream: InputStream, expected: Long): ByteArray? {
        if (expected !in 1..MAX_BYTES) return null
        val context = currentCoroutineContext()
        context.ensureActive()
        val data = ByteArray(expected.toInt())
        var offset = 0
        while (offset < data.size) {
            context.ensureActive()
            val read = stream.read(data, offset, minOf(CHUNK, data.size - offset))
            if (read <= 0) return null
            offset += read
        }
        context.ensureActive()
        return if (stream.read() == -1) data else null
    }
}
