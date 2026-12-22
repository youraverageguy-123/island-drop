package app.islanddrop.core

import java.io.OutputStream

/**
 * A PDF with one photo per page. The JPEGs go in exactly as they are (PDF readers know JPEG), so the file is as small
 * as its photos; Android's own PdfDocument would unpack them first. One page at a time, never all in memory.
 */
class PdfPages(private val out: OutputStream, private val pages: Int) {
    private val at = LongArray(3 + pages * 3)            // where every object starts
    private var written = 0L
    private var done = 0

    init {
        require(pages in 1..MAX_PAGES)
        // The second line: four bytes over 127 tell programs that this is a binary file.
        put("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n")
        start(1); put("<</Type/Catalog/Pages 2 0 R>>\nendobj\n")
        start(2)
        put("<</Type/Pages/Count $pages/Kids[${(0 until pages).joinToString(" ") { "${3 + it * 3} 0 R" }}]>>\nendobj\n")
    }

    /** The next page: a baseline or progressive RGB JPEG of width × height pixels. */
    fun add(jpeg: ByteArray, width: Int, height: Int) {
        check(done < pages) { "too many pages" }
        require(width in 1..20_000 && height in 1..20_000)
        // As long as A4, whatever its shape: no white edges around the photo.
        val k = LONG_SIDE / maxOf(width, height)
        val w = number(width * k)
        val h = number(height * k)
        val page = 3 + done * 3
        start(page)
        put("<</Type/Page/Parent 2 0 R/MediaBox[0 0 $w $h]/Contents ${page + 1} 0 R/Resources<</XObject<</P ${page + 2} 0 R>>>>>>\nendobj\n")
        val draw = "q $w 0 0 $h 0 0 cm /P Do Q"
        start(page + 1)
        put("<</Length ${draw.length}>>stream\n$draw\nendstream\nendobj\n")
        start(page + 2)
        put("<</Type/XObject/Subtype/Image/Width $width/Height $height/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length ${jpeg.size}>>stream\n")
        out.write(jpeg)
        written += jpeg.size
        put("\nendstream\nendobj\n")
        done++
    }

    fun finish() {
        check(done == pages) { "pages are missing" }
        val table = written
        put("xref\n0 ${at.size}\n0000000000 65535 f \n")
        for (i in 1 until at.size) put(at[i].toString().padStart(10, '0') + " 00000 n \n")
        put("trailer\n<</Size ${at.size}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        out.flush()
    }

    private fun start(n: Int) { at[n] = written; put("$n 0 obj\n") }

    private fun put(s: String) {
        val b = s.toByteArray(Charsets.ISO_8859_1)
        out.write(b)
        written += b.size
    }

    private fun number(v: Float) = String.format(java.util.Locale.ROOT, "%.2f", v)

    companion object {
        const val MAX_PAGES = 100
        private const val LONG_SIDE = 841.89f             // A4, in points
    }
}
