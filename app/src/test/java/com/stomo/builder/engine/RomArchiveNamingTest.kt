package com.stomo.builder.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.stomo.builder.model.sanitizeMaintainerName

class RomArchiveNamingTest {
    @Test
    fun namesRomFromProductPropertiesAndAllDetectedFilesystems() = withBuildProp { buildProp ->
        val filename = RomArchiveNaming.createFilename(
            buildProp,
            listOf(FsType.EXT4, FsType.EROFS, FsType.EROFS),
            "20261204_212000"
        )
        assertEquals(
            "Stomo-XT2401_1-edge+24-15-EROFS-EXT4-T1TRS33.12-45-6-20261204_212000.zip",
            filename
        )
        assertFalse(filename.contains("build-tip"))
    }

    @Test
    fun includesF2fsWhenItIsTheDetectedFilesystem() = withBuildProp { buildProp ->
        val filename = RomArchiveNaming.createFilename(
            buildProp,
            listOf(FsType.F2FS),
            "20261204_212000"
        )
        assertTrue(filename.contains("-15-F2FS-"))
        assertFalse(filename.contains("build-tip"))
    }

    @Test
    fun stripsMotorolaPrefixProductSuffixAndBuildTipInZipFilename() = withBuildProp(
        """
            ro.product.product.model=motorola edge 50 ultra
            ro.product.product.name=ctwo_g
            ro.product.build.version.release=17
            ro.product.build.id=A171UVM-A171-ST8
            ro.product.device=ctwo_g
        """.trimIndent()
    ) { buildProp ->
        val metadata = RomArchiveNaming.createMetadata(
            buildProp,
            listOf(FsType.EROFS),
            "20261212_043214",
            "allexwin50"
        )
        assertEquals(
            "Stomo-edge_50_ultra-ctwo-17-EROFS-A171UVM-A171-ST8-Maintainer-allexwin50-20261212_043214.zip",
            metadata.filename
        )
        assertEquals(
            RomBuildIdentity("17", "motorola edge 50 ultra", "ctwo_g", "allexwin50"),
            metadata.identity
        )
    }

    @Test
    fun stripsMultiSegmentRegionalSuffixLikeGSysFromCodename() = withBuildProp(
        """
            ro.product.product.model=motorola edge 60 pro
            ro.product.product.name=cybert_g_sys
            ro.product.build.version.release=17
            ro.product.build.id=W1VVS37.1-1
            ro.product.device=cybert
        """.trimIndent()
    ) { buildProp ->
        val filename = RomArchiveNaming.createFilename(
            buildProp,
            listOf(FsType.EROFS),
            "20261212_043214"
        )
        assertEquals(
            "Stomo-edge_60_pro-cybert-17-EROFS-W1VVS37.1-1-20261212_043214.zip",
            filename
        )
    }

    @Test
    fun rejectsInvalidMaintainerAndSanitizesTypedInput() = withBuildProp { buildProp ->
        assertEquals("allexwin50", sanitizeMaintainerName("allexwin50"))
        assertEquals("llexwin50", sanitizeMaintainerName("állexwin50"))
        assertThrows(IllegalArgumentException::class.java) {
            RomArchiveNaming.createFilename(
                buildProp,
                listOf(FsType.EROFS),
                "20261204_212000",
                "allex!win"
            )
        }
    }

    @Test
    fun rejectsMissingBuildProperties() {
        withBuildProp(
            """
                ro.product.product.model=XT2401
                ro.product.product.name=edge
                ro.product.build.version.release=15
            """.trimIndent()
        ) { buildProp ->
            assertThrows(IllegalStateException::class.java) {
                RomArchiveNaming.createFilename(
                    buildProp,
                    listOf(FsType.EROFS),
                    "20261204_212000"
                )
            }
        }
    }

    @Test
    fun findsBuildPropWhenErofsPreservesPartitionName() {
        val root = kotlin.io.path.createTempDirectory("product-layout").toFile()
        try {
            val nestedBuildProp = File(root, "product_a/etc/build.prop")
            nestedBuildProp.parentFile.mkdirs()
            nestedBuildProp.writeText(
                """
                    ro.product.product.model=XT2401/1
                    ro.product.product.name=edge+24
                    ro.product.device=XT2401
                    ro.product.build.version.release=15
                    ro.product.build.id=T1TRS33.12-45-6
                """.trimIndent()
            )
            val filename = RomArchiveNaming.createFilename(
                File(root, "etc/build.prop"),
                listOf(FsType.EROFS),
                "20261204_212000"
            )
            assertTrue(filename.contains("Stomo-XT2401_1-edge+24-15-EROFS"))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun withBuildProp(block: (File) -> Unit) =
        withBuildProp(
            """
                ro.product.product.model=XT2401/1
                ro.product.product.name=edge+24
                ro.product.device=XT2401
                ro.product.build.version.release=15
                ro.product.build.id=T1TRS33.12-45-6
            """.trimIndent(),
            block
        )

    private fun withBuildProp(contents: String, block: (File) -> Unit) {
        val file = File.createTempFile("product-", ".build.prop")
        try {
            file.writeText(contents)
            block(file)
        } finally {
            file.delete()
        }
    }
}
