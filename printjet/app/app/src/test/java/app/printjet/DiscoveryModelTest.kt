package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Test

class DiscoveryModelTest {

    @Test
    fun serviceTypesNormalizeAcrossAndroidVersions() {
        assertEquals("_ipp._tcp", normalizeType("_ipp._tcp."))
        assertEquals("_ipp._tcp", normalizeType("._ipp._tcp"))
        assertEquals("_ipps._tcp", normalizeType("_ipps._tcp.local."))
        assertEquals(Transport.IPP, Transport.fromServiceType("._ipp._tcp"))
        assertEquals(Transport.LPD, Transport.fromServiceType("_printer._tcp."))
    }

    private fun ep(t: Transport, attrs: Map<String, String> = emptyMap()) =
        Endpoint(t, "Office Laser [A1B2]", "192.168.1.42", if (t == Transport.APPSOCKET) 9100 else 631, attrs)

    @Test
    fun primaryEndpointPrefersIppOverLegacyTransports() {
        val p = DiscoveredPrinter("192.168.1.42", listOf(ep(Transport.LPD), ep(Transport.APPSOCKET), ep(Transport.IPP)))
        assertEquals(Transport.IPP, p.primary.transport)
        assertEquals(listOf(Transport.IPP, Transport.APPSOCKET, Transport.LPD), p.transports)
    }

    @Test
    fun titleComesFromTxtRecordThenServiceName() {
        val withTy = DiscoveredPrinter("k", listOf(ep(Transport.IPP, mapOf("ty" to "HP LaserJet Pro M404n"))))
        assertEquals("HP LaserJet Pro M404n", withTy.title)
        val withProduct = DiscoveredPrinter("k", listOf(ep(Transport.IPP, mapOf("product" to "(EPSON XP-4100)"))))
        assertEquals("EPSON XP-4100", withProduct.title)
        val bare = DiscoveredPrinter("k", listOf(ep(Transport.LPD)))
        assertEquals("Office Laser [A1B2]", bare.title)
    }

    @Test
    fun ipv6ScopeIsHiddenFromDisplay() {
        val p = DiscoveredPrinter("k", listOf(Endpoint(Transport.IPP, "x", "fe80::1%wlan0", 631, emptyMap())))
        assertEquals("fe80::1", p.displayHost)
    }
}
