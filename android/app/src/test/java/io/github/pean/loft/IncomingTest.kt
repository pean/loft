package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingTest {
    @Test
    fun `a plain address`() {
        val d = mailtoDraft("mailto:anna@x.se")!!
        assertEquals("anna@x.se", d.to)
        assertEquals("", d.subject)
    }

    @Test
    fun `fields are decoded and a plus stays a plus`() {
        val d = mailtoDraft("mailto:anna@x.se,bo@x.se?cc=cleo%40x.se&subject=Hello%20there%2C%20a+b&body=Line%201%0D%0ALine%202")!!
        assertEquals("anna@x.se,bo@x.se", d.to)
        assertEquals("cleo@x.se", d.cc)
        assertEquals("Hello there, a+b", d.subject)
        assertEquals("Line 1\nLine 2", d.text)
    }

    @Test
    fun `to may be in the query as well`() {
        assertEquals("anna@x.se, bo@x.se", mailtoDraft("mailto:anna@x.se?to=bo@x.se")!!.to)
        assertEquals("bo@x.se", mailtoDraft("mailto:?to=bo@x.se")!!.to)
    }

    @Test
    fun `other links are not mail`() {
        assertNull(mailtoDraft("https://x.se"))
    }
}
