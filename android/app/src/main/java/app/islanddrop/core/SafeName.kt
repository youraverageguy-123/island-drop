package app.islanddrop.core

/** File names from the other device are only a suggestion: no paths, control characters or reserved names. */
object SafeName {
    private val reserved = Regex("^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?$", RegexOption.IGNORE_CASE)
    private const val MAX_CHARS = 120
    // ext4/f2fs allow 255 bytes per name; MediaStore keeps a pending file as ".pending-<time>-<name>" and may add
    // " (1)", so stay well below that.
    const val MAX_UTF8_BYTES = 180

    private fun bad(ch: Char): Boolean {
        val type = Character.getType(ch)
        return ch.code < 0x20 || ch.code == 0x7f ||
            type == Character.CONTROL.toInt() ||                 // C0 and C1 controls
            type == Character.FORMAT.toInt() ||                  // bidi overrides/isolates, marks, zero-width, BOM
            type == Character.LINE_SEPARATOR.toInt() || type == Character.PARAGRAPH_SEPARATOR.toInt() ||
            ch in "/\\:*?\"<>|"
    }

    fun of(name: String, fallback: String = "file"): String {
        val sb = StringBuilder()
        var k = 0
        while (k < name.length) {
            val ch = name[k]
            if (Character.isHighSurrogate(ch) && k + 1 < name.length && Character.isLowSurrogate(name[k + 1])) {
                sb.append(ch).append(name[k + 1])              // a whole supplementary character (emoji, …)
                k += 2
                continue
            }
            sb.append(if (Character.isSurrogate(ch) || bad(ch)) '_' else ch)
            k++
        }
        var out = sb.toString().trim().trimStart('.').trimEnd('.', ' ')
        if (out.length > MAX_CHARS || utf8(out) > MAX_UTF8_BYTES) {
            val dot = out.lastIndexOf('.')
            val ext = if (dot > 0 && out.length - dot <= 12) out.substring(dot) else ""
            out = cut(out.substring(0, out.length - ext.length), MAX_CHARS - ext.length, MAX_UTF8_BYTES - utf8(ext))
                .trimEnd('.', ' ') + ext
        }
        if (out.isEmpty() || out.startsWith('.') || reserved.matches(out)) out = fallback
        return out
    }

    private fun utf8(s: String) = s.toByteArray(Charsets.UTF_8).size

    /** The longest prefix within both limits that doesn't split a surrogate pair. */
    private fun cut(s: String, maxChars: Int, maxBytes: Int): String {
        var end = 0
        var bytes = 0
        while (end < s.length) {
            val step = if (Character.isHighSurrogate(s[end]) && end + 1 < s.length) 2 else 1
            val b = utf8(s.substring(end, end + step))
            if (end + step > maxChars || bytes + b > maxBytes) break
            bytes += b
            end += step
        }
        return s.substring(0, end)
    }
}
