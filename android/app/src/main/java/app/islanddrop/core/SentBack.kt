package app.islanddrop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Files this phone sent that the PC would still give back (PROTOCOL.md "Taking a file back"). The PC names a file by its
 * message id and says for how long; the app's list knows it by its own key. Either may be heard of first.
 */
class SentBack(private val now: () -> Long = System::currentTimeMillis) {
    private val keys = LinkedHashMap<String, String>()          // message id → key in the list
    private val until = LinkedHashMap<String, Long>()           // message id → offered until
    private val asked = LinkedHashMap<String, Boolean>()        // message id → still waiting for the answer
    private val _open = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Key in the list → until when it can be asked for. */
    val open: StateFlow<Map<String, Long>> = _open

    /** This goes to the PC under that id. */
    @Synchronized
    fun sent(id: String, key: String) { keys.put(id, key); trim(keys); publish() }

    /** The PC has it, and gives it back for that long. */
    @Synchronized
    fun offered(id: String, seconds: Double) {
        if (!(seconds >= 1.0)) return
        until[id] = now() + (minOf(seconds, MAX_SECONDS) * 1000).toLong()
        trim(until)
        publish()
    }

    /** "Take back" was tapped: the id to ask the PC with, or null when it's too late. */
    @Synchronized
    fun ask(key: String): String? {
        val id = keys.entries.lastOrNull { it.value == key && offeredNow(it.key) }?.key ?: return null
        asked[id] = true
        trim(asked)
        publish()
        return id
    }

    /** The PC's answer. The file's key, if it was asked for. */
    @Synchronized
    fun answered(id: String): String? {
        if (asked.remove(id) == null) return null
        until.remove(id)
        publish()
        return keys[id]
    }

    /** No answer came. True if one was still expected: it can be tried again, and a late answer still counts. */
    @Synchronized
    fun silent(id: String): Boolean {
        if (asked[id] != true) return false
        asked[id] = false
        publish()
        return true
    }

    private fun offeredNow(id: String) = (until[id] ?: 0L) > now() && asked[id] != true
    private fun publish() { _open.value = keys.filterKeys(::offeredNow).entries.associate { (id, key) -> key to until.getValue(id) } }
    private fun <V> trim(m: LinkedHashMap<String, V>) { while (m.size > 200) m.remove(m.keys.first()) }

    companion object { const val MAX_SECONDS = 600.0 }
}
