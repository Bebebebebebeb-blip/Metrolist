package com.metrolist.android.playback

import timber.log.Timber
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JSON-lines companion to [PcmTapAudioProcessor]: mirrors the playing track,
 * its position and its lyrics to a local TCP socket (127.0.0.1:9878) so an
 * external tool in Termux (the lyrics side panel) can follow playback.
 *
 * Like the PCM tap this is a process-wide singleton served by one thread,
 * with one client at a time. The latest track and lyrics payloads are
 * retained, so a panel connecting mid-track receives a complete snapshot
 * before live updates resume.
 */
internal object LyricsTapServer {
    private const val PORT = 9878

    private val queue = LinkedBlockingQueue<String>(32)
    private val started = AtomicBoolean(false)
    private val clientConnected = AtomicBoolean(false)

    @Volatile
    private var latestTrack: String? = null

    @Volatile
    private var latestLyrics: String? = null

    fun hasClient(): Boolean = clientConnected.get()

    fun ensureStarted(onClientConnected: () -> Unit) {
        if (!started.getAndSet(true)) return
        Thread {
            try {
                val serverSocket = ServerSocket()
                serverSocket.reuseAddress = true
                serverSocket.bind(InetSocketAddress(PORT))
                while (true) {
                    // Blocks here until the Termux panel connects.
                    val socket: Socket = serverSocket.accept()
                    socket.tcpNoDelay = true
                    socket.sendBufferSize = 16384
                    clientConnected.set(true)
                    val out: OutputStream = socket.getOutputStream()
                    try {
                        latestTrack?.let { writeLine(out, it) }
                        latestLyrics?.let { writeLine(out, it) }
                        onClientConnected()
                        while (true) {
                            writeLine(out, queue.take())
                        }
                    } catch (e: Exception) {
                        Timber.d("LyricsTap client loop ended: ${e::class.simpleName}: ${e.message}")
                    } finally {
                        clientConnected.set(false)
                        runCatching { socket.close() }
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "LyricsTap server crashed")
                started.set(false) // allow a future call to retry binding
            }
        }.apply {
            isDaemon = true
            name = "LyricsTapServer"
            start()
        }
    }

    fun publishTrack(json: String) {
        latestTrack = json
        offer(json)
    }

    fun publishLyrics(json: String) {
        latestLyrics = json
        offer(json)
    }

    private fun offer(json: String) {
        if (!clientConnected.get()) return
        if (!queue.offer(json)) {
            // Reader is stalled: drop the oldest payload instead of backing up.
            queue.poll()
            queue.offer(json)
        }
    }

    private fun writeLine(
        out: OutputStream,
        line: String,
    ) {
        out.write((line + "\n").toByteArray(Charsets.UTF_8))
    }
}
