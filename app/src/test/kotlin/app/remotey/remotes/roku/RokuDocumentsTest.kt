package app.remotey.remotes.roku

import app.remotey.core.TvApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RokuDocumentsTest {

    private fun info(vararg fields: Pair<String, String>) = RokuDeviceInfo.parse(
        "<device-info><serial-number>X1</serial-number>" +
            fields.joinToString("") { (tag, value) -> "<$tag>$value</$tag>" } +
            "</device-info>",
    )!!

    @Test
    fun `names a Roku as its owner did, then as it calls itself`() {
        val friendly = "friendly-device-name" to "58&quot; Onn Roku TV"

        assertEquals("Den", info("user-device-name" to "Den", friendly).name)
        assertEquals("58\" Onn Roku TV", info(friendly).name)
        assertEquals("Onn Roku TV", info("friendly-model-name" to "Onn Roku TV").name)
        assertEquals("Roku 3", info("model-name" to "Roku 3").name)
        assertEquals("Roku Ultra", info("model-name" to "Ultra").name)
        assertEquals("Roku", info().name)
    }

    @Test
    fun `falls back to the device id, and needs one of the two`() {
        assertEquals("D1", RokuDeviceInfo.parse("<device-info><device-id>D1</device-id></device-info>")?.id)
        assertNull(RokuDeviceInfo.parse("<device-info></device-info>"))
        assertNull(RokuDeviceInfo.parse("<root><serial-number>X1</serial-number></root>"))
    }

    @Test
    fun `keeps only channels from the app list`() {
        val xml = """
            <apps>
                <app id="tvinput.hdmi1" type="tvin" version="1.0.0">Blu-ray</app>
                <app id="31012" type="menu" version="1.9.0">Movie Store</app>
                <app id="55545" type="ssvr" version="2.1.4">Screensaver</app>
                <app id="2285" subtype="rsga" type="appl" version="4.3">Hulu</app>
                <app id="12" type="appl" version="9.0">Tom &amp; Jerry&#8482;</app>
            </apps>
        """

        assertEquals(listOf(TvApp("2285", "Hulu"), TvApp("12", "Tom & Jerry™")), parseRokuApps(xml))
    }

    @Test
    fun `encodes everything a URL could misread`() {
        assertEquals("a-Z0.9_~", RokuEcp.encode("a-Z0.9_~"))
        assertEquals("%20%2B%2F%3F%23%25%26", RokuEcp.encode(" +/?#%&"))
        assertEquals("%E2%82%AC%F0%9F%98%80", RokuEcp.encode("€😀"))
    }
}
