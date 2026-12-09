package com.stomo.builder.engine

import java.io.File
import org.junit.Assert.assertEquals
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
            "Stomo-XT2401_1-edge+24-15-build-tip-EROFS-EXT4-T1TRS33.12-45-6-20261204_212000.zip",
            filename
        )
    }

    @Test
    fun includesF2fsWhenItIsTheDetectedFilesystem() = withBuildProp { buildProp ->
        val filename = RomArchiveNaming.createFilename(
            buildProp,
            listOf(FsType.F2FS),
            "20261204_212000"
        )

        assertTrue(filename.contains("-build-tip-F2FS-"))
    }

    @Test
    fun insertsMaintainerBeforeTimestampAndBuildsInstallerIdentity() = withBuildProp(
        """
            ro.product.product.model=Motorola Edge 50 Ultra
            ro.product.product.name=ctwo_g
            ro.product.build.version.release=17
            ro.product.build.id=A171UVM-A171-ST8
            ro.product.device=A171UVM
        """.trimIndent()
    ) { buildProp ->
        val metadata = RomArchiveNaming.createMetadata(
            buildProp,
            listOf(FsType.EROFS),
            "20261208_050024",
            "allexwin50"
        )

        assertEquals(
            "Stomo-Motorola_Edge_50_Ultra-ctwo_g-17-build-tip-EROFS-A171UVM-A171-ST8-Maintainer-allexwin50-20261208_050024.zip",
            metadata.filename
        )
        assertEquals(
            RomBuildIdentity("17", "Motorola Edge 50 Ultra", "A171UVM", "allexwin50"),
            metadata.identity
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

            assertTrue(filename.contains("Stomo-XT2401_1-edge+24-15-build-tip-EROFS"))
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
