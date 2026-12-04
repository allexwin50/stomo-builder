package com.stomo.builder.engine

import java.io.File
import java.io.RandomAccessFile

enum class FsType { EROFS, EXT4, F2FS, UNKNOWN }

object FilesystemDetector {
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
}

object VbmetaPatcher {
    fun patch(vbmetaFile: File): Boolean {
        if (!vbmetaFile.exists() || vbmetaFile.length() < 256) return false
        RandomAccessFile(vbmetaFile, "rw").use { raf ->
            val magic = ByteArray(4)
            raf.readFully(magic)
            if (String(magic) != "AVB0") return false

            raf.seek(123)
            val currentFlag = raf.read()
            raf.seek(123)
            raf.write(currentFlag or 0x03)
        }
        return true
    }
}
