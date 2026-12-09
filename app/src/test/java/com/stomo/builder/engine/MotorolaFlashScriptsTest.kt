package com.stomo.builder.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotorolaFlashScriptsTest {
    @Test
    fun createsImageSizedLogicalPartitionsWithoutStoppingOnFastbootFailure() {
        val plan = MotorolaFlashPlan(
            listOf(MotorolaFlashStep("flash", "boot", "boot.img", null))
        )
        val identity = RomBuildIdentity("15", "Motorola Edge 50 Ultra", "A171UVM", "allexwin50")
        val sizes = mapOf(
            "product" to 4_096_000_000L,
            "system" to 819_200_000L,
            "system_ext" to 704_000_000L,
            "vendor" to 602_112_000L
        )
        val commands = MotorolaFlashScripts.renderBatch(
            plan,
            sizes,
            identity
        ) {}
        val shell = MotorolaFlashScripts.renderShell(plan, sizes, identity) {}

        assertEquals(
            "fastboot create-logical-partition product_a 4096000000",
            commands.lineSequence()
                .firstOrNull { it.contains("create-logical-partition product_a") }
        )
        assertTrue(commands.contains("@echo STOMO OS"))
        assertTrue(commands.contains("@echo Android version: 15"))
        assertTrue(commands.contains("@echo Device name: Motorola Edge 50 Ultra"))
        assertTrue(commands.contains("@echo Device codename: A171UVM"))
        assertTrue(commands.contains("@echo Maintainer: allexwin50"))
        assertFalse(commands.contains("errorlevel"))
        assertFalse(shell.contains("set -e"))
        assertTrue(shell.contains("printf '%s\\n' 'STOMO OS'"))
        assertTrue(shell.contains("Maintainer: allexwin50"))
    }

    @Test
    fun replacesSuperSparseChunkFlashesWithUnsuffixedRebuiltPartitionFlashes() {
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
                "fastboot delete-logical-partition product_a",
                "fastboot delete-logical-partition product_b",
                "fastboot delete-logical-partition system_a",
                "fastboot delete-logical-partition system_b",
                "fastboot delete-logical-partition system_ext_a",
                "fastboot delete-logical-partition system_ext_b",
                "fastboot delete-logical-partition vendor_a",
                "fastboot delete-logical-partition vendor_b",
                "fastboot create-logical-partition product_a 4096000000",
                "fastboot create-logical-partition product_b 4096000000",
                "fastboot create-logical-partition system_a 819200000",
                "fastboot create-logical-partition system_b 819200000",
                "fastboot create-logical-partition system_ext_a 704000000",
                "fastboot create-logical-partition system_ext_b 704000000",
                "fastboot create-logical-partition vendor_a 602112000",
                "fastboot create-logical-partition vendor_b 602112000",
                "fastboot flash product product.img",
                "fastboot flash system system.img",
                "fastboot flash system_ext system_ext.img",
                "fastboot flash vendor vendor.img",
                "fastboot reboot"
            ),
            commands
        )
    }

    @Test
    fun emitsOnlySelectedLogicalPartitionCommandsAndImages() {
        val plan = MotorolaFlashPlan(
            listOf(
                MotorolaFlashStep("flash", "boot", "boot.img", null),
                MotorolaFlashStep("flash", "super", "super.img_sparsechunk.0", null),
                MotorolaFlashStep("flash", "system", "system.img", null),
                MotorolaFlashStep("erase", "vendor_a", null, null)
            )
        )
        val commands = MotorolaFlashScripts.renderCommands(
            plan.steps,
            mapOf("system" to 819_200_000L)
        ) {}

        assertTrue(commands.contains("fastboot delete-logical-partition system_a"))
        assertTrue(commands.contains("fastboot create-logical-partition system_b 819200000"))
        assertTrue(commands.contains("fastboot flash system system.img"))
        assertEquals(1, commands.lineSequence().count { it == "fastboot flash system system.img" })
        assertFalse(commands.contains("product.img"))
        assertFalse(commands.contains("fastboot flash super"))
        assertTrue(commands.contains("fastboot flash boot boot.img"))
        assertFalse(commands.contains("fastboot delete-logical-partition product_a"))
        assertFalse(commands.contains("fastboot erase vendor_a"))
        assertFalse(commands.contains("fastboot delete-logical-partition vendor_a"))
    }

    @Test
    fun emitsNoLogicalPartitionOperationsWhenNoImageIsSelected() {
        val commands = MotorolaFlashScripts.renderCommands(
            emptyList(),
            emptyMap()
        ) {}

        assertFalse(commands.contains("logical-partition"))
        assertFalse(commands.contains("fastboot flash system"))
        assertTrue(commands.contains("fastboot reboot"))
    }
}
