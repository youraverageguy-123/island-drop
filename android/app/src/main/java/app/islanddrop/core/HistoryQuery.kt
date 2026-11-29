package app.islanddrop.core

/** The History tab's filter chips and search box. Plain Kotlin, unit-tested. */
enum class HistoryFilter(val label: String) {
    All("All"), Received("Received"), Sent("Sent"), Images("Images"), Files("Files"), Text("Text");

    /** dir: "in" or "out"; text: non-null for text entries. */
    fun matches(dir: String, mime: String, isText: Boolean): Boolean = when (this) {
        All -> true
        Received -> dir == "in"
        Sent -> dir == "out"
        Images -> !isText && (mime.startsWith("image/") || mime.startsWith("video/"))
        Files -> !isText && !mime.startsWith("image/") && !mime.startsWith("video/")
        Text -> isText
    }
}

object HistorySearch {
    /** Every word of the query must appear in the name or the text, ignoring case and accents. */
    fun matches(query: String, name: String, text: String?): Boolean {
        val words = fold(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = fold(name) + " " + fold(text ?: "")
        return words.all { hay.contains(it) }
    }

    private fun fold(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("\\s+"), " ")
}

/** Ids for history entries: what ClipProvider accepts in its URIs. */
object EntryIds {
    private val ID = Regex("^[A-Za-z0-9-]{1,64}$")
    fun valid(id: String?): Boolean = id != null && ID.matches(id)
}
