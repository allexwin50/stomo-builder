package com.stomo.builder.engine

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class SuperGroupInfo(
    val name: String,
    val flags: Int,
    val maximumSize: Long
)

data class SuperPartitionEntry(
    val name: String,
    val attributes: Int,
    val firstExtentIndex: Int,
    val numExtents: Int,
    val groupIndex: Int
) {
    val isReadOnly: Boolean
        get() = (attributes and LP_PARTITION_ATTR_READONLY) != 0

    companion object {
        const val LP_PARTITION_ATTR_READONLY = 0x1
    }
}

data class SuperBlockDeviceInfo(
    val firstLogicalSector: Long,
    val alignment: Int,
    val alignmentOffset: Int,
    val size: Long,
    val partitionName: String,
    val flags: Int
)

data class SuperPartitionLayout(
    val metadataMaxSize: Int,
    val metadataSlotCount: Int,
    val logicalBlockSize: Int,
    val isVirtualAb: Boolean,
    val blockDevices: List<SuperBlockDeviceInfo>,
    val groups: List<SuperGroupInfo>,
    val partitions: List<SuperPartitionEntry>
) {
    val primaryBlockDevice: SuperBlockDeviceInfo
        get() = blockDevices.first()

    val superPartitionName: String
        get() = primaryBlockDevice.partitionName.ifBlank { "super" }

    val superPartitionSizeBytes: Long
        get() = primaryBlockDevice.size

    fun hasPopulatedSlotBPartitions(): Boolean =
        partitions.any { it.name.endsWith("_b") && it.numExtents > 0 }
}

object SuperPartitionMetadata {
    private const val LP_PARTITION_RESERVED_BYTES = 4096L
    private const val LP_METADATA_GEOMETRY_SIZE = 4096L
    private const val LP_METADATA_GEOMETRY_MAGIC = 0x616C4467
    private const val LP_METADATA_HEADER_MAGIC = 0x414C5030
    private const val LP_HEADER_FLAG_VIRTUAL_AB_DEVICE = 0x1
    private const val MIN_GEOMETRY_STRUCT_SIZE = 52
    private const val MIN_HEADER_SIZE = 128

    fun parse(rawSuperImage: File): SuperPartitionLayout {
        require(rawSuperImage.isFile && rawSuperImage.length() >= LP_PARTITION_RESERVED_BYTES + LP_METADATA_GEOMETRY_SIZE * 2 + MIN_HEADER_SIZE) {
            "Imagem super.img raw inválida ou truncada: ${rawSuperImage.name}"
        }
        RandomAccessFile(rawSuperImage, "r").use { raf ->
            val geometry = readGeometry(raf, LP_PARTITION_RESERVED_BYTES)
                ?: readGeometry(raf, LP_PARTITION_RESERVED_BYTES + LP_METADATA_GEOMETRY_SIZE)
                ?: throw IllegalArgumentException("Metadados LP geometry não encontrados em ${rawSuperImage.name}.")

            val primaryHeaderOffset = LP_PARTITION_RESERVED_BYTES + LP_METADATA_GEOMETRY_SIZE * 2
            return readHeaderAndTables(raf, primaryHeaderOffset, geometry)
        }
    }

    /**
     * Verifica rapidamente (< 1 ms, sem extrair nada para o disco) se o slot secundário de
     * metadados (--slot=1) possui partições `_b` efetivamente preenchidas (`numExtents > 0`).
     * Evita executar `lpunpack --slot=1` quando o slot 1 é apenas cópia do slot 0 ou vazio,
     * poupando gigabytes de cópias duplicadas das partições `_a`.
     */
    fun hasPopulatedSlotBInSecondarySlot(rawSuperImage: File, layout: SuperPartitionLayout): Boolean {
        if (layout.metadataSlotCount < 2) return false
        val secondaryHeaderOffset =
            LP_PARTITION_RESERVED_BYTES + LP_METADATA_GEOMETRY_SIZE * 2L + layout.metadataMaxSize.toLong()
        if (!rawSuperImage.isFile || rawSuperImage.length() < secondaryHeaderOffset + MIN_HEADER_SIZE) {
            return false
        }
        return runCatching {
            RandomAccessFile(rawSuperImage, "r").use { raf ->
                val geometry = GeometryFields(
                    metadataMaxSize = layout.metadataMaxSize,
                    metadataSlotCount = layout.metadataSlotCount,
                    logicalBlockSize = layout.logicalBlockSize
                )
                val secondaryLayout = readHeaderAndTables(raf, secondaryHeaderOffset, geometry)
                secondaryLayout.hasPopulatedSlotBPartitions()
            }
        }.getOrDefault(false)
    }

