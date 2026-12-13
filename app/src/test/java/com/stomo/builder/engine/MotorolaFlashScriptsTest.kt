package com.stomo.builder.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotorolaFlashScriptsTest {
    @Test
    fun createsImageSizedLogicalPartitionsWithBootloaderRebootAndPauseBeforeFinalReboot() {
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
        val batch = MotorolaFlashScripts.renderBatch(plan, sizes, identity) {}
        val shell = MotorolaFlashScripts.renderShell(plan, sizes, identity) {}

        val batchLines = batch.lineSequence().toList()
        val shellLines = shell.lineSequence().toList()

        assertEquals(
            "fastboot create-logical-partition product_a 0",
            batchLines.firstOrNull { it.contains("create-logical-partition product_a") }
        )
        assertTrue(batch.contains("@echo STOMO OS"))
        assertTrue(batch.contains("@echo Android version: 15"))
        assertTrue(batch.contains("@echo Device name: Motorola Edge 50 Ultra"))
        assertTrue(batch.contains("@echo Device codename: A171UVM"))
        assertTrue(batch.contains("@echo Maintainer: allexwin50"))
        assertFalse(batch.contains("errorlevel"))
        assertFalse(shell.contains("set -e"))
        assertTrue(shell.contains("printf '%s\\n' 'STOMO OS'"))
        assertTrue(shell.contains("Maintainer: allexwin50"))

        val batchHeaderEnd = batchLines.indexOf("@echo Maintainer: allexwin50")
        val batchAdbIndex = batchLines.indexOf("adb reboot-bootloader")
        val batchFirstFastboot = batchLines.indexOf("fastboot flash boot boot.img")
        val batchPauseIndex = batchLines.indexOfFirst { it.startsWith("set /p ") }
        val batchRebootIndex = batchLines.lastIndexOf("fastboot reboot")
        assertTrue(batchHeaderEnd in 0 until batchAdbIndex)
        assertTrue(batchAdbIndex < batchFirstFastboot)
        assertTrue(batchPauseIndex in (batchFirstFastboot + 1) until batchRebootIndex)

        val shellHeaderEnd = shellLines.indexOf("printf '%s\\n' 'Maintainer: allexwin50'")
        val shellAdbIndex = shellLines.indexOf("adb reboot-bootloader")
        val shellFirstFastboot = shellLines.indexOf("fastboot flash boot boot.img")
        val shellPauseIndex = shellLines.indexOf("read -r _")
        val shellRebootIndex = shellLines.lastIndexOf("fastboot reboot")
        assertTrue(shellHeaderEnd in 0 until shellAdbIndex)
        assertTrue(shellAdbIndex < shellFirstFastboot)
        assertTrue(shellPauseIndex in (shellFirstFastboot + 1) until shellRebootIndex)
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
                "fastboot create-logical-partition product_a 0",
                "fastboot create-logical-partition product_b 0",
                "fastboot create-logical-partition system_a 0",
                "fastboot create-logical-partition system_b 0",
                "fastboot create-logical-partition system_ext_a 0",
                "fastboot create-logical-partition system_ext_b 0",
                "fastboot create-logical-partition vendor_a 0",
                "fastboot create-logical-partition vendor_b 0",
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
        assertTrue(commands.contains("fastboot create-logical-partition system_b 0"))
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

    @Test
    fun flashesRebuiltSuperSparseChunksInBootloaderWithoutFastbootd() {
        val steps = listOf(
            MotorolaFlashStep("oem", null, null, "fb_mode_set"),
            MotorolaFlashStep("flash", "boot", "boot.img", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.0", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.1", null),
            MotorolaFlashStep("flash", "super", "super.img_sparsechunk.2", null),
            MotorolaFlashStep("oem", null, null, "fb_mode_clear")
        )

        val commands = MotorolaFlashScripts.renderCommands(
            steps = steps,
            partitionSizes = emptyMap(),
            onLog = {},
            rebuiltSuperFiles = listOf("super.img_sparsechunk.0", "super.img_sparsechunk.1")
        ).lineSequence().filter(String::isNotBlank).toList()

        assertEquals(
            listOf(
                "fastboot oem fb_mode_set",
                "fastboot flash boot boot.img",
                "fastboot flash super super.img_sparsechunk.0",
                "fastboot flash super super.img_sparsechunk.1",
                "fastboot oem fb_mode_clear",
                "fastboot reboot"
            ),
            commands
        )
        assertFalse(commands.any { it.contains("reboot fastboot") })
        assertFalse(commands.any { it.contains("logical-partition") })
    }
}
