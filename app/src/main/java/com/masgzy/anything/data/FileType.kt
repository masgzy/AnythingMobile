package com.masgzy.anything.data

/** 复用筛选器的扩展名集合；声明顺序即类型升序，Office 子类分别成组。 */
internal enum class FileType(vararg extensions: String) {
    FOLDER,
    VIDEO("mp4", "avi", "mkv", "mov", "3gp", "flv", "wmv", "webm", "m4v", "ts"),
    AUDIO("mp3", "flac", "wav", "aac", "ogg", "m4a", "wma", "ape", "mid"),
    IMAGE("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg"),
    WORD("doc", "docx", "wps", "txt", "md", "html"),
    EXCEL("xls", "xlsx", "csv"),
    PPT("ppt", "pptx"),
    DOC("pdf", "xml"),
    ARCHIVE("zip", "rar", "7z", "tar", "gz", "bz2", "xz"),
    APP("apk", "apks", "xapk", "aab"),
    OTHER;

    val exts = extensions.toSet()

    companion object {
        private val byExtension = entries.flatMap { type -> type.exts.map { it to type } }.toMap()

        fun of(extension: String): FileType = byExtension[extension] ?: OTHER
    }
}
