package app.islanddrop.core

/** Going on with a video from the PC. Only a video's name and a second come over; the address is made here. */
object Watch {
    private val ID = Regex("[A-Za-z0-9_-]{11}")

    /** The YouTube address of that video at that second, or null for anything else. */
    fun address(video: Any?, at: Any?): String? {
        val v = (video as? String)?.takeIf { ID.matches(it) } ?: return null
        val s = (at as? Double)?.takeIf { it >= 0 && it < 86_400 }?.toInt() ?: 0
        return "https://www.youtube.com/watch?v=$v" + if (s > 0) "&t=${s}s" else ""
    }
}
