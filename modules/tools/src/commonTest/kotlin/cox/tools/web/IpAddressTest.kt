package cox.tools.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IpAddressTest {
    @Test
    fun whatIsNotOnThePublicInternetIsNotPublic() {
        val refused =
            listOf(
                "0.0.0.0",
                "10.0.0.1",
                "100.100.100.200",
                "127.0.0.1",
                "127.255.255.254",
                "168.63.129.16",
                "169.254.169.254",
                "172.16.0.1",
                "172.31.255.255",
                "192.168.1.1",
                "198.18.0.1",
                "224.0.0.1",
                "255.255.255.255",
                "::",
                "::1",
                "::127.0.0.1",
                "fe80::1",
                "fc00::1",
                "fd00:ec2::254",
                "ff02::1",
                "::ffff:127.0.0.1",
                "::ffff:a9fe:a9fe",
                "64:ff9b::10.0.0.1",
                "64:ff9b:1::1",
                "2001:0:5ef5:79fb::1",
                "2001:db8::1",
                "2002:7f00:1::",
            )
        for (text in refused) assertFalse(address(text).isPublic, text)
    }

    @Test
    fun theRestIsPublicUpToTheEdgesOfTheBlocks() {
        val allowed =
            listOf(
                "1.1.1.1",
                PUBLIC,
                "9.255.255.255",
                "11.0.0.0",
                "100.63.255.255",
                "100.128.0.0",
                "172.15.255.255",
                "172.32.0.0",
                "223.255.255.255",
                "2606:4700::1111",
                "2001:4860:4860::8888",
                "::ffff:1.1.1.1",
                "64:ff9b::1.1.1.1",
            )
        for (text in allowed) assertTrue(address(text).isPublic, text)
    }

    @Test
    fun onlyTheOneSpellingOfAnIpv4AddressIsRead() {
        for (text in listOf(
            "127.1",
            "0177.0.0.1",
            "0x7f.0.0.1",
            "2130706433",
            "1.2.3.256",
            "1.2.3.",
            "1.2.3.4.5",
            "",
        )) {
            assertNull(IpAddress.parse(text), text)
        }
    }

    @Test
    fun brokenIpv6IsNotAnAddress() {
        for (text in listOf(
            ":",
            ":::",
            "1::2::3",
            "1:2:3:4:5:6:7",
            "1:2:3:4:5:6:7:8:9",
            "1:2:3:4:5:6:7::8",
            "12345::",
            "g::",
        )) {
            assertNull(IpAddress.parse(text), text)
        }
        assertEquals("2001:db8:0:0:0:0:0:1", address("2001:DB8::1").toString())
        assertEquals(address("::ffff:1.2.3.4"), address("::ffff:102:304"))
        assertEquals(address(PUBLIC), IpAddress.of(address(PUBLIC).toByteArray()))
    }
}
