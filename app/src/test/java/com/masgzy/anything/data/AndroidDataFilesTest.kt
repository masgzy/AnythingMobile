package com.masgzy.anything.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream

class AndroidDataFilesTest {
    @get:Rule val sandbox = TemporaryFolder()
    private val root = "/storage/emulated/0/Android/data"
    private val pkg = "$root/com.example.app_2"

    @Test
    fun deleteTouchesOnlyTheSelectedRegularFileInTheTemporaryDirectory() {
        val dir = sandbox.root.toPath().toRealPath()
        val selected = sandbox.newFile("选中的测试文件.txt").toPath().toRealPath()
        val keep = sandbox.newFile("保留.txt").toPath().toRealPath()
        val folder = sandbox.newFolder("folder").toPath()
        val link = Files.createSymbolicLink(dir.resolve("link"), keep)
        require(selected.parent == dir && selected.fileName.toString() == "选中的测试文件.txt")
        Files.newDirectoryStream(dir).use { stream ->
            check(stream is SecureDirectoryStream<Path>)
            assertFalse(deleteRegularChild(stream, "folder"))
            assertFalse(deleteRegularChild(stream, "link"))
            assertFalse(deleteRegularChild(stream, "../保留.txt"))
            assertFalse(deleteRegularChild(stream, keep.toString()))
            assertTrue(deleteRegularChild(stream, selected.fileName.toString()))
        }
        assertFalse(Files.exists(selected))
        assertTrue(Files.isRegularFile(keep))
        assertTrue(Files.isDirectory(folder))
        assertTrue(Files.isSymbolicLink(link))
    }

    @Test
    fun classificationIncludesRootsAliasesAndOtherUsersButNotSiblings() {
        for (base in listOf(root, "/storage/emulated/12/Android/data", "/sdcard/Android/data")) {
            assertTrue(AndroidDataFiles.isUnderData(base))
            assertTrue(AndroidDataFiles.isUnderData("$base/"))
            assertTrue(AndroidDataFiles.isUnderData("$base/com.example/file"))
            assertFalse(AndroidDataFiles.isUnderData("${base}base/com.example/file"))
        }
        assertFalse(AndroidDataFiles.isUnderData("/storage/emulated/0/Android/obb/com.example/file"))
        assertFalse(AndroidDataFiles.isUnderData("/storage/emulated/0/Download/Android/data/file"))
        assertFalse(AndroidDataFiles.isUnderData("content://provider/sdcard/Android/data/file"))
    }

    @Test
    fun onlyCurrentUsersExactPathIsEligibleForServiceCheck() {
        val work = "/storage/emulated/12/Android/data/com.example/cache/文档 01📄.txt"
        assertTrue(AndroidDataFiles.validFile(work, 12))
        assertTrue(AndroidDataFiles.validFile("$pkg/.nomedia", 0))
        assertTrue(AndroidDataFiles.validFile("$pkg/files/a..b/-draft.txt", 0))
        assertFalse(AndroidDataFiles.validFile(work, 0))
        assertFalse(AndroidDataFiles.validFile("$pkg/file", 12))
        assertFalse(AndroidDataFiles.validFile("/storage/emulated/-1/Android/data/com.example/file", -1))
        assertFalse(AndroidDataFiles.validFile("/storage/emulated/00/Android/data/com.example/file", 0))
        assertFalse(AndroidDataFiles.validFile("/sdcard/Android/data/com.example/file", 0))
    }

    @Test
    fun rejectsNonCanonicalPathsAndAmbiguousNamesWithoutNormalizing() {
        listOf(
            "", root, "$root/", "$root/.nomedia", pkg, "$pkg/", "$pkg/files/",
            "$root/not-a-package/file", "$root/com..app/file", "$root/1pkg.name/file",
            "$root//com.example/file", "$pkg//file", "$pkg/.", "$pkg/..", "$pkg/a/../file",
            "$pkg/./file", "$pkg/a\\file", "$pkg/\u0000file", "$pkg/a\nfile", "$pkg/a\rfile",
            "$pkg/a\tfile", "$pkg/\u202Etxt", "$pkg/\uD800", "$pkg/\uFFFD",
            "$pkg/${"文".repeat(86)}", "$pkg/${"a/".repeat(2048)}file",
            "/storage/emulated/0/Android/obb/com.example/file", " $pkg/file",
        ).forEach { assertFalse(it, AndroidDataFiles.validFile(it, 0)) }
    }

    @Test
    fun nulFramingNeverTurnsAnEmbeddedLineIntoASecondFile() {
        val good = "$pkg/中文 01📄.jpg"
        val fake = "$pkg/another.jpg"
        val input = "$root\u0000$pkg/a\n$fake\u0000$pkg/b\r$fake\u0000$good\u0000"
        assertEquals(listOf(root, good), AndroidDataFiles.readListing(input.byteInputStream(), root))
        assertTrue(AndroidDataFiles.readListing("".byteInputStream(), root).isEmpty())
        val many = (1..3000).map { "$pkg/文件-$it.txt" }
        val bytes = many.joinToString("\u0000", postfix = "\u0000").byteInputStream()
        assertEquals(many, AndroidDataFiles.readListing(bytes, root))
    }

    @Test
    fun malformedOrTruncatedOutputCannotReplaceTheIndex() {
        val prefix = "$pkg/good\u0000"
        val malformed = listOf(
            "$prefix$pkg/truncated".toByteArray(),
            "$prefix${root}base/file\u0000".toByteArray(),
            "$prefix\u0000".toByteArray(),
            "$prefix$pkg/${"a".repeat(4096)}\u0000".toByteArray(),
            "$prefix$pkg/".toByteArray() + byteArrayOf(0xFF.toByte(), 0),
        )
        for (bytes in malformed) {
            assertTrue(runCatching { AndroidDataFiles.readListing(bytes.inputStream(), root) }.isFailure)
        }
    }
}
