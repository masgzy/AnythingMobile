package com.masgzy.anything

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.masgzy.anything.data.LocalFileWatcher
import com.masgzy.anything.data.ScanPlan
import com.masgzy.anything.data.WatchScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalFileWatcherNativeTest {
    @get:Rule val temp = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun observesWritesAndRenamesAndStopsCleanly() = runBlocking {
        val root = temp.root.canonicalFile
        val plan = ScanPlan(listOf(root.path), emptyList(), false)
        val watcher = LocalFileWatcher(WatchScope(plan, false))
        val batches = Channel<List<String>>(Channel.UNLIMITED)
        val ready = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            watcher.run({ ready.complete(Unit); emptyList() }) { batches.send(checkNotNull(it)) }
        }
        try {
            withTimeout(12_000) {
                ready.await()
                val from = root.resolve("before.txt")
                val to = root.resolve("after.txt")
                // 在首条事件到来之前周期写入，不猜测系统 watch 注册完成的时刻。
                val writer = launch { while (true) { from.writeText("test"); delay(200) } }
                assertTrue(from.path in batches.receive())
                writer.cancelAndJoin()
                assertTrue(from.renameTo(to))
                val observed = mutableSetOf<String>()
                while (to.path !in observed) observed.addAll(batches.receive())
                assertTrue(from.path in observed)
            }
        } finally {
            job.cancelAndJoin()
        }
    }
}
