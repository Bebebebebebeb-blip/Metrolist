package com.metrolist.android.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Passthrough processor: duplicates every PCM chunk flowing through the player
 * to a local TCP socket so an external tool (cava, running in Termux) can read
 * it as a fifo source, e.g. `nc 127.0.0.1 9877 > ~/mpd.fifo`.
 *
 * The socket server is a process-wide singleton, not tied to this instance:
 * players are rebuilt many times over the app's lifetime, and a per-instance
 * server would race to rebind the same port. All instances funnel into one
 * queue, so the port is only ever bound once.
 */
internal class PcmTapAudioProcessor(
    context: Context,
    private val port: Int = 9877,
) : BaseAudioProcessor() {
    private val context = context.applicationContext

    companion object {
        internal fun hasTapClient(): Boolean = Server.clientConnected.get()
    }

    private object Server {
        // Bounded queue: if nothing is connected, or the reader is slow, the
        // oldest chunk is dropped instead of blocking audio or letting lag
        // accumulate. Each chunk is only ~10-15ms, so a full queue caps the
        // lag at a couple hundred milliseconds.
        val queue = LinkedBlockingQueue<ByteArray>(12)
        val started = AtomicBoolean(false)
        val clientConnected = AtomicBoolean(false)

        fun ensureStarted(
            port: Int,
            debugLog: (String) -> Unit,
        ) {
            if (started.getAndSet(true)) return
            debugLog("Server.ensureStarted: starting shared thread, will bind port $port")
            Thread {
                try {
                    val serverSocket = ServerSocket()
                    serverSocket.reuseAddress = true
                    serverSocket.bind(InetSocketAddress(port))
                    debugLog("bound to port $port, waiting for connections")
                    while (true) {
                        // Blocks here until `nc`/socat connects from Termux.
                        val socket: Socket = serverSocket.accept()
                        // Small send buffer + NODELAY: cap kernel-side backlog so a
                        // stalled reader cannot leave seconds of stale audio queued
                        // ahead of live audio (at realtime drain the lag never shrinks).
                        socket.tcpNoDelay = true
                        socket.sendBufferSize = 16384
                        debugLog("client connected from ${socket.inetAddress}")
                        clientConnected.set(true)
                        val out: OutputStream = socket.getOutputStream()
                        var bytesSent = 0L
                        try {
                            while (true) {
                                val chunk = queue.take()
                                out.write(chunk)
                                bytesSent += chunk.size
                            }
                        } catch (e: Exception) {
                            debugLog("client loop ended after $bytesSent bytes: ${e::class.simpleName}: ${e.message}")
                            // Client on the Termux side disconnected;
                            // loop back and wait for a new connection.
                        } finally {
                            clientConnected.set(false)
                            runCatching { socket.close() }
                        }
                    }
                } catch (e: Exception) {
                    debugLog("server thread crashed: ${e::class.java.name}: ${e.message}")
                    started.set(false) // allow a future instance to retry binding
                }
            }.apply {
                isDaemon = true
                name = "PcmTapAudioProcessor-Server"
                start()
            }
        }
    }

    private var pendingInput = AudioProcessor.EMPTY_BUFFER
    private var pendingOutput = AudioProcessor.EMPTY_BUFFER
    private var loggedFirstBuffer = false

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        debugLog(
            "onConfigure() called: encoding=${inputAudioFormat.encoding}, " +
                "sampleRate=${inputAudioFormat.sampleRate}, channels=${inputAudioFormat.channelCount}",
        )
        // Bypass non-PCM16 output instead of failing sink configuration.
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            debugLog("BYPASSED: not 16-bit PCM")
            return AudioProcessor.AudioFormat.NOT_SET
        }
        Server.ensureStarted(port, ::debugLog)
        return inputAudioFormat // passthrough: output format == input format
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (pendingOutput.hasRemaining()) return
        pendingInput.position(pendingInput.limit())
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        if (!inputBuffer.hasRemaining()) return
        if (!loggedFirstBuffer) {
            loggedFirstBuffer = true
            debugLog("queueInput() first call, remaining=${inputBuffer.remaining()} bytes")
        }

        // Duplicate the data only while a consumer is connected; with no client the tap is pure GC churn.
        if (Server.clientConnected.get()) {
            val tapCopy = ByteArray(inputBuffer.remaining())
            inputBuffer.duplicate().get(tapCopy)
            if (!Server.queue.offer(tapCopy)) {
                // Queue is full - the reader (nc/cava) isn't keeping up in
                // real time. Drop the OLDEST buffered chunk instead of this
                // new one, so the visualizer tracks the current moment
                // instead of accumulating a growing, self-sustaining delay.
                Server.queue.poll()
                Server.queue.offer(tapCopy)
            }
        }

        // A separate cursor keeps upstream from reusing the PCM until downstream drains this view.
        pendingInput = inputBuffer
        pendingOutput = inputBuffer.duplicate().order(inputBuffer.order())
    }

    override fun getOutput(): ByteBuffer {
        super.getOutput()
        return pendingOutput
    }

    override fun isEnded(): Boolean = super.isEnded() && !pendingOutput.hasRemaining()

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        loggedFirstBuffer = false
    }

    override fun onReset() {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        // Deliberately NOT stopping Server here - it's shared across every
        // instance of this processor for the whole app lifetime. Some other
        // player (secondary/fading, or a newly rebuilt one) may still need it.
    }

    private fun debugLog(msg: String) {
        try {
            val dir = context.getExternalFilesDir(null)
            File(dir, "pcmtap_debug.log").appendText("${System.currentTimeMillis()}: $msg\n")
        } catch (e: Exception) {
            // If we can't even write the debug log, there's nothing more we can do here.
        }
    }
}
