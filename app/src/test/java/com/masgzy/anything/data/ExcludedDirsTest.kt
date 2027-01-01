package com.masgzy.anything.data

import com.masgzy.anything.data.ExcludedDirs.Selection
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExcludedDirsTest {
    @get:Rule val storage = TemporaryFolder()

    @Test fun preservesDecodedNamesAndNestedPaths() {
        val dir = storage.newFolder("照片 2026", "%2F备份")
        assertEquals(
            Selection.Directory(dir.absolutePath),
            ExcludedDirs.resolveTree("primary:照片 2026/%2F备份", storage.root, true),
        )
    }

    @Test fun rejectsRootOtherVolumesAndInvalidSegments() {
        assertEquals(Selection.Root, ExcludedDirs.resolveTree("primary:", storage.root, true))
        for (id in listOf(
            "0123-ABCD:Download", "home:foo", "primary", "primary:/", "primary:/Download", "primary:../a",
            "primary:a/..", "primary:a/./b", "primary:a//b", "primary:a/", "primary:a\u0000b",
        )) {
            assertEquals(id, Selection.Unsupported, ExcludedDirs.resolveTree(id, storage.root, true))
        }
    }

    @Test fun rejectsAliasBackToStorageRoot() {
        val primary = storage.newFolder("primary")
        Files.createSymbolicLink(File(primary, "alias").toPath(), primary.toPath())
        assertEquals(Selection.Unsupported, ExcludedDirs.resolveTree("primary:alias", primary, true))
    }

    @Test fun requiresStorageAccessAndAnExistingDirectory() {
        storage.newFolder("Download")
        storage.newFile("regular")
        assertEquals(Selection.Inaccessible, ExcludedDirs.resolveTree("primary:Download", storage.root, false))
        assertEquals(Selection.Inaccessible, ExcludedDirs.resolveTree("primary:Download", null, true))
        assertEquals(Selection.Inaccessible, ExcludedDirs.resolveTree("primary:missing", storage.root, true))
        assertEquals(Selection.Inaccessible, ExcludedDirs.resolveTree("primary:regular", storage.root, true))
    }

    @Test fun storedRulesKeepOrderAndOfflinePathsButNeverExcludeRootOrOutside() {
        val root = File("/storage/emulated/0")
        val paths = listOf(
            "$root/A", "$root", "$root/", "$root/A", "$root/A/..", "$root/../other", "$root/A/B",
            "${root}1/sibling", "content://provider/tree/id", "$root/中文 名称", "", "/",
        )
        assertEquals(listOf("$root/A", "$root/A/B", "$root/中文 名称"), ExcludedDirs.sanitize(paths, root))
        assertEquals(emptyList<String>(), ExcludedDirs.sanitize(paths, null))
    }
}
