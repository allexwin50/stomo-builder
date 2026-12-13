package com.stomo.builder.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class SuperPartitionMetadataTest {

    @Test
    fun parsesLiblpMetadataAndBuildsExactSizeLpmakeArgumentsPreservingDlkmsAndSlotB() {
        val tempDir = Files.createTempDirectory("stomo-super-meta").toFile()
        try {
            val superSize = 10_737_418_240L // 10 GiB exact physical super size
            val fakeSuper = File(tempDir, "super.img")
            writeSyntheticSuperMetadata(
                target = fakeSuper,
                superSize = superSize,
                metadataMaxSize = 65536,
                metadataSlots = 3,
                virtualAb = true
            )

            val layout = SuperPartitionMetadata.parse(fakeSuper)
            assertEquals(65536, layout.metadataMaxSize)
            assertEquals(3, layout.metadataSlotCount)
            assertEquals(4096, layout.logicalBlockSize)
            assertTrue(layout.isVirtualAb)
            assertEquals("super", layout.superPartitionName)
            assertEquals(superSize, layout.superPartitionSizeBytes)
            assertTrue(layout.hasPopulatedSlotBPartitions())
            assertFalse(SuperPartitionMetadata.hasPopulatedSlotBInSecondarySlot(fakeSuper, layout))

            val rebuiltProduct = createSizedFile(tempDir, "product_a.img", 16384L)
            val rebuiltSystem = createSizedFile(tempDir, "system_a.img", 12288L)
            val untouchedDlkm = createSizedFile(tempDir, "vendor_dlkm_a.img", 8192L)
            val preservedSlotB = createSizedFile(tempDir, "system_b.img", 4096L)
            val outSuper = File(tempDir, "super_rebuilt.img")

            val args = SuperPartitionMetadata.buildLpmakeArguments(
                layout = layout,
                partitionImages = mapOf(
                    "product_a" to rebuiltProduct,
                    "system_a" to rebuiltSystem,
                    "vendor_dlkm_a" to untouchedDlkm,
                    "system_b" to preservedSlotB
                ),
                sparseOutput = true,
                outputFile = outSuper
            )

            assertTrue(args.contains("--virtual-ab"))
            assertTrue(args.contains("--sparse"))
            assertEquals("super:$superSize:1048576:0", args[args.indexOf("--device") + 1])
            assertFalse(args.contains("--alignment"))
            assertFalse(args.contains("--alignment-offset"))
            assertTrue(args.contains("mot_dp_group_a:${superSize - 4_194_304L}"))
            assertTrue(args.contains("mot_dp_group_b:${superSize - 4_194_304L}"))
            assertTrue(args.contains("product_a:readonly:16384:mot_dp_group_a"))
            assertTrue(args.contains("vendor_dlkm_a:readonly:8192:mot_dp_group_a"))
            assertTrue(args.contains("system_b:readonly:4096:mot_dp_group_b"))
            assertTrue(args.contains("product_b:readonly:0:mot_dp_group_b"))
            assertTrue(args.contains("vendor_dlkm_a=${untouchedDlkm.absolutePath}"))
            assertTrue(args.contains("system_b=${preservedSlotB.absolutePath}"))
            assertFalse(args.any { it.startsWith("product_b=") })

            // Todas as partições não-_b devem aparecer antes de qualquer partição _b para evitar
            // erro "Extents must appear in increasing order" (images.cpp:433) no lpmake.
            val emittedPartitions = args.windowed(2)
                .filter { it[0] == "--partition" }
                .map { it[1].substringBefore(':') }
            assertEquals(
                listOf("product_a", "system_a", "vendor_dlkm_a", "product_b", "system_b"),
                emittedPartitions
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun splitsSparseImageIntoMotorolaSparseChunksThatReconstructBitForBit() {
        val tempDir = Files.createTempDirectory("stomo-sparse-split").toFile()
        try {
            val blkSz = 4096
            val totalBlks = 1024 // 4 MiB total virtual image
            val rawExpected = ByteArray(totalBlks * blkSz)

            // Block 0..299: RAW pattern A
            for (b in 0 until 300) {
                val base = b * blkSz
                for (i in 0 until blkSz) rawExpected[base + i] = ((b * 31 + i) and 0xFF).toByte()
            }
            // Block 300..399: DONT_CARE (stays 0)
            // Block 400..449: FILL 0x11223344 (little endian: 44 33 22 11)
            for (b in 400 until 450) {
                val base = b * blkSz
                for (i in 0 until blkSz step 4) {
                    rawExpected[base + i] = 0x44
                    rawExpected[base + i + 1] = 0x33
                    rawExpected[base + i + 2] = 0x22
                    rawExpected[base + i + 3] = 0x11
                }
            }
            // Block 450..849: RAW pattern B (large enough to force splitting across chunks)
            for (b in 450 until 850) {
                val base = b * blkSz
                for (i in 0 until blkSz) rawExpected[base + i] = ((b * 17 + i * 3) and 0xFF).toByte()
            }
            // Block 850..1023: DONT_CARE (stays 0)

            val inputSparse = File(tempDir, "super_rebuilt.img")
            FileOutputStream(inputSparse).use { out ->
                val hdr = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(SparseImageSplitter.SPARSE_MAGIC)
                    putShort(1); putShort(0)
                    putShort(28); putShort(12)
                    putInt(blkSz)
                    putInt(totalBlks)
                    putInt(5)
                    putInt(0)
                }.array()
                out.write(hdr)
                // Chunk 1: RAW 300 blocks
                out.write(chunkHeader(SparseImageSplitter.CHUNK_TYPE_RAW, 300, 12 + 300 * blkSz))
                out.write(rawExpected, 0, 300 * blkSz)
                // Chunk 2: DONT_CARE 100 blocks
                out.write(chunkHeader(SparseImageSplitter.CHUNK_TYPE_DONT_CARE, 100, 12))
                // Chunk 3: FILL 50 blocks
                out.write(chunkHeader(SparseImageSplitter.CHUNK_TYPE_FILL, 50, 16))
                out.write(byteArrayOf(0x44, 0x33, 0x22, 0x11))
                // Chunk 4: RAW 400 blocks
                out.write(chunkHeader(SparseImageSplitter.CHUNK_TYPE_RAW, 400, 12 + 400 * blkSz))
                out.write(rawExpected, 450 * blkSz, 400 * blkSz)
                // Chunk 5: DONT_CARE 174 blocks
                out.write(chunkHeader(SparseImageSplitter.CHUNK_TYPE_DONT_CARE, 174, 12))
            }

            val outDir = File(tempDir, "chunks").apply { mkdirs() }
            val maxChunkSize = 1_048_576L // 1 MiB cap to force multiple sparsechunks
            val chunks = SparseImageSplitter.splitToSparseChunks(
                sparseInput = inputSparse,
                outputDir = outDir,
                filePrefix = "super.img_sparsechunk",
                maxChunkBytes = maxChunkSize
            )

            assertTrue("Expected at least 3 sparsechunks, got ${chunks.size}", chunks.size >= 3)
            chunks.forEachIndexed { idx, file ->
                assertEquals("super.img_sparsechunk.$idx", file.name)
                assertTrue("Chunk ${file.name} exceeded limit: ${file.length()}", file.length() <= maxChunkSize)
            }

            // Simulate bootloader applying every sparsechunk in sequence onto zeroed super partition
            val reconstructed = ByteArray(totalBlks * blkSz)
            chunks.forEach { chunkFile ->
                applySparseFileOntoBuffer(chunkFile, reconstructed, blkSz, totalBlks)
            }
            assertArrayEquals(rawExpected, reconstructed)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun createSizedFile(dir: File, name: String, sizeBytes: Long): File =
        File(dir, name).apply {
            RandomAccessFile(this, "rw").use { it.setLength(sizeBytes) }
        }

    private fun chunkHeader(type: Int, blocks: Int, totalBytes: Int): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(type.toShort())
            putShort(0)
            putInt(blocks)
            putInt(totalBytes)
        }.array()

    private fun applySparseFileOntoBuffer(
        sparseFile: File,
        target: ByteArray,
        expectedBlkSz: Int,
        expectedTotalBlks: Int
    ) {
        val bytes = sparseFile.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(SparseImageSplitter.SPARSE_MAGIC, bb.getInt(0))
        assertEquals(expectedBlkSz, bb.getInt(12))
        assertEquals(expectedTotalBlks, bb.getInt(16))
        val chunkCount = bb.getInt(20)
        var pos = 28
        var outBlock = 0
        for (i in 0 until chunkCount) {
            val type = bb.getShort(pos).toInt() and 0xFFFF
            val blocks = bb.getInt(pos + 4)
            val totalSz = bb.getInt(pos + 8)
            val dataStart = pos + 12
            val dataLen = totalSz - 12
            when (type) {
                SparseImageSplitter.CHUNK_TYPE_RAW -> {
                    System.arraycopy(bytes, dataStart, target, outBlock * expectedBlkSz, dataLen)
                }
                SparseImageSplitter.CHUNK_TYPE_FILL -> {
                    val b0 = bytes[dataStart]
                    val b1 = bytes[dataStart + 1]
                    val b2 = bytes[dataStart + 2]
                    val b3 = bytes[dataStart + 3]
                    for (b in 0 until blocks) {
                        val base = (outBlock + b) * expectedBlkSz
                        for (j in 0 until expectedBlkSz step 4) {
                            target[base + j] = b0
                            target[base + j + 1] = b1
                            target[base + j + 2] = b2
                            target[base + j + 3] = b3
                        }
                    }
                }
                SparseImageSplitter.CHUNK_TYPE_DONT_CARE -> Unit
                else -> throw AssertionError("Unexpected chunk type $type")
            }
            outBlock += blocks
            pos += totalSz
        }
        assertEquals("Every sparsechunk must span total_blks", expectedTotalBlks, outBlock)
    }

    private fun writeSyntheticSuperMetadata(
        target: File,
        superSize: Long,
        metadataMaxSize: Int,
        metadataSlots: Int,
        virtualAb: Boolean
    ) {
        val image = ByteArray(4096 * 4)
        val bb = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)

        // Geometry at 0x1000
        bb.putInt(0x1000, 0x616C4467)
        bb.putInt(0x1004, 52)
        bb.putInt(0x1000 + 40, metadataMaxSize)
        bb.putInt(0x1000 + 44, metadataSlots)
        bb.putInt(0x1000 + 48, 4096)

        // Tables: 5 partitions (5 * 52 = 260), 3 groups (3 * 48 = 144), 1 block_device (64)
        val headerSize = 256
        val partTableSize = 5 * 52
        val grpOff = partTableSize
        val devOff = grpOff + 3 * 48
        val tblSz = devOff + 64

        // Header at 0x3000
        val h = 0x3000
        bb.putInt(h + 0, 0x414C5030)
        bb.putShort(h + 4, 10)
        bb.putShort(h + 6, 2)
        bb.putInt(h + 8, headerSize)
        bb.putInt(h + 44, tblSz)
        bb.putInt(h + 80, 0); bb.putInt(h + 84, 5); bb.putInt(h + 88, 52)
        bb.putInt(h + 92, 0); bb.putInt(h + 96, 0); bb.putInt(h + 100, 24)
        bb.putInt(h + 104, grpOff); bb.putInt(h + 108, 3); bb.putInt(h + 112, 48)
        bb.putInt(h + 116, devOff); bb.putInt(h + 120, 1); bb.putInt(h + 124, 64)
        bb.putInt(h + 128, if (virtualAb) 1 else 0)

        val t = h + headerSize
        fun writePartition(idx: Int, name: String, attrs: Int, numExtents: Int, groupIdx: Int) {
            val base = t + idx * 52
            putFixedString(image, base, name, 36)
            bb.putInt(base + 36, attrs)
            bb.putInt(base + 40, 0)
            bb.putInt(base + 44, numExtents)
            bb.putInt(base + 48, groupIdx)
        }
        // Intercala _a e _b como na tabela da Stock ROM Motorola para validar ordenação no lpmake
        writePartition(0, "product_a", 1, 1, 1)
        writePartition(1, "product_b", 1, 0, 2)
        writePartition(2, "system_b", 1, 1, 2)
        writePartition(3, "system_a", 1, 1, 1)
        writePartition(4, "vendor_dlkm_a", 1, 1, 1)

        fun writeGroup(idx: Int, name: String, maxSize: Long) {
            val base = t + grpOff + idx * 48
            putFixedString(image, base, name, 36)
            bb.putInt(base + 36, 0)
            bb.putLong(base + 40, maxSize)
        }
        writeGroup(0, "default", 0L)
        writeGroup(1, "mot_dp_group_a", superSize - 4_194_304L)
        writeGroup(2, "mot_dp_group_b", superSize - 4_194_304L)

        val dBase = t + devOff
        bb.putLong(dBase, 2048L)
        bb.putInt(dBase + 8, 1_048_576)
        bb.putInt(dBase + 12, 0)
        bb.putLong(dBase + 16, superSize)
        putFixedString(image, dBase + 24, "super", 36)
        bb.putInt(dBase + 60, 0)

        target.writeBytes(image)
    }

    private fun putFixedString(dest: ByteArray, offset: Int, text: String, maxLen: Int) {
        val raw = text.toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(raw, 0, dest, offset, minOf(raw.size, maxLen))
    }
}
