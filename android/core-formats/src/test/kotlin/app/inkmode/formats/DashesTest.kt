package app.inkmode.formats

import kotlin.test.Test
import kotlin.test.assertEquals

class DashesTest {

    @Test
    fun `typewriter dashes become dashes`() {
        assertEquals("— Изрядно сказано! — сказал он.", Dashes.normalize("-- Изрядно сказано! -- сказал он."))
        assertEquals("— Да кто его отец?", Dashes.normalize("- Да кто его отец?"))
        assertEquals("Он ушёл — и всё.", Dashes.normalize("Он ушёл - и всё."))
        assertEquals("the house—and then", Dashes.normalize("the house--and then"))
        assertEquals("Он ушёл —", Dashes.normalize("Он ушёл -"))
    }

    @Test
    fun `hyphens inside words and numbers stay`() {
        assertEquals("по-своему, -5 градусов, 1941-1945", Dashes.normalize("по-своему, -5 градусов, 1941-1945"))
    }

    @Test
    fun `a typewriter dash between numbers is an en dash`() {
        assertEquals("в 1977–1979 годах, с. 15–20", Dashes.normalize("в 1977--1979 годах, с. 15--20"))
        // Words around numbers keep the em dash, and dashes already set are not touched.
        assertEquals("год—1977 и 1941—1945", Dashes.normalize("год--1977 и 1941—1945"))
    }
}
