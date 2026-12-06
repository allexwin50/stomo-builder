package com.stomo.builder.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class MotorolaFlashScriptsTest {
    @Test
    fun replacesSuperSparseChunkFlashesWithUnsuffixedRebuiltPartitionFlashes() {
        val steps = listOf(
            MotorolaFlashStep("flash", "boot", "boot.img", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.0", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.1", null),
            MotorolaFlashStep("oem", null, null, "fb_mode_clear")
        )

        val partitionSizes = mapOf(
            "product" to 4_000_000_000L,
            "system" to 800_000_000L,
            "system_ext" to 700_000_000L,
            "vendor" to 600_000_000L
        )
        val commands = MotorolaFlashScripts.renderCommands(steps, partitionSizes) {}
            .lineSequence()
            .filter(String::isNotBlank)
            .toList()

        assertEquals(
            listOf(
                "fastboot flash boot boot.img",
                "fastboot oem fb_mode_clear",
                "fastboot reboot fastboot",
                "fastboot delete-logical-partition product_a",
                "fastboot delete-logical-partition product_b",
                "fastboot delete-logical-partition system_a",
                "fastboot delete-logical-partition system_b",
                "fastboot delete-logical-partition system_ext_a",
                "fastboot delete-logical-partition system_ext_b",
                "fastboot delete-logical-partition vendor_a",
                "fastboot delete-logical-partition vendor_b",
                "fastboot create-logical-partition product_a 4000000000",
                "fastboot create-logical-partition product_b 4000000000",
                "fastboot create-logical-partition system_a 800000000",
                "fastboot create-logical-partition system_b 800000000",
                "fastboot create-logical-partition system_ext_a 700000000",
                "fastboot create-logical-partition system_ext_b 700000000",
                "fastboot create-logical-partition vendor_a 600000000",
                "fastboot create-logical-partition vendor_b 600000000",
                "fastboot flash product_a product.img",
                "fastboot flash product_b product.img",
                "fastboot flash system_a system.img",
                "fastboot flash system_b system.img",
                "fastboot flash system_ext_a system_ext.img",
                "fastboot flash system_ext_b system_ext.img",
                "fastboot flash vendor_a vendor.img",
                "fastboot flash vendor_b vendor.img",
                "fastboot reboot"
            ),
            commands
        )
    }
}
