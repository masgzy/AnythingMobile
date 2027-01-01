package com.masgzy.anything.rust

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rust 引擎 JNI 符号契约（alpha20 起为宿主唯一引擎）。
 *
 * 对应 Rust 侧 `engine/src/jni_bridge.rs` 的
 * `Java_com_masgzy_anything_rust_RustEngine_*` 导出 —— 类路径、方法名、
 * 参数类型任何一侧变更都必须双侧同步，否则运行时 UnsatisfiedLinkError。
 *
 * 与 Go/gomobile 时代（`core.Engine` AAR）的 API 对应关系：
 *   Engine(0, dir)            → RustEngine.newEngine(0, dir)
 *   engine.setListener(l)     → RustEngine.setListener(h, l)
 *   engine.startScan(json)    → RustEngine.startScan(h, json)
 *   engine.search(q, n)       → RustEngine.search(h, q, n)
 *   ……其余同名方法一一对应；错误从 throws Exception 改为抛 RuntimeException。
 *
 * 生命周期：newEngine 返回句柄（0 = 失败且伴随异常），所有方法以句柄
 * 首参寻址；close 后句柄失效，继续使用抛「引擎句柄无效或已关闭」。
 *
 * 本对象是宿主唯一搜索引擎：libanything.so 随 APK 的 jniLibs 打包
 * （build-so.sh 产出），System.loadLibrary 位于 init，首次访问时加载。
 */
object RustEngine {
    init {
        System.loadLibrary("anything")
    }

    /** FFI ABI 版本：与 Rust 侧 ABI_VERSION 对齐，不兼容变更时 +1。 */
    external fun abiVersion(): Int

    /** 引擎版本串，设置页展示用。 */
    external fun engineVersion(): String

    /** 创建引擎。失败抛 RuntimeException 并返回 0。 */
    external fun newEngine(workers: Int, dataDir: String): Long

    /** 关闭引擎并释放句柄；之后该句柄上的调用一律抛异常。 */
    external fun close(handle: Long)

    /** 注册/清除（传 null）进度监听。 */
    external fun setListener(handle: Long, listener: ProgressListener?)

    /** 注册/清除（传 null）宿主解析器（旧版 Office 兜底通道）。 */
    external fun setExternalParser(handle: Long, parser: ExternalParser?)

    /** 异步扫描。keep_saf 保留物理遍历看不到的 content URI。 */
    external fun startScan(handle: Long, optionsJson: String)

    /** 请求取消当前扫描（异步生效）。 */
    external fun cancelScan(handle: Long)

    /** 是否扫描中。 */
    external fun isScanning(handle: Long): Boolean

    /** 释放可重建的搜索结果和分页缓存，不改动索引。 */
    external fun trimMemory(handle: Long)

    /** 从目录索引提取有限个前台监听候选，不重新遍历文件系统。 */
    external fun watchDirectories(handle: Long): String

    /** 当前统计 JSON（Stats 契约见 engine/src/types.rs）。 */
    external fun stats(handle: Long): String

    /** 搜索，返回 SearchResponse JSON；空查询等错误抛异常。 */
    external fun search(handle: Long, query: String, limit: Long): String

    /** ABI 2：按页签、筛选和排序请求一页，返回命中及该页签的计数、翻页信息。 */
    external fun searchPage(handle: Long, requestJson: String): String

    /** 分页搜索的可选扩展；返回 null 只表示该请求被取消，不表示空页。 */
    external fun searchPageCancellable(handle: Long, requestJson: String, cancelled: AtomicBoolean): String?

    /** 删除文件后同步移出索引，返回 {"removed":n}。 */
    external fun removePaths(handle: Long, pathsJson: String): String

    /** 宿主喂入自行解析的文档正文（POI 兜底通道）。 */
    external fun addDocumentText(handle: Long, path: String, text: String)

    /** 可选加速：元数据一致、时间有效且已有正文时，允许指定 reuse_content。 */
    external fun canReuseSaf(handle: Long, path: String, name: String, size: Long, mtime: Long): Boolean

    /** saf_stage 引用引擎私有目录的分批清单；兼容旧数组及 {"saf":[...]}，返回 Stats JSON。 */
    external fun ingest(handle: Long, entriesJson: String): String

    /** 内存文档字节抽取正文（SAF/DocumentsProvider 通道）。 */
    external fun extractDoc(handle: Long, name: String, data: ByteArray): String

    /** 全量替换 Shizuku/Stellar 外部条目清单。 */
    external fun replaceExternalEntries(handle: Long, feedJson: String)
}

/**
 * 进度监听器（与 Go 版 ProgressListener 接口同构，参数空可性也与
 * gomobile 生成形状一致，宿主实现可无感切换）。
 * 回调在引擎工作线程触发，实现方须自行切换主线程；实现内抛出的异常
 * 被引擎吞掉（等价 Go 版 safeCall recover），不会中断扫描。
 */
interface ProgressListener {
    /** phase 取值 "scan" | "index" | "saf"；done 为累计处理的文件数。 */
    fun onProgress(phase: String?, done: Long)

    /** 流程结束回调一次，statsJson 为 Stats 结构的 JSON。 */
    fun onFinished(statsJson: String?)

    /** 非致命错误（如个别目录无权限），不会中断整体流程。 */
    fun onError(phase: String?, message: String?)
}

/**
 * 宿主侧解析器（与 Go 版 ExternalParser 接口同构）。
 * 返回 null/空串或抛异常时引擎跳过该文件。
 */
interface ExternalParser {
    fun extractText(absPath: String?): String?
}