    private data class GeometryFields(
        val metadataMaxSize: Int,
        val metadataSlotCount: Int,
        val logicalBlockSize: Int
    )

    private fun readGeometry(raf: RandomAccessFile, offset: Long): GeometryFields? {
        val buf = ByteArray(MIN_GEOMETRY_STRUCT_SIZE)
        raf.seek(offset)
        raf.readFully(buf)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt(0)
        if (magic != LP_METADATA_GEOMETRY_MAGIC) return null
        val structSize = bb.getInt(4)
        if (structSize < MIN_GEOMETRY_STRUCT_SIZE) return null
        val metadataMaxSize = bb.getInt(40)
        val metadataSlotCount = bb.getInt(44)
        val logicalBlockSize = bb.getInt(48)
        if (metadataMaxSize <= 0 || metadataSlotCount <= 0 || logicalBlockSize <= 0) return null
        return GeometryFields(
            metadataMaxSize = metadataMaxSize,
            metadataSlotCount = metadataSlotCount,
            logicalBlockSize = logicalBlockSize
        )
    }

    private data class TableDescriptor(
        val offset: Int,
        val numEntries: Int,
        val entrySize: Int
    )

    private fun readHeaderAndTables(
        raf: RandomAccessFile,
        headerOffset: Long,
        geometry: GeometryFields
    ): SuperPartitionLayout {
        val headerPrefix = ByteArray(256)
        raf.seek(headerOffset)
        val readCount = raf.read(headerPrefix)
        require(readCount >= MIN_HEADER_SIZE) { "Cabeçalho LP metadata truncado." }

        val hb = ByteBuffer.wrap(headerPrefix).order(ByteOrder.LITTLE_ENDIAN)
        val magic = hb.getInt(0)
        require(magic == LP_METADATA_HEADER_MAGIC) {
            "Cabeçalho LP metadata inválido (magic=0x${magic.toUInt().toString(16)})."
        }
        val headerSize = hb.getInt(8)
        require(headerSize >= MIN_HEADER_SIZE && headerSize <= 4096) {
            "header_size LP inválido: $headerSize"
        }
        val tablesSize = hb.getInt(44)
        require(tablesSize > 0 && tablesSize <= geometry.metadataMaxSize) {
            "tables_size LP inválido: $tablesSize"
        }

        val partitionsDesc = readDescriptor(hb, 80)
        val groupsDesc = readDescriptor(hb, 104)
        val blockDevicesDesc = readDescriptor(hb, 116)
        val headerFlags = if (headerSize >= 132 && readCount >= 132) hb.getInt(128) else 0

        val tablesBytes = ByteArray(tablesSize)
        raf.seek(headerOffset + headerSize.toLong())
        raf.readFully(tablesBytes)
        val tb = ByteBuffer.wrap(tablesBytes).order(ByteOrder.LITTLE_ENDIAN)

        val blockDevices = ArrayList<SuperBlockDeviceInfo>(blockDevicesDesc.numEntries)
        for (i in 0 until blockDevicesDesc.numEntries) {
            val base = blockDevicesDesc.offset + i * blockDevicesDesc.entrySize
            require(base + 64 <= tablesBytes.size) { "Tabela block_devices fora dos limites." }
            blockDevices += SuperBlockDeviceInfo(
                firstLogicalSector = tb.getLong(base),
                alignment = tb.getInt(base + 8),
                alignmentOffset = tb.getInt(base + 12),
                size = tb.getLong(base + 16),
                partitionName = readNullTerminatedAscii(tablesBytes, base + 24, 36),
                flags = tb.getInt(base + 60)
            )
        }
        require(blockDevices.isNotEmpty()) { "Nenhum block_device encontrado nos metadados de super." }

        val groups = ArrayList<SuperGroupInfo>(groupsDesc.numEntries)
        for (i in 0 until groupsDesc.numEntries) {
            val base = groupsDesc.offset + i * groupsDesc.entrySize
            require(base + 48 <= tablesBytes.size) { "Tabela groups fora dos limites." }
            groups += SuperGroupInfo(
                name = readNullTerminatedAscii(tablesBytes, base, 36),
                flags = tb.getInt(base + 36),
                maximumSize = tb.getLong(base + 40)
            )
        }

        val partitions = ArrayList<SuperPartitionEntry>(partitionsDesc.numEntries)
        for (i in 0 until partitionsDesc.numEntries) {
            val base = partitionsDesc.offset + i * partitionsDesc.entrySize
            require(base + 52 <= tablesBytes.size) { "Tabela partitions fora dos limites." }
            partitions += SuperPartitionEntry(
                name = readNullTerminatedAscii(tablesBytes, base, 36),
                attributes = tb.getInt(base + 36),
                firstExtentIndex = tb.getInt(base + 40),
                numExtents = tb.getInt(base + 44),
                groupIndex = tb.getInt(base + 48)
            )
        }

        return SuperPartitionLayout(
            metadataMaxSize = geometry.metadataMaxSize,
            metadataSlotCount = geometry.metadataSlotCount,
            logicalBlockSize = geometry.logicalBlockSize,
            isVirtualAb = (headerFlags and LP_HEADER_FLAG_VIRTUAL_AB_DEVICE) != 0,
            blockDevices = blockDevices,
            groups = groups,
            partitions = partitions
        )
    }

