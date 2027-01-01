package com.masgzy.anything.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafStageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun skipsOnlyTheFailedTreeEvenAfterSeveralBufferFlushes() = runBlocking {
        SafStage.useFile(temp.root) { file ->
            file.outputStream().use { output ->
                val stage = SafStage(output)
                assertNull(stage.source("A") { stage.append("第一棵树"); 1 })
                assertTrue(stage.source("AB") {
                    repeat(10_000) { stage.append("不应保留这条记录 $it") }
                    throw IOException("提供器中断")
                } is IOException)
                assertTrue(stage.source("D") { throw SecurityException() } is SecurityException)
                assertNull(stage.source("B") { stage.append("第二棵树"); 2 })
                assertNull(stage.source("空目录") { 0 })
                assertNull(stage.source("A") { error("同源不重复读取") })
                assertEquals(setOf("A", "B", "空目录"), stage.sources)
                assertEquals(setOf("AB", "D"), stage.preserve)
                assertEquals(2, stage.count)
                assertEquals(3, stage.unreadable)
            }
            assertEquals("第一棵树\n第二棵树\n", file.readText())
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun cancellationEscapesAndDiscardsAllStagedData() = runBlocking {
        val failure = runCatching {
            SafStage.useFile(temp.root) { file ->
                file.outputStream().use { output ->
                    val stage = SafStage(output)
                    stage.source("A") { stage.append("a"); 0 }
                    stage.source("B") { throw CancellationException() }
                }
            }
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun startupCleanupOnlyTouchesStageFiles() {
        val old = temp.newFile("saf-182000001.jsonl")
        val snapshot = temp.newFile("index.snap")
        val other = temp.newFile("saf-backup.jsonl")
        val directory = temp.newFolder("saf-22.jsonl")
        SafStage.clearAbandoned(temp.root)
        assertFalse(old.exists())
        assertTrue(snapshot.exists() && other.exists() && directory.isDirectory)
    }
}
