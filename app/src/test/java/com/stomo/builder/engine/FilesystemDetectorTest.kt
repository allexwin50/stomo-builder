package com.stomo.builder.engine

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Test

class FilesystemDetectorTest {
    @Test
    fun detectsErofsExt4AndF2fsImages() {
        assertEquals(
            FsType.EROFS,
            detectImage(0x400, byteArrayOf(0xE2.toByte(), 0xE1.toByte(), 0xF5.toByte(), 0xE0.toByte()))
        )
        assertEquals(
            FsType.EXT4,
            detectImage(0x438, byteArrayOf(0x53, 0xEF.toByte()))
        )
        assertEquals(
            FsType.F2FS,
            detectImage(0x400, byteArrayOf(0x10, 0x20, 0xF5.toByte(), 0xF2.toByte()))
        )
    }

    private fun detectImage(offset: Long, signature: ByteArray): FsType {
        val image = File.createTempFile("stomo-filesystem-", ".img")
        try {
            RandomAccessFile(image, "rw").use { file ->
                file.setLength(4096)
                file.seek(offset)
                file.write(signature)
            }
            return FilesystemDetector.detect(image)
        } finally {
            image.delete()
        }
    }
}
