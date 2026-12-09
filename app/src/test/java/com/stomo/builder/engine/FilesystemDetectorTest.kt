package com.stomo.builder.engine

import com.stomo.builder.model.OutputFilesystem
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FilesystemDetectorTest {
    @Test
    fun automaticOutputPreservesDetectedFilesystemAndExplicitChoiceOverridesIt() {
        assertEquals(FsType.EROFS, resolveOutputFilesystem(FsType.EROFS, OutputFilesystem.AUTOMATIC))
        assertEquals(FsType.EXT4, resolveOutputFilesystem(FsType.EXT4, OutputFilesystem.AUTOMATIC))
        assertEquals(FsType.F2FS, resolveOutputFilesystem(FsType.F2FS, OutputFilesystem.AUTOMATIC))

        assertEquals(FsType.EROFS, resolveOutputFilesystem(FsType.EXT4, OutputFilesystem.EROFS))
        assertEquals(FsType.EXT4, resolveOutputFilesystem(FsType.F2FS, OutputFilesystem.EXT4))
        assertEquals(FsType.F2FS, resolveOutputFilesystem(FsType.EROFS, OutputFilesystem.F2FS))
    }

    @Test
    fun automaticOutputRejectsUnknownSourceFilesystem() {
        assertThrows(IllegalArgumentException::class.java) {
            resolveOutputFilesystem(FsType.UNKNOWN, OutputFilesystem.AUTOMATIC)
        }
    }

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

    @Test
    fun readsErofsUuidFromSuperblock() {
        val expected = UUID.fromString("6ba9d6bf-a19e-5366-a66d-6f12f49f99eb")
        val image = File.createTempFile("stomo-erofs-uuid-", ".img")
        try {
            RandomAccessFile(image, "rw").use { file ->
                file.setLength(4096)
                file.seek(0x400)
                file.write(byteArrayOf(0xE2.toByte(), 0xE1.toByte(), 0xF5.toByte(), 0xE0.toByte()))
                file.seek(0x400 + 48)
                file.write(
                    ByteBuffer.allocate(16)
                        .putLong(expected.mostSignificantBits)
                        .putLong(expected.leastSignificantBits)
                        .array()
                )
            }

            assertEquals(expected.toString(), FilesystemDetector.readErofsUuid(image))
        } finally {
            image.delete()
        }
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
