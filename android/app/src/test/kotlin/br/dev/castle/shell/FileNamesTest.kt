package br.dev.castle.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class FileNamesTest {

    @Test
    fun `the encoded name wins`() {
        val header = """attachment; filename="Certid?o.pdf"; filename*=UTF-8''Certid%C3%A3o%201+2.pdf"""
        assertEquals("Certidão 1+2.pdf", FileNames.fromHeader(header, "content"))
    }

    @Test
    fun `plain and missing names`() {
        assertEquals("a b.zip", FileNames.fromHeader("""attachment; filename="a b.zip"""", "x"))
        assertEquals("a.zip", FileNames.fromHeader("attachment; filename=a.zip", "x"))
        assertEquals("x", FileNames.fromHeader(null, "x"))
        assertEquals("a.zip", FileNames.fromHeader("""attachment; filename="a.zip"; filename*=UTF-8''%ZZ""", "x"))
    }

    @Test
    fun `a name never leaves its folder`() {
        assertEquals("_.._etc_passwd", FileNames.safe("../../etc/passwd"))
        assertEquals("file", FileNames.safe(".."))
        assertEquals("hidden", FileNames.safe(".hidden"))
    }
}
