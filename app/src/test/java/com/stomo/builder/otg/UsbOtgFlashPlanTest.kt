package com.stomo.builder.otg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbOtgFlashPlanTest {
    @Test
    fun parsesStomoFlashScriptSkippingAdbAndPrompts() {
        val script = """
            #!/bin/sh
            printf '%s\n' 'STOMO OS'
            adb reboot-bootloader
            fastboot getvar max-sparse-size
            fastboot oem fb_mode_set
            fastboot flash boot boot.img
            fastboot erase userdata
            fastboot reboot fastboot
            fastboot delete-logical-partition product_a
            fastboot create-logical-partition product_a 0
            fastboot flash product product.img
            read -r _
            fastboot reboot
        """.trimIndent()

        val steps = OtgFlashPlanParser.parseFastbootScript(script, keepUserData = false)
        assertEquals(9, steps.size)
        assertEquals(OtgFlashStep.GetVar("max-sparse-size"), steps[0])
        assertEquals(OtgFlashStep.Oem("fb_mode_set"), steps[1])
        assertEquals(OtgFlashStep.Flash("boot", "boot.img"), steps[2])
        assertEquals(OtgFlashStep.Erase("userdata"), steps[3])
        assertEquals(OtgFlashStep.RebootFastboot, steps[4])
        assertEquals(OtgFlashStep.DeleteLogicalPartition("product_a"), steps[5])
        assertEquals(OtgFlashStep.CreateLogicalPartition("product_a", 0L), steps[6])
        assertEquals(OtgFlashStep.Flash("product", "product.img"), steps[7])
        assertEquals(OtgFlashStep.RebootSystem, steps[8])
    }

    @Test
    fun parsesMotorolaStockXmlAndSkipsUserdataEraseWhenKeepingData() {
        val xml = """
            <flashing>
              <steps interface="AP">
                <step var="max-sparse-size" operation="getvar"/>
                <step var="fb_mode_set" operation="oem"/>
                <step filename="boot.img" operation="flash" partition="boot"/>
                <step filename="super.img_sparsechunk.0" operation="flash" partition="super"/>
                <step operation="erase" partition="userdata"/>
                <step var="fb_mode_clear" operation="oem"/>
              </steps>
            </flashing>
        """.trimIndent()

        val steps = OtgFlashPlanParser.parseMotorolaXml(xml, keepUserData = true)
        assertFalse(steps.any { it is OtgFlashStep.Erase && it.partition == "userdata" })
        assertTrue(steps.contains(OtgFlashStep.Flash("super", "super.img_sparsechunk.0")))
        assertEquals(OtgFlashStep.RebootSystem, steps.last())
    }

    @Test
    fun rejectsPathTraversalInFlashImagePath() {
        val malicious = "fastboot flash boot ../evil.img"
        assertThrows(IllegalArgumentException::class.java) {
            OtgFlashPlanParser.parseFastbootScript(malicious)
        }
    }

    @Test
    fun prioritizesStomoFlashAndServiceScriptsOverStockXmlInsideStomoZip() {
        val candidates = listOf(
            OtgZipPlanCandidate("flashfile.xml", "<flashing><steps><step operation=\"flash\" partition=\"super\" filename=\"super.img_sparsechunk.0\"/></steps></flashing>"),
            OtgZipPlanCandidate("servicefile.xml", "<flashing><steps><step operation=\"flash\" partition=\"super\" filename=\"super.img_sparsechunk.0\"/></steps></flashing>"),
            OtgZipPlanCandidate("flashfile.sh", "#!/bin/sh\nfastboot flash boot boot.img\nfastboot erase userdata\nfastboot reboot"),
            OtgZipPlanCandidate("servicefile.sh", "#!/bin/sh\nfastboot flash boot boot.img\nfastboot reboot")
        )

        val cleanInstall = OtgFlashPlanParser.selectZipPlanSource(candidates, keepUserData = false)
        assertEquals(OtgRomPackageType.STOMO_OS, cleanInstall?.packageType)
        assertEquals("flashfile.sh", cleanInstall?.entryPath)
        assertTrue(cleanInstall?.isScript == true)

        val keepDataInstall = OtgFlashPlanParser.selectZipPlanSource(candidates, keepUserData = true)
        assertEquals(OtgRomPackageType.STOMO_OS, keepDataInstall?.packageType)
        assertEquals("servicefile.sh", keepDataInstall?.entryPath)
        assertTrue(keepDataInstall?.isScript == true)

        val stockOnly = OtgFlashPlanParser.selectZipPlanSource(
            candidates.filter { it.entryPath.endsWith(".xml") },
            keepUserData = true
        )
        assertEquals(OtgRomPackageType.MOTOROLA_STOCK, stockOnly?.packageType)
        assertEquals("servicefile.xml", stockOnly?.entryPath)
        assertFalse(stockOnly?.isScript == true)
    }
}
