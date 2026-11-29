package app.islanddrop.core

import org.junit.Assume
import java.io.File

/** Runs android/tools/peer.mjs (the PC / web-app side) and parses its JSON output. */
object Node {
    private val repo = File(System.getenv("REPO_ROOT")?.takeIf { it.isNotEmpty() } ?: "../..").absoluteFile
    private val script = File(repo, "android/tools/peer.mjs")

    fun available(): Boolean = runCatching {
        ProcessBuilder("node", "--version").start().waitFor() == 0 && script.exists()
    }.getOrDefault(false)

    fun assumeAvailable() = Assume.assumeTrue("node + android/tools/peer.mjs needed", available())

    fun run(vararg args: String): Map<String, Any?> {
        val p = ProcessBuilder(listOf("node", script.path) + args).redirectErrorStream(false).start()
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        val code = p.waitFor()
        if (code != 0) throw AssertionError("peer.mjs ${args.firstOrNull()} failed ($code): $out $err")
        return MiniJson.parse(out).asMap()
    }

    /** Starts peer.mjs without waiting; call the returned function for its JSON. */
    fun start(vararg args: String): () -> Map<String, Any?> {
        val p = ProcessBuilder(listOf("node", script.path) + args).start()
        return {
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            if (code != 0) throw AssertionError("peer.mjs ${args.firstOrNull()} failed ($code): $out")
            MiniJson.parse(out).asMap()
        }
    }
}
