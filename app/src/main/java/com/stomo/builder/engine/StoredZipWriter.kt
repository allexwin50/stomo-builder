package com.stomo.builder.engine

import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val STORED_ZIP_BUFFER_BYTES = 4 * 1024 * 1024

internal fun writeStoredZipDirectory(
    sourceDir: File,
    zipFile: File,
    checkCancellation: () -> Unit
) {
    val buffer = ByteArray(STORED_ZIP_BUFFER_BYTES)
    ZipOutputStream(FileOutputStream(zipFile).buffered(STORED_ZIP_BUFFER_BYTES)).use { zip ->
        sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
            checkCancellation()
            val size = file.length()
            val crc = CRC32()
            file.inputStream().use { input ->
                while (true) {
                    checkCancellation()
                    val count = input.read(buffer)
                    if (count < 0) break
                    crc.update(buffer, 0, count)
                }
            }
            val entry = ZipEntry(file.relativeTo(sourceDir).path).apply {
                method = ZipEntry.STORED
                this.size = size
                compressedSize = size
                this.crc = crc.value
            }
            zip.putNextEntry(entry)
            file.inputStream().use { input ->
                while (true) {
                    checkCancellation()
                    val count = input.read(buffer)
                    if (count < 0) break
                    zip.write(buffer, 0, count)
                }
            }
            zip.closeEntry()
        }
    }
}
