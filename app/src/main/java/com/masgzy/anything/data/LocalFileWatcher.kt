package com.masgzy.anything.data

import android.os.FileObserver
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private fun String.under(dir: String) = this == dir || startsWith("$dir/")

/** FileObserver 在系统共享线程回调：只记录路径、唤醒消费者，不做 IO 或 JNI。 */
internal class PendingChanges(private val limit: Int = 128) {
    private val paths = linkedSetOf<String>()
    private var overflow = false

    @Synchronized fun isPending() = overflow || paths.isNotEmpty()

    @Synchronized fun add(path: String) {
        if (overflow || paths.any { path.under(it) }) return
        paths.removeAll { it.under(path) }
        if (paths.size >= limit) {
            overflow = true
            paths.clear()
        } else paths.add(path)
    }

    /** null 表示本批超限，交给普通物理增量校正；空列表只表示重复唤醒。 */
    @Synchronized fun take(): List<String>? {
        val result = if (overflow) null else paths.toList()
        paths.clear()
        overflow = false
        return result
    }
}

internal class WatchScope(private val plan: ScanPlan, private val legacyData: Boolean) {
    fun accepts(path: String): Boolean {
        if (!path.startsWith('/') || plan.roots.none { path.under(it) } || plan.excludedDirs.any { path.under(it) }) return false
        val parts = path.substring(1).split('/')
        return parts.indices.none { i ->
            val name = parts[i]
            name.isEmpty() || name.startsWith('.') || name in skipped ||
                (i > 0 && parts[i - 1] == "Android" && (name == "obb" || !legacyData && name == "data"))
        }
    }

    fun directories(candidates: List<String>) = (plan.roots.asSequence() + candidates)
        .filter(::accepts).distinct().take(512).toSet()

    private companion object {
        val skipped = setOf("LOST.DIR", "lost+found", "proc", "sys", "dev")
    }
}

/** 仅在前台使用；注册和释放由同一个 IO 协程串行执行，强引用保留到退出前台。 */
internal class LocalFileWatcher(private val scope: WatchScope) {
    private val observers = java.util.concurrent.ConcurrentHashMap<String, FileObserver>()
    private val rebind = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pending = PendingChanges()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var delivering = false

    fun hasPending() = pending.isPending() || delivering

    fun refreshDirectories() { refresh.trySend(Unit) }

    @Suppress("DEPRECATION") // String 构造器兼容 API 24–28。
    private fun observer(dir: String) = object : FileObserver(dir, MASK) {
        override fun onEvent(event: Int, path: String?) {
            if (event and MASK == 0) return
            val changed = when {
                event and (MOVE_SELF or DELETE_SELF) != 0 -> dir
                path.isNullOrEmpty() || '/' in path || path.startsWith('.') -> return
                else -> "$dir/$path"
            }
            if (!scope.accepts(changed)) return
            pending.add(changed)
            wake.trySend(Unit)
        }
    }

    suspend fun run(candidates: () -> List<String>, update: suspend (List<String>?) -> Unit) = coroutineScope {
        launch {
            for (ignored in wake) {
                // 有界合并窗口而非无限 debounce，持续写入时也能推进。
                delay(1200)
                delivering = true
                val changes = pending.take()
                try {
                    if (changes != null && changes.isEmpty()) continue
                    update(changes)
                } finally {
                    delivering = false
                }
                if (changes == null || changes.any { observers.containsKey(it) || File(it).isDirectory }) {
                    // 同一路径可能已换 inode，旧 watch 不能沿用，也不能跟着移动到范围外。
                    observers.keys.filterTo(rebind) { dir -> changes == null || changes.any { dir.under(it) } }
                    refreshDirectories()
                }
            }
        }
        try {
            refreshDirectories()
            for (ignored in refresh) {
                val wanted = scope.directories(candidates())
                for (path in observers.keys) {
                    if (rebind.remove(path) || path !in wanted) runCatching { observers.remove(path)?.stopWatching() }
                }
                for (path in wanted) {
                    currentCoroutineContext().ensureActive()
                    if (observers.containsKey(path)) continue
                    runCatching {
                        val dir = File(path)
                        if (dir.isDirectory && dir.canonicalPath == path) {
                            observers[path] = observer(path).also { it.startWatching() }
                        }
                    }
                }
            }
        } finally {
            observers.values.forEach { runCatching { it.stopWatching() } }
            observers.clear()
            wake.close()
            refresh.close()
        }
    }

    private companion object {
        const val MASK = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.DELETE or
            FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.MOVE_SELF or FileObserver.DELETE_SELF
    }
}
