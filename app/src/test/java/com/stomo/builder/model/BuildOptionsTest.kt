package com.stomo.builder.model

import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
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
}
