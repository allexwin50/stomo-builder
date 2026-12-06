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

        val originalPartitionSizes = mapOf(
            "product" to 3_000_000_000L,
            "system" to 1_000_000_000L,
            "system_ext" to 800_000_000L,
            "vendor" to 700_000_000L
        )
        val partitionSizes = mapOf(
            "product" to 4_000_000_000L,
            "system" to 800_000_000L,
            "system_ext" to 700_000_000L,
            "vendor" to 600_000_000L
        )
        val commands = MotorolaFlashScripts.renderCommands(
            steps,
            originalPartitionSizes,
            partitionSizes
        ) {}
            .lineSequence()
            .filter(String::isNotBlank)
            .toList()

        assertEquals(
            listOf(
                "fastboot flash boot boot.img",
                "fastboot oem fb_mode_clear",
                "fastboot reboot fastboot",
                "fastboot resize-logical-partition system 800000000",
                "fastboot resize-logical-partition system_ext 700000000",
                "fastboot resize-logical-partition vendor 600000000",
                "fastboot resize-logical-partition product 4000000000",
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
