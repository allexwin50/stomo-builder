package com.stomo.builder.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildOptionsTest {
    @Test
    fun rebuildsAllFourImagesByDefaultAndAllowsPerImageSelection() {
        val defaults = BuildOptions()
        assertTrue(defaults.shouldRebuildImage("product_a"))
        assertTrue(defaults.shouldRebuildImage("system_a"))
        assertTrue(defaults.shouldRebuildImage("system_ext_a"))
        assertTrue(defaults.shouldRebuildImage("vendor_a"))

        val selected = defaults.copy(rebuildProductImage = false, rebuildVendorImage = false)
        assertFalse(selected.shouldRebuildImage("product"))
        assertTrue(selected.shouldRebuildImage("system"))
        assertTrue(selected.shouldRebuildImage("system_ext"))
        assertFalse(selected.shouldRebuildImage("vendor"))
    }

    @Test
    fun erofsCompressionLevelMustBeWithinSupportedRange() {
        assertThrows(IllegalArgumentException::class.java) {
            BuildOptions(erofsLevel = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BuildOptions(erofsLevel = 10)
        }
    }

    @Test
    fun allImagesUseTheSameDnaRebuildSettings() {
        val defaults = BuildOptions()
        val expected = defaults.imageSettingsFor("system_a")
        listOf("product_a", "system_a", "system_ext_a", "vendor_a").forEach { partition ->
            assertEquals(expected, defaults.imageSettingsFor(partition))
        }
        assertEquals(OutputFilesystem.AUTOMATIC, expected.outputFilesystem)
        assertEquals(ErofsCompression.LZ4HC, expected.erofsCompression)
        assertEquals(8, expected.erofsLevel)
        assertEquals(ImageContainerFormat.SPARSE, expected.imageContainerFormat)
        assertEquals(ImageSizeMode.AUTOMATIC, expected.imageSizeMode)
        assertFalse(expected.ext4ReadOnly)
        assertEquals(16 * 1024, expected.erofsClusterSizeBytes)
    }
}
