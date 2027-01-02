package br.dev.castle.shell

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressTest {

    @Test
    fun `without a scheme, https comes before http`() {
        assertEquals(
            listOf("https://192.168.0.10:8000/", "http://192.168.0.10:8000/"),
            Address.candidates(" 192.168.0.10:8000 ")
        )
    }

    @Test
    fun `a scheme is kept`() {
        assertEquals(listOf("http://papers.home/"), Address.candidates("http://papers.home"))
    }

    @Test
    fun `a path prefix is kept, and always ends in a slash`() {
        assertEquals("https://example.org/papers/", Address.normalize("https://Example.org:443/papers"))
        assertEquals("https://example.org/papers/", Address.normalize("https://example.org/papers/index.html?a=1#b"))
    }

    @Test
    fun `what isn't an address is refused`() {
        for (typed in listOf("", "  ", "ftp://host", "javascript://x", "two words", "http://", "http://user:pw@host")) {
            assertEquals(typed, emptyList<String>(), Address.candidates(typed))
        }
    }

    @Test
    fun `the origin has no path and no standard port`() {
        assertEquals("http://host", Address.origin("http://HOST:80/a/b"))
        assertEquals("http://host:8093", Address.origin("http://host:8093/a"))
        assertEquals("http://[fd00::1]:8000", Address.origin("http://[fd00::1]:8000/"))
        assertNull(Address.origin("blob:http://host/1"))
    }

    @Test
    fun `local addresses`() {
        for (ip in listOf("10.0.0.1", "172.16.3.4", "192.168.0.10", "169.254.1.1", "100.100.1.1", "fd12::1", "fe80::1")) {
            assertTrue(ip, Address.isLocal(InetAddress.getByName(ip)))
        }
        for (ip in listOf("1.1.1.1", "172.32.0.1", "100.128.0.1", "2606:4700::1111", "127.0.0.1")) {
            assertFalse(ip, Address.isLocal(InetAddress.getByName(ip)))
        }
    }
}
