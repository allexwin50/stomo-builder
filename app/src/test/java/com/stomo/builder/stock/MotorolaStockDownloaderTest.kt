package com.stomo.builder.stock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotorolaStockDownloaderTest {
    @Test
    fun extractsJwtAndHex32TokensFromSoftwareFixCallbackUris() {
        val jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTYifQ.signature123"
        assertEquals(
            jwt,
            MotorolaStockProtocol.extractAuthTokenFromInput("softwareFix://authcallback?Authorization=$jwt")
        )

        val hex32 = "d661434a5aef446db5aa6f104297f0a3"
        assertEquals(
            hex32,
            MotorolaStockProtocol.extractAuthTokenFromInput(
                "softwarefix://callback?fullName=User&Authorization=$hex32"
            )
        )
        assertNull(MotorolaStockProtocol.extractAuthTokenFromInput("https://lsa.lenovo.com/Tips/lenovoIdSuccess.html?code=abc123"))
    }

    @Test
    fun extractsXtModelCodeFromDeviceModelAndLogs() {
        assertEquals(
            "XT2401-1",
            MotorolaStockProtocol.extractXtModelCode("motorola edge 50 ultra", "XT2401-1")
        )
        assertEquals(
            "XT2435-1",
            MotorolaStockProtocol.extractXtModelCode("Device SKU: xt2435-1 retbr")
        )
        assertNull(MotorolaStockProtocol.extractXtModelCode("motorola edge 50 ultra", "ctwo_g"))
    }

    @Test
    fun validatesImeiAndSerialIdentifiers() {
        val imei = MotorolaStockProtocol.classifyDeviceIdentifier("3548 1209-1234567")
        assertEquals(DeviceIdentifierKind.IMEI, imei?.kind)
        assertEquals("354812091234567", imei?.value)

        val serial = MotorolaStockProtocol.classifyDeviceIdentifier("ZY22H8ABCD")
        assertEquals(DeviceIdentifierKind.SERIAL, serial?.kind)
        assertEquals("ZY22H8ABCD", serial?.value)

        assertNull(MotorolaStockProtocol.classifyDeviceIdentifier("123"))
        assertFalse(MotorolaStockProtocol.isValidSessionToken("short"))
    }

    @Test
    fun collapsesDuplicateGlobalBuildsAcrossCarriers() {
        val item1 = MotorolaFirmwareItem(
            modelName = "XT2401-1",
            marketName = "motorola edge 50 ultra",
            carrier = "retbr",
            queriedCarrier = "retbr",
            platform = "QCOM",
            fingerPrint = "motorola/ctwo_g/ctwo:15/V1",
            romName = "CTWO_G_V1.zip",
            romUri = "https://cdn.example.com/a/CTWO_G_V1.zip?sig=1",
            publishDate = "2026-10-01",
            sizeBytes = 5_000_000_000L,
            isFastboot = true
        )
        val item2 = item1.copy(
            carrier = "retla",
            queriedCarrier = "retla",
            romUri = "https://cdn.example.com/b/CTWO_G_V1.zip?sig=2"
        )
        val item3 = item1.copy(
            carrier = "reteu",
            queriedCarrier = "reteu",
            romName = "CTWO_G_V2_EU.zip",
            romUri = "https://cdn.example.com/c/CTWO_G_V2_EU.zip?sig=3"
        )
        val deduped = MotorolaStockProtocol.deduplicateFirmwares(listOf(item1, item2, item3))
        assertEquals(2, deduped.size)
        assertEquals("CTWO_G_V1.zip", deduped[0].romName)
        assertEquals("CTWO_G_V2_EU.zip", deduped[1].romName)
        assertTrue(
            MotorolaStockProtocol.rewriteLoginRedirectUri("https://passport-glb.lenovo.com/auth?state=1&redirect_uri=old")
                .contains("lenovoIdSuccess.html")
        )
    }
}