    private fun readDescriptor(buf: ByteBuffer, offset: Int): TableDescriptor =
        TableDescriptor(
            offset = buf.getInt(offset),
            numEntries = buf.getInt(offset + 4),
            entrySize = buf.getInt(offset + 8)
        )

    private fun readNullTerminatedAscii(bytes: ByteArray, offset: Int, maxLen: Int): String {
        var len = 0
        while (len < maxLen && bytes[offset + len] != 0.toByte()) {
            len++
        }
        return String(bytes, offset, len, StandardCharsets.UTF_8)
    }

    /**
     * Monta os argumentos do `lpmake` preservando o tamanho físico exato da partição `super`,
     * os grupos dinâmicos, partições não modificadas (incluindo DLKMs/ODM) e o layout do slot `_b`.
     */
    fun buildLpmakeArguments(
        layout: SuperPartitionLayout,
        partitionImages: Map<String, File>,
        sparseOutput: Boolean,
        outputFile: File
    ): List<String> {
        val device = layout.primaryBlockDevice
        val deviceSpec = if (device.alignment > 0 || device.alignmentOffset > 0) {
            "${layout.superPartitionName}:${device.size}:${device.alignment}:${device.alignmentOffset}"
        } else {
            "${layout.superPartitionName}:${device.size}"
        }
        val args = mutableListOf(
            "--metadata-size", layout.metadataMaxSize.toString(),
            "--super-name", layout.superPartitionName,
            "--metadata-slots", layout.metadataSlotCount.toString(),
            "--device", deviceSpec
        )
        if (layout.logicalBlockSize != 4096) {
            args += listOf("--block-size", layout.logicalBlockSize.toString())
        }
        if (layout.isVirtualAb) {
            args += "--virtual-ab"
        }

        val resolvedSizesByPartition = linkedMapOf<String, Long>()
        val groupUsedBytes = linkedMapOf<String, Long>()
        for (part in layout.partitions) {
            val imageFile = partitionImages[part.name]?.takeIf { it.isFile && it.length() > 0L }
            val partSize = imageFile?.length() ?: 0L
            resolvedSizesByPartition[part.name] = partSize
            val groupName = layout.groups.getOrNull(part.groupIndex)?.name ?: "default"
            groupUsedBytes[groupName] = (groupUsedBytes[groupName] ?: 0L) + partSize
        }

        // Reserva de metadados + alinhamento para calcular capacidade máxima utilizável da super
        val reservedMetadataTotal =
            LP_PARTITION_RESERVED_BYTES +
                LP_METADATA_GEOMETRY_SIZE * 2L +
                layout.metadataMaxSize.toLong() * layout.metadataSlotCount.toLong() * 2L
        val alignmentBytes = maxOf(device.alignment.toLong(), layout.logicalBlockSize.toLong(), 4096L)
        val usableSuperCapacity = ((device.size - reservedMetadataTotal) / alignmentBytes) * alignmentBytes
        val totalUsedBytes = resolvedSizesByPartition.values.sum()
        require(totalUsedBytes <= usableSuperCapacity) {
            "As imagens recompiladas (${totalUsedBytes / (1024 * 1024)} MB) excedem a capacidade utilizável da partição super (${usableSuperCapacity / (1024 * 1024)} MB)."
        }

        for (group in layout.groups) {
            if (group.name.isBlank() || group.name == "default") continue
            val usedInGroup = groupUsedBytes[group.name] ?: 0L
            val effectiveMaxSize = when {
                group.maximumSize == 0L -> 0L
                usedInGroup <= group.maximumSize -> group.maximumSize
                else -> minOf(usableSuperCapacity, ((usedInGroup + alignmentBytes - 1L) / alignmentBytes) * alignmentBytes)
            }
            args += listOf("--group", "${group.name}:$effectiveMaxSize")
        }

        // Emite todas as partições não-_b (_a e sem sufixo) primeiro e todas as _b por último.
        // No AOSP liblp (builder.cpp:GrowPartition), partições "_b" usam PrioritizeSecondHalfOfSuper()
        // e são alocadas na segunda metade da super, enquanto "_a" ficam na primeira metade.
        // Se "_a" e "_b" forem intercaladas no lpmake, os extents ficam fora de ordem crescente e
        // ImageBuilder::CheckExtentOrdering() (images.cpp:433) aborta com código 73.
        val orderedPartitions = layout.partitions.sortedBy { if (it.name.endsWith("_b")) 1 else 0 }
        for (part in orderedPartitions) {
            val groupName = layout.groups.getOrNull(part.groupIndex)?.name?.ifBlank { "default" } ?: "default"
            val attr = if (part.isReadOnly) "readonly" else "none"
            val imageFile = partitionImages[part.name]?.takeIf { it.isFile && it.length() > 0L }
            val sizeBytes = imageFile?.length() ?: 0L
            args += listOf("--partition", "${part.name}:$attr:$sizeBytes:$groupName")
            if (imageFile != null) {
                args += listOf("--image", "${part.name}=${imageFile.absolutePath}")
            }
        }

        if (sparseOutput) {
            args += "--sparse"
        }
        args += listOf("--output", outputFile.absolutePath)
        return args
    }
}

