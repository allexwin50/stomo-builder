package com.stomo.builder.engine

import com.stomo.builder.model.OutputFilesystem
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

enum class FsType { EROFS, EXT4, F2FS, UNKNOWN }

internal fun resolveOutputFilesystem(source: FsType, selection: OutputFilesystem): FsType =
    when (selection) {
        OutputFilesystem.AUTOMATIC -> source
        OutputFilesystem.EROFS -> FsType.EROFS
        OutputFilesystem.EXT4 -> FsType.EXT4
        OutputFilesystem.F2FS -> FsType.F2FS
    }.also { resolved ->
        require(resolved != FsType.UNKNOWN) {
            "Não é possível preservar automaticamente um filesystem de origem desconhecido."
        }
    }

object FilesystemDetector {
    private const val EROFS_SUPERBLOCK_OFFSET = 0x400L
    private const val EROFS_UUID_OFFSET = EROFS_SUPERBLOCK_OFFSET + 48

    fun detect(imageFile: File): FsType {
        if (!imageFile.exists() || imageFile.length() < 2048) return FsType.UNKNOWN
        RandomAccessFile(imageFile, "r").use { raf ->
            raf.seek(0x400)
            val magic1024 = IntArray(4) { raf.read() }
            // EROFS Magic: 0xE0F5E1E2
            if (magic1024[0] == 0xE2 && magic1024[1] == 0xE1 &&
                magic1024[2] == 0xF5 && magic1024[3] == 0xE0) {
                return FsType.EROFS
            }
            // F2FS Magic: 0xF2F52010
            if (magic1024[0] == 0x10 && magic1024[1] == 0x20 &&
                magic1024[2] == 0xF5 && magic1024[3] == 0xF2) {
                return FsType.F2FS
            }
            // EXT4 Magic: 0xEF53 at offset 0x438
            raf.seek(0x438)
            val ext4Magic = IntArray(2) { raf.read() }
            if (ext4Magic[0] == 0x53 && ext4Magic[1] == 0xEF) {
                return FsType.EXT4
            }
        }
        return FsType.UNKNOWN
    }

    fun readErofsUuid(imageFile: File): String {
        require(detect(imageFile) == FsType.EROFS) {
            "Não é possível ler o UUID EROFS de uma imagem que não seja EROFS."
        }
        return RandomAccessFile(imageFile, "r").use { raf ->
            val uuidBytes = ByteArray(16)
            raf.seek(EROFS_UUID_OFFSET)
            raf.readFully(uuidBytes)
            val uuid = ByteBuffer.wrap(uuidBytes).order(ByteOrder.BIG_ENDIAN)
            UUID(uuid.long, uuid.long).toString()
        }
    }
}
