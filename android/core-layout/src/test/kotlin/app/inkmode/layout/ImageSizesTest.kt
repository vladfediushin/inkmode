package app.inkmode.layout

import app.inkmode.model.ResourceProvider
import kotlin.test.Test
import kotlin.test.assertEquals

class ImageSizesTest {

    @Test
    fun `each image of a book is read once for its size, however often it is measured`() {
        val opened = mutableListOf<String>()
        val resources = ResourceProvider { path -> opened += path; if (path == "a.png") byteArrayOf(1) else null }
        val decode: (ByteArray) -> ImageSize? = { ImageSize(300, 200) }
        repeat(3) {
            assertEquals(ImageSize(300, 200), ImageSizes.get(resources, "a.png", decode))
            assertEquals(ImageSize(0, 0), ImageSizes.get(resources, "missing.png", decode))
        }
        assertEquals(listOf("a.png", "missing.png"), opened)

        // Another book is another set of images, even with the same paths.
        val other = ResourceProvider { byteArrayOf(2) }
        assertEquals(ImageSize(10, 10), ImageSizes.get(other, "a.png") { ImageSize(10, 10) })
    }
}
