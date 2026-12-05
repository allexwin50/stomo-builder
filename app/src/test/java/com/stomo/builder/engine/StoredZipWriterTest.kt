package com.stomo.builder.engine

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredZipWriterTest {
    @Test
    fun writesFilesAsStoredEntriesWithoutCompression() {
        val tempDir = Files.createTempDirectory("stomo-stored-zip").toFile()
        try {
            val sourceDir = File(tempDir, "source").apply { mkdirs() }
            val contents = "new partition image"
            File(sourceDir, "system_a.img").writeText(contents)
            val zipFile = File(tempDir, "output.zip")

            writeStoredZipDirectory(sourceDir, zipFile) {}

            ZipFile(zipFile).use { zip ->
                val entry = zip.getEntry("system_a.img")
                assertEquals(ZipEntry.STORED, entry.method)
                assertEquals(entry.size, entry.compressedSize)
                assertEquals(contents, zip.getInputStream(entry).bufferedReader().use { it.readText() })
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