/**
 * Divide qualquer imagem Android Sparse (`0xED26FF3A`) em múltiplos arquivos
 * `super.img_sparsechunk.0`, `.1`, ... `<= maxChunkBytes` (padrão Motorola: 256 MB,
 * abaixo de `0x10000000`), mantendo `total_blks` intacto em cada fatia para gravação
 * direta via `fastboot flash super super.img_sparsechunk.X` no bootloader (sem fastbootd).
 */
object SparseImageSplitter {
    const val SPARSE_MAGIC = 0xED26FF3A.toInt()
    const val CHUNK_TYPE_RAW = 0xCAC1
    const val CHUNK_TYPE_FILL = 0xCAC2
    const val CHUNK_TYPE_DONT_CARE = 0xCAC3
    const val CHUNK_TYPE_CRC32 = 0xCAC4
    const val SPARSE_HEADER_SIZE = 28
    const val CHUNK_HEADER_SIZE = 12
    const val DEFAULT_MOTOROLA_SPARSE_CHUNK_BYTES = 256_000_000L

    fun splitToSparseChunks(
        sparseInput: File,
        outputDir: File,
        filePrefix: String = "super.img_sparsechunk",
        maxChunkBytes: Long = DEFAULT_MOTOROLA_SPARSE_CHUNK_BYTES,
        onCheckCancelled: () -> Unit = {}
    ): List<File> {
        require(sparseInput.isFile && sparseInput.length() >= SPARSE_HEADER_SIZE) {
            "Arquivo sparse inválido: ${sparseInput.name}"
        }
        require(maxChunkBytes >= 1024L * 1024L) {
            "maxChunkBytes muito pequeno para fatiamento sparse: $maxChunkBytes"
        }
        if (!outputDir.exists()) outputDir.mkdirs()

        val createdFiles = mutableListOf<File>()
        val ioBuffer = ByteArray(64 * 1024)

        BufferedInputStream(FileInputStream(sparseInput), 256 * 1024).use { input ->
            val hdrBytes = ByteArray(SPARSE_HEADER_SIZE)
            readFully(input, hdrBytes, SPARSE_HEADER_SIZE)
            val hb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = hb.getInt(0)
            require(magic == SPARSE_MAGIC) {
                "${sparseInput.name} não possui cabeçalho Android sparse válido."
            }
            val major = hb.getShort(4).toInt() and 0xFFFF
            val fileHdrSz = hb.getShort(8).toInt() and 0xFFFF
            val chunkHdrSz = hb.getShort(10).toInt() and 0xFFFF
            val blkSz = hb.getInt(12).toLong() and 0xFFFFFFFFL
            val totalBlks = hb.getInt(16).toLong() and 0xFFFFFFFFL
            val totalChunks = hb.getInt(20).toLong() and 0xFFFFFFFFL

            require(major == 1 && fileHdrSz >= SPARSE_HEADER_SIZE && chunkHdrSz >= CHUNK_HEADER_SIZE && blkSz > 0L) {
                "Cabeçalho sparse incompatível em ${sparseInput.name} (major=$major, blkSz=$blkSz)."
            }
            if (fileHdrSz > SPARSE_HEADER_SIZE) {
                skipFully(input, (fileHdrSz - SPARSE_HEADER_SIZE).toLong())
            }

            val maxBudgetWithFooter = maxChunkBytes - CHUNK_HEADER_SIZE.toLong()
            require(maxBudgetWithFooter >= SPARSE_HEADER_SIZE + CHUNK_HEADER_SIZE * 2 + blkSz) {
                "maxChunkBytes insuficiente para um bloco de $blkSz bytes."
            }

            var currentOutFile: File? = null
            var currentOut: BufferedOutputStream? = null
            var sliceChunkCount = 0
            var sliceWrittenBytes = 0L
            var sliceCurrentBlock = 0L

            fun openSliceIfNeeded(atBlock: Long) {
                if (currentOut != null) return
                val sliceFile = File(outputDir, "$filePrefix.${createdFiles.size}")
                if (sliceFile.exists()) sliceFile.delete()
                val out = BufferedOutputStream(FileOutputStream(sliceFile), 256 * 1024)
                val outHdr = ByteBuffer.allocate(SPARSE_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(SPARSE_MAGIC)
                    putShort(1)
                    putShort(0)
                    putShort(SPARSE_HEADER_SIZE.toShort())
                    putShort(CHUNK_HEADER_SIZE.toShort())
                    putInt(blkSz.toInt())
                    putInt(totalBlks.toInt())
                    putInt(0) // total_chunks será atualizado ao fechar a fatia
                    putInt(0) // image_checksum
                }.array()
                out.write(outHdr)
                currentOutFile = sliceFile
                currentOut = out
                sliceChunkCount = 0
                sliceWrittenBytes = SPARSE_HEADER_SIZE.toLong()
                sliceCurrentBlock = 0L

                if (atBlock > 0L) {
                    writeChunkHeader(out, CHUNK_TYPE_DONT_CARE, atBlock, CHUNK_HEADER_SIZE.toLong())
                    sliceChunkCount++
                    sliceWrittenBytes += CHUNK_HEADER_SIZE.toLong()
                    sliceCurrentBlock = atBlock
                }
            }

            fun closeCurrentSlice() {
                val out = currentOut ?: return
                val file = currentOutFile ?: return
                if (sliceCurrentBlock < totalBlks) {
                    val trailingBlocks = totalBlks - sliceCurrentBlock
                    writeChunkHeader(out, CHUNK_TYPE_DONT_CARE, trailingBlocks, CHUNK_HEADER_SIZE.toLong())
                    sliceChunkCount++
                }
                out.flush()
                out.close()

                RandomAccessFile(file, "rw").use { raf ->
                    raf.seek(20L)
                    val countBytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(sliceChunkCount)
                        .array()
                    raf.write(countBytes)
                }

                createdFiles += file
                currentOut = null
                currentOutFile = null
                sliceChunkCount = 0
                sliceWrittenBytes = 0L
                sliceCurrentBlock = 0L
            }

            fun flushGapInOpenSlice(targetBlock: Long) {
                val out = currentOut ?: return
                val gap = targetBlock - sliceCurrentBlock
                if (gap > 0L) {
                    writeChunkHeader(out, CHUNK_TYPE_DONT_CARE, gap, CHUNK_HEADER_SIZE.toLong())
                    sliceChunkCount++
                    sliceWrittenBytes += CHUNK_HEADER_SIZE.toLong()
                    sliceCurrentBlock = targetBlock
                }
            }

            val chunkHdrBytes = ByteArray(CHUNK_HEADER_SIZE)
            var currentBlock = 0L

            try {
                for (chunkIdx in 0L until totalChunks) {
                    onCheckCancelled()
                    readFully(input, chunkHdrBytes, CHUNK_HEADER_SIZE)
                    val cb = ByteBuffer.wrap(chunkHdrBytes).order(ByteOrder.LITTLE_ENDIAN)
                    val chunkType = cb.getShort(0).toInt() and 0xFFFF
                    val chunkBlks = cb.getInt(4).toLong() and 0xFFFFFFFFL
                    val totalSz = cb.getInt(8).toLong() and 0xFFFFFFFFL
                    if (chunkHdrSz > CHUNK_HEADER_SIZE) {
                        skipFully(input, (chunkHdrSz - CHUNK_HEADER_SIZE).toLong())
                    }
                    val dataSz = totalSz - chunkHdrSz.toLong()
                    require(dataSz >= 0L) { "Chunk sparse corrompido (totalSz=$totalSz)." }

                    when (chunkType) {
                        CHUNK_TYPE_DONT_CARE -> {
                            if (dataSz > 0L) skipFully(input, dataSz)
                            currentBlock += chunkBlks
                        }

                        CHUNK_TYPE_CRC32 -> {
                            if (dataSz > 0L) skipFully(input, dataSz)
                        }

                        CHUNK_TYPE_FILL -> {
                            require(dataSz == 4L) { "CHUNK_TYPE_FILL inválido (dataSz=$dataSz)." }
                            val fillVal = ByteArray(4)
                            readFully(input, fillVal, 4)

                            if (currentOut != null) {
                                val gapHdr = if (currentBlock > sliceCurrentBlock) CHUNK_HEADER_SIZE.toLong() else 0L
                                val needed = gapHdr + CHUNK_HEADER_SIZE.toLong() + 4L
                                if (sliceWrittenBytes + needed > maxBudgetWithFooter) {
                                    closeCurrentSlice()
                                }
                            }
                            openSliceIfNeeded(currentBlock)
                            flushGapInOpenSlice(currentBlock)
                            val out = currentOut!!
                            writeChunkHeader(out, CHUNK_TYPE_FILL, chunkBlks, CHUNK_HEADER_SIZE.toLong() + 4L)
                            out.write(fillVal)
                            sliceChunkCount++
                            sliceWrittenBytes += CHUNK_HEADER_SIZE.toLong() + 4L
                            currentBlock += chunkBlks
                            sliceCurrentBlock = currentBlock
                        }

                        CHUNK_TYPE_RAW -> {
                            val expectedBytes = chunkBlks * blkSz
                            require(dataSz == expectedBytes) {
                                "CHUNK_TYPE_RAW inconsistente: dataSz=$dataSz esperado=$expectedBytes"
                            }
                            var remainingBlocks = chunkBlks
                            while (remainingBlocks > 0L) {
                                onCheckCancelled()
                                if (currentOut != null) {
                                    val gapHdr = if (currentBlock > sliceCurrentBlock) CHUNK_HEADER_SIZE.toLong() else 0L
                                    val minNeeded = gapHdr + CHUNK_HEADER_SIZE.toLong() + blkSz
                                    if (sliceWrittenBytes + minNeeded > maxBudgetWithFooter) {
                                        closeCurrentSlice()
                                    }
                                }
                                openSliceIfNeeded(currentBlock)
                                val gapHdr = if (currentBlock > sliceCurrentBlock) CHUNK_HEADER_SIZE.toLong() else 0L
                                val availablePayloadBytes =
                                    maxBudgetWithFooter - sliceWrittenBytes - gapHdr - CHUNK_HEADER_SIZE.toLong()
                                val fitBlocks = minOf(remainingBlocks, availablePayloadBytes / blkSz)
                                require(fitBlocks > 0L) { "Espaço insuficiente na fatia sparse para bloco RAW." }

                                flushGapInOpenSlice(currentBlock)
                                val out = currentOut!!
                                val payloadBytes = fitBlocks * blkSz
                                writeChunkHeader(out, CHUNK_TYPE_RAW, fitBlocks, CHUNK_HEADER_SIZE.toLong() + payloadBytes)
                                copyExactBytes(input, out, payloadBytes, ioBuffer, onCheckCancelled)
                                sliceChunkCount++
                                sliceWrittenBytes += CHUNK_HEADER_SIZE.toLong() + payloadBytes
                                currentBlock += fitBlocks
                                sliceCurrentBlock = currentBlock
                                remainingBlocks -= fitBlocks

                                if (remainingBlocks > 0L) {
                                    closeCurrentSlice()
                                }
                            }
                        }

                        else -> throw IllegalArgumentException(
                            "Tipo de chunk sparse desconhecido: 0x${chunkType.toString(16)}"
                        )
                    }
                }

                if (currentOut != null) {
                    closeCurrentSlice()
                } else if (createdFiles.isEmpty()) {
                    openSliceIfNeeded(0L)
                    closeCurrentSlice()
                }
            } catch (error: Throwable) {
                runCatching { currentOut?.close() }
                runCatching { currentOutFile?.delete() }
                createdFiles.forEach { runCatching { it.delete() } }
                throw error
            }
        }

        return createdFiles
    }

