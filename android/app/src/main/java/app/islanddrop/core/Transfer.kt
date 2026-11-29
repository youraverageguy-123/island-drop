package app.islanddrop.core

import okhttp3.Call
import java.io.IOException
import java.io.InputStream

class TransferError(val code: String, message: String) : IOException(message)
// code: "gone" | "stopped" | "unpaired" | "network" | "crypto" | "declined" | "relay"

/** Pause / resume / decline for one transfer. Decline also aborts the request in flight. */
class TransferControl {
    @Volatile var paused = false
        private set
    @Volatile var cancelled = false
        private set
    private val lock = Object()
    @Volatile private var current: Call? = null
    var onChange: (() -> Unit)? = null

    fun pause() { if (!cancelled) { paused = true; onChange?.invoke() } }
    fun resume() { synchronized(lock) { paused = false; lock.notifyAll() }; onChange?.invoke() }
    fun cancel() {
        synchronized(lock) { cancelled = true; paused = false; lock.notifyAll() }
        current?.cancel()
        onChange?.invoke()
    }

    fun track(call: Call) {
        current = call
        if (cancelled) call.cancel()
    }

    /** Blocks while paused; throws once declined. */
    fun gate() {
        synchronized(lock) { while (paused && !cancelled) lock.wait() }
        if (cancelled) throw TransferError("declined", "Declined")
    }
}

object Transfers {
    private const val ACK_EVERY = 4
    private const val NETWORK_RETRIES = 6

    /**
     * Receives a message part by part (port of relay/public/transfer.js receiveParts). Parts before
     * `startPart` were already saved (resume). sink gets each decrypted block in order; progress(done, total)
     * after each. Deletes the message on the relay at the end, unless `deleteWhenDone` is false (the caller then
     * records it as seen first, so a crash between the two can't make it replayable, and deletes it itself).
     */
    fun receive(relay: Relay, encKey: ByteArray, id: String, meta: IslandCrypto.Meta, sink: (ByteArray) -> Unit,
                progress: (Int, Int) -> Unit, control: TransferControl? = null, startPart: Int = 1,
                deleteWhenDone: Boolean = true) {
        val prefix = meta.prefixBytes
        val parts = IslandCrypto.blockCount(meta.size)
        require(startPart in 1..parts) { "bad start part" }
        var produced = (startPart - 1).toLong() * IslandCrypto.CHUNK
        var acked = 0
        var lastWaited = startPart > 1   // a resume frees everything before it at once
        for (n in startPart..parts) {
            var failures = 0
            while (true) {
                control?.gate()
                val ack = if (n - 1 > acked && (n - 1 - acked >= ACK_EVERY || lastWaited)) n - 1 else 0
                val part = try {
                    relay.getPart(id, n, ack, IslandCrypto.partLength(meta.size, n)) { control?.track(it) }
                } catch (e: IOException) {
                    if (control?.cancelled == true) throw TransferError("declined", "Declined")
                    if (e is RelayError && e.status == 502) throw TransferError("crypto", "A part had the wrong length")
                    if (++failures > NETWORK_RETRIES) throw TransferError("network", "Connection lost")
                    Thread.sleep(1000L * failures)
                    continue
                }
                if (ack > 0 && part.status != 401) acked = ack
                lastWaited = part.status == 204
                when (part.status) {
                    204 -> continue                                   // not uploaded yet; the relay already waited
                    401 -> throw TransferError("unpaired", "This phone is no longer paired")
                    404 -> throw TransferError("gone", "It was cancelled or expired")
                    410 -> throw TransferError("stopped", "The PC stopped sending")
                }
                if (part.status != 200 || part.body == null) {
                    if (++failures > NETWORK_RETRIES) throw TransferError("relay", "Relay error ${part.status}")
                    Thread.sleep(1000L * failures)
                    continue
                }
                val plain = try {
                    IslandCrypto.decryptBlock(encKey, prefix, n - 1, n == parts, part.body)
                } catch (e: Exception) {
                    throw TransferError("crypto", "Failed its integrity check")
                }
                produced += plain.size
                sink(plain)
                progress(n, parts)
                break
            }
        }
        if (produced != meta.size) throw TransferError("crypto", "Size mismatch")
        if (deleteWhenDone) relay.delete(id)
    }

    /**
     * Sends a file to the PC: creates the message, then uploads every block, waiting while the relay's
     * buffer is full (the PC catches up). Deletes the message if it fails or is cancelled.
     */
    fun send(relay: Relay, encKey: ByteArray, input: InputStream, size: Long, kind: String, name: String, mime: String,
             progress: (Long, Long, Boolean) -> Unit, control: TransferControl? = null): String {
        val meta = IslandCrypto.newMeta(kind, name, size, mime)
        val id = relay.send("pc", IslandCrypto.encryptMeta(encKey, meta, "pc"), IslandCrypto.cipherSize(size))
        val prefix = meta.prefixBytes
        val parts = IslandCrypto.blockCount(size)
        val buf = ByteArray(IslandCrypto.CHUNK)
        var sent = 0L
        try {
            for (i in 0 until parts) {
                val want = if (i < parts - 1) IslandCrypto.CHUNK else (size - i.toLong() * IslandCrypto.CHUNK).toInt()
                var got = 0
                while (got < want) {
                    val r = input.read(buf, got, want - got)
                    if (r < 0) throw TransferError("relay", "The file got shorter while sending")
                    got += r
                }
                val block = IslandCrypto.encryptBlock(encKey, prefix, i, i == parts - 1, buf, want)
                var failures = 0
                var waitedSince = 0L
                while (true) {
                    control?.gate()
                    val status = try {
                        relay.putPart(id, i + 1, block) { control?.track(it) }
                    } catch (e: IOException) {
                        if (control?.cancelled == true) throw TransferError("declined", "Cancelled")
                        if (++failures > NETWORK_RETRIES) throw TransferError("network", "Connection lost")
                        Thread.sleep(1000L * failures)
                        continue
                    }
                    when {
                        status in 200..299 -> break
                        status == 429 -> {                            // relay full: the PC is still downloading
                            if (waitedSince == 0L) waitedSince = System.currentTimeMillis()
                            if (System.currentTimeMillis() - waitedSince > 15 * 60_000) throw TransferError("stopped", "The PC isn't picking it up")
                            progress(sent, size, true)
                            Thread.sleep(1500)
                        }
                        status == 404 -> throw TransferError("gone", "Cancelled on the PC")
                        status == 401 -> throw TransferError("unpaired", "This phone is no longer paired")
                        else -> {
                            if (++failures > NETWORK_RETRIES) throw TransferError("relay", "Relay error $status")
                            Thread.sleep(1000L * failures)
                        }
                    }
                }
                sent += want
                progress(sent, size, false)
            }
            return id
        } catch (e: Exception) {
            relay.delete(id)
            throw e
        }
    }
}
