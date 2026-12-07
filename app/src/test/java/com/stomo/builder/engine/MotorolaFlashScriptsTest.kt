package com.stomo.builder.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotorolaFlashScriptsTest {
    @Test
    fun resizesOnlyTheActiveSlotAndStopsBatchOnFastbootFailure() {
        val plan = MotorolaFlashPlan(
            listOf(MotorolaFlashStep("flash", "boot", "boot.img", null))
        )
        val commands = MotorolaFlashScripts.renderBatch(
            plan,
            mapOf(
                "product" to 4_096_000_000L,
                "system" to 819_200_000L,
                "system_ext" to 704_000_000L,
                "vendor" to 602_112_000L
            )
        ) {}

        assertEquals(
            "fastboot resize-logical-partition product_%CURRENT_SLOT% 4096000000",
            commands.lineSequence()
                .firstOrNull { it.contains("resize-logical-partition product_%CURRENT_SLOT%") }
        )
        assert(commands.contains("fastboot getvar current-slot"))
        assert(!commands.contains("fastboot delete-logical-partition"))
        assert(commands.lineSequence().count { it == "if errorlevel 1 exit /b 1" } > 0)
    }

    @Test
    fun replacesSuperSparseChunkFlashesWithActiveSlotPartitionFlashes() {
        val steps = listOf(
            MotorolaFlashStep("flash", "boot", "boot.img", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.0", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.1", null),
            MotorolaFlashStep("oem", null, null, "fb_mode_clear")
        )

        val partitionSizes = mapOf(
            "product" to 4_096_000_000L,
            "system" to 819_200_000L,
            "system_ext" to 704_000_000L,
            "vendor" to 602_112_000L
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
                "current_slot=$(fastboot getvar current-slot 2>&1 | sed -n 's/.*current-slot: *//p' | tr -d '\\r')",
                "case \"$current_slot\" in a|b) ;; *) echo \"Could not determine active slot. Aborting.\" >&2; exit 1 ;; esac",
                "fastboot resize-logical-partition product_$current_slot 4096000000",
                "fastboot resize-logical-partition system_$current_slot 819200000",
                "fastboot resize-logical-partition system_ext_$current_slot 704000000",
                "fastboot resize-logical-partition vendor_$current_slot 602112000",
                "fastboot flash product_$current_slot product.img",
                "fastboot flash system_$current_slot system.img",
                "fastboot flash system_ext_$current_slot system_ext.img",
                "fastboot flash vendor_$current_slot vendor.img",
                "fastboot reboot"
            ),
            commands
        )
    }

    @Test
    fun checksExpectedDeviceProductBeforeFlashing() {
        val steps = listOf(MotorolaFlashStep("flash", "boot", "boot.img", null))
        val partitionSizes = mapOf(
            "product" to 4_096_000_000L,
            "system" to 819_200_000L,
            "system_ext" to 704_000_000L,
            "vendor" to 602_112_000L
        )

        val shellCommands = MotorolaFlashScripts.renderCommands(
            steps,
            partitionSizes,
            {},
            expectedProduct = "Panther"
        )
        val batchCommands = MotorolaFlashScripts.renderBatch(
            MotorolaFlashPlan(steps, "Panther"),
            partitionSizes
        ) {}

        assertTrue(shellCommands.indexOf("fastboot getvar product") < shellCommands.indexOf("fastboot flash boot"))
        assertTrue(shellCommands.contains("device_product\" = \"panther\""))
        assertTrue(batchCommands.contains("if /I not \"%DEVICE_PRODUCT%\"==\"panther\""))
    }
}
