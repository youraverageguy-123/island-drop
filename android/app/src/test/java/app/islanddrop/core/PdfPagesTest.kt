package app.islanddrop.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPagesTest {
    // With PDF_DIR set: real photos "600x800.jpg"… from there, and the PDF is left there to look at.
    private val dir = System.getenv("PDF_DIR")
    private fun jpeg(w: Int, h: Int): ByteArray =
        dir?.let { File(it, "${w}x$h.jpg") }?.takeIf { it.isFile }?.readBytes() ?: ByteArray(w + h) { (it * 7).toByte() }

    @Test fun `every object is where the table says`() {
        val was = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)                    // a comma in a number would break the file
        val out = ByteArrayOutputStream()
        try {
            PdfPages(out, 3).apply {
                add(jpeg(600, 800), 600, 800); add(jpeg(800, 600), 800, 600); add(jpeg(333, 777), 333, 777)
                finish()
            }
        } finally { Locale.setDefault(was) }
        val s = out.toString("ISO-8859-1")
        dir?.let { File(it, "pages.pdf").writeBytes(out.toByteArray()) }
        val table = s.substringAfterLast("startxref\n").substringBefore("\n").toInt()
        assertTrue(s.startsWith("%PDF-1.4\n") && s.endsWith("%%EOF\n") && s.startsWith("xref\n0 12\n", table))
        val rows = s.substring(table).lines().drop(3).take(11)
        rows.forEachIndexed { i, row ->
            assertEquals(19, row.length)                     // 20 with the line break: readers jump by exactly that
            assertTrue(s.startsWith("${i + 1} 0 obj\n", row.take(10).toInt()))
        }
        assertTrue(s.contains("/Count 3/Kids[3 0 R 6 0 R 9 0 R]") && s.contains("MediaBox[0 0 631.42 841.89]"))
    }

    @Test fun `never half a file`() {
        assertThrows(IllegalStateException::class.java) { PdfPages(ByteArrayOutputStream(), 2).apply { add(jpeg(9, 9), 9, 9); finish() } }
        assertThrows(IllegalStateException::class.java) { PdfPages(ByteArrayOutputStream(), 1).apply { add(jpeg(9, 9), 9, 9); add(jpeg(9, 9), 9, 9) } }
        assertThrows(IllegalArgumentException::class.java) { PdfPages(ByteArrayOutputStream(), 0) }
    }
}
