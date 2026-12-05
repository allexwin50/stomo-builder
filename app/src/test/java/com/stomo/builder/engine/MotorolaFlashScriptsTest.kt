package com.stomo.builder.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class MotorolaFlashScriptsTest {
    @Test
    fun replacesSuperSparseChunkFlashesWithFourRebuiltPartitionFlashes() {
        val steps = listOf(
            MotorolaFlashStep("flash", "boot", "boot.img", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.0", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.1", null),
            MotorolaFlashStep("oem", null, null, "fb_mode_clear")
        )

        val commands = MotorolaFlashScripts.renderCommands(steps) {}
            .lineSequence()
            .filter(String::isNotBlank)
            .toList()

        assertEquals(
            listOf(
                "fastboot flash boot boot.img",
                "fastboot oem fb_mode_clear",
                "fastboot reboot fastboot",
                "fastboot flash product_a product_a.img",
                "fastboot flash system_a system_a.img",
                "fastboot flash system_ext_a system_ext_a.img",
                "fastboot flash vendor_a vendor_a.img"
            ),
            commands
        )
    }
}
