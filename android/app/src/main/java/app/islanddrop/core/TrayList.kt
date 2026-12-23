package app.islanddrop.core

/** Something on the shared tray. uri: where it is on this phone, for what was added here. */
data class TrayItem(val id: String, val name: String, val size: Long, val mime: String, val uri: String? = null) {
    /** The two sides name things by their own ids, so the same file is known by its name and size. */
    fun sameAs(o: TrayItem) = size == o.size && name.equals(o.name, ignoreCase = true)

    fun fields(thumb: ByteArray? = null) = LanMessage(id, false, name, size, mime, 0, thumb).fields()
}

/** One line of the tray: on the PC, added on this phone, or both. got: the history entry of a copy that came over. */
data class TrayRow(val pc: TrayItem?, val mine: TrayItem?, val got: String?) {
    val item: TrayItem get() = pc ?: mine!!
    val here: Boolean get() = mine != null || got != null
    val both: Boolean get() = pc != null && here
    val ids: List<String> get() = listOfNotNull(pc?.id, mine?.id)
}

object TrayList {
    const val MAX = 20

    /** The PC's things in its order, then what is only on this phone. */
    fun rows(pc: List<TrayItem>, mine: List<TrayItem>, got: (TrayItem) -> String?): List<TrayRow> =
        pc.map { p -> TrayRow(p, mine.firstOrNull { it.sameAs(p) }, got(p)) } +
            mine.filter { m -> pc.none { it.sameAs(m) } }.map { TrayRow(null, it, null) }

    /** The PC's list: null when it doesn't share its tray (any more). */
    fun read(body: Map<String, Any?>): List<Pair<TrayItem, ByteArray?>>? {
        if (body["off"] == true) return null
        val list = body["items"] as? List<*> ?: return null
        return list.asSequence().mapNotNull { one ->
            @Suppress("UNCHECKED_CAST")
            (one as? Map<String, Any?>)?.let { LanMessage.of(it) }?.takeIf { !it.isText }
        }.distinctBy { it.id }.take(MAX).map { TrayItem(it.id, SafeName.of(it.name), it.size, it.mime) to it.thumb }.toList()
    }

    fun write(mine: List<TrayItem>): String = MiniJson.write(mine.map {
        mapOf("id" to it.id, "name" to it.name, "size" to it.size, "mime" to it.mime, "uri" to it.uri)
    })

    fun readMine(text: String?): List<TrayItem> = runCatching {
        (MiniJson.parse(text ?: "[]") as List<*>).mapNotNull { one ->
            val m = one as? Map<*, *> ?: return@mapNotNull null
            TrayItem((m["id"] as? String)?.takeIf { Lan.ID.matches(it) } ?: return@mapNotNull null, m["name"] as? String ?: return@mapNotNull null,
                (m["size"] as? Double)?.toLong() ?: return@mapNotNull null, m["mime"] as? String ?: "application/octet-stream",
                m["uri"] as? String ?: return@mapNotNull null)
        }.take(MAX)
    }.getOrDefault(emptyList())
}
