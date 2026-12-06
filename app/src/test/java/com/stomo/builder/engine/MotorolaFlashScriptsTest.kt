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

        val commands = MotorolaFlashScripts.renderCommands(steps) {}
            .lineSequence()
            .filter(String::isNotBlank)
            .toList()

        assertEquals(
            listOf(
                "fastboot flash boot boot.img",
                "fastboot oem fb_mode_clear",
                "fastboot reboot fastboot",
                "fastboot flash product product.img",
                "fastboot flash system system.img",
                "fastboot flash system_ext system_ext.img",
                "fastboot flash vendor vendor.img",
                "fastboot reboot"
            ),
            commands
        )
    }
}