    private fun writeChunkHeader(
        out: BufferedOutputStream,
        chunkType: Int,
        chunkBlocks: Long,
        totalBytes: Long
    ) {
        val hdr = ByteBuffer.allocate(CHUNK_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(chunkType.toShort())
            putShort(0)
            putInt(chunkBlocks.toInt())
            putInt(totalBytes.toInt())
        }.array()
        out.write(hdr)
    }

    private fun readFully(input: BufferedInputStream, dest: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val read = input.read(dest, offset, length - offset)
            if (read == -1) throw IllegalStateException("Fim inesperado do arquivo sparse.")
            offset += read
        }
    }

    private fun skipFully(input: BufferedInputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val sink = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(sink, 0, minOf(sink.size.toLong(), remaining).toInt())
                if (read == -1) throw IllegalStateException("Fim inesperado ao pular bytes do arquivo sparse.")
                remaining -= read.toLong()
            }
        }
    }

    private fun copyExactBytes(
        input: BufferedInputStream,
        output: BufferedOutputStream,
        byteCount: Long,
        buffer: ByteArray,
        onCheckCancelled: () -> Unit
    ) {
        var remaining = byteCount
        while (remaining > 0L) {
            onCheckCancelled()
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) throw IllegalStateException("Fim inesperado ao copiar chunk RAW sparse.")
            output.write(buffer, 0, read)
            remaining -= read.toLong()
        }
    }
}
