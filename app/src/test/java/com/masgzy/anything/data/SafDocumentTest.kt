package com.masgzy.anything.data

import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafDocumentTest {
    @Test fun shortReadsAreCombinedWithoutUsingAvailable() = runBlocking {
        val data = ByteArray(150_001) { it.toByte() }
        val stream = object : ByteArrayInputStream(data) {
            override fun available(): Int = error("提供器的 available() 不可信")
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(509, len))
        }
        assertArrayEquals(data, SafDocument.read(stream, data.size.toLong()))
    }

    @Test fun refusesTruncationAndStopsAfterOneExcessByte() = runBlocking {
        val stream = ByteArrayInputStream(ByteArray(100))
        assertNull(SafDocument.read(stream, 7))
        assertEquals(92, stream.available())
        assertNull(SafDocument.read(stream, 100))
        val unopened = object : InputStream() { override fun read(): Int = error("不应读取") }
        for (size in listOf(-1L, 0L, SafDocument.MAX_BYTES + 1, Long.MAX_VALUE)) {
            assertNull(SafDocument.read(unopened, size))
        }
    }

    @Test fun cancellationIsObservedBetweenChunks() = runBlocking {
        var calls = 0
        val job = launch {
            val stream = object : InputStream() {
                override fun read(): Int = error("取消后不应继续读取")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    calls++
                    cancel()
                    return len
                }
            }
            SafDocument.read(stream, 200_000)
            error("取消被吞掉")
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, calls)
    }
}
