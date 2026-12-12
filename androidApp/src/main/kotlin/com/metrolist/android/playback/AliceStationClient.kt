package com.metrolist.android.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

private const val ALICE_CONNECT_TIMEOUT_MS = 5_000
private const val ALICE_READ_TIMEOUT_MS = 8_000
private const val ALICE_DEFAULT_PORT = 24721

internal class AliceStationException(
    val kind: AliceErrorKind,
    cause: Throwable? = null,
) : Exception(kind.name, cause)

internal data class AliceStationStatus(
    val state: String,
    val positionMs: Long,
    val videoId: String?,
    val title: String? = null,
    val artists: String? = null,
    val thumbnailUrl: String? = null,
    val durationMs: Long = 0L,
    val index: Int = 0,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    val radio: Boolean = false,
)

/**
 * Minimal client for the ytm-alice bridge running on a rooted Yandex Station.
 * Talks plain HTTP over a raw socket to the station's LAN API (`/api/command`,
 * `/api/state`); the station resolves and plays the YouTube track itself, so
 * no expiring stream URLs ever leave the phone.
 */
internal class AliceStationClient(
    private val host: String,
    private val port: Int,
) {
    suspend fun play(query: String) = command(commandBody("play", query))

    suspend fun pause() = command(commandBody("pause"))

    suspend fun resume() = command(commandBody("resume"))

    suspend fun stop() = command(commandBody("stop"))

    suspend fun seek(positionMs: Long) = command(commandBody("seek", positionMs = positionMs))

    suspend fun next() = command(commandBody("next"))

    suspend fun previous() = command(commandBody("previous"))

    suspend fun setShuffle(enabled: Boolean) = command(commandBody(if (enabled) "shuffle-on" else "shuffle-off"))

    suspend fun setRepeat(enabled: Boolean) = command(commandBody(if (enabled) "repeat-on" else "repeat-off"))

    suspend fun setRadio(enabled: Boolean) =
        command(
            JSONObject()
                .put("action", "config-set")
                .put("settings", JSONObject().put("radio", enabled)),
        )

    suspend fun status(): AliceStationStatus {
        val root = JSONObject(request("GET", "/api/state", null))
        val stateObject = root.optJSONObject("state") ?: root
        val queue = stateObject.optJSONArray("queue")
        val index = stateObject.optInt("index", 0)
        val currentItem =
            queue
                ?.optJSONObject(index)
                ?: queue?.optJSONObject(0)
        val videoId =
            currentItem
                ?.optString("id")
                ?.takeIf(String::isNotEmpty)
                ?: currentItem?.optString("videoId")?.takeIf(String::isNotEmpty)
                ?: currentItem?.optString("video_id")?.takeIf(String::isNotEmpty)
        return AliceStationStatus(
            state = stateObject.optString("status").ifBlank { stateObject.optString("state") },
            positionMs = stateObject.optLong("position_ms", 0L),
            videoId = videoId,
            title = currentItem?.optString("title")?.takeIf(String::isNotEmpty),
            artists = currentItem?.optString("artists")?.takeIf(String::isNotEmpty),
            thumbnailUrl = currentItem?.optString("thumbnail_url")?.takeIf(String::isNotEmpty),
            durationMs = currentItem?.stationDurationMs() ?: 0L,
            index = index,
            shuffle = stateObject.optBoolean("shuffle", false),
            repeat = stateObject.optBoolean("repeat", false),
            radio = stateObject.optBoolean("radio", false),
        )
    }

    private fun commandBody(
        action: String,
        query: String = "",
        positionMs: Long? = null,
    ): JSONObject =
        JSONObject().apply {
            put("action", action)
            put("query", query)
            if (positionMs != null) put("position_ms", positionMs)
        }

    private suspend fun command(body: JSONObject) {
        request("POST", "/api/command", body.toString().toByteArray(Charsets.UTF_8))
    }

    private suspend fun request(
        method: String,
        path: String,
        body: ByteArray?,
    ): String =
        withContext(Dispatchers.IO) {
            try {
                rawRequest(method, path, body)
            } catch (e: AliceStationException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AliceStationException(AliceErrorKind.UNREACHABLE, e)
            }
        }

    private fun rawRequest(
        method: String,
        path: String,
        body: ByteArray?,
    ): String {
        val address =
            InetAddress
                .getAllByName(host)
                .sortedBy { if (it is Inet4Address) 0 else 1 }
                .firstOrNull(::isLocalNetworkAddress)
                ?: throw AliceStationException(AliceErrorKind.UNREACHABLE)
        val hostHeader = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val raw =
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), ALICE_CONNECT_TIMEOUT_MS)
                socket.soTimeout = ALICE_READ_TIMEOUT_MS
                val output = socket.getOutputStream()
                val head =
                    buildString {
                        append("$method $path HTTP/1.1\r\n")
                        append("Host: $hostHeader:$port\r\n")
                        append("Connection: close\r\n")
                        append("Origin: http://$hostHeader:$port\r\n")
                        append("X-Ytm-Client: web\r\n")
                        if (body != null) {
                            append("Content-Type: application/json\r\n")
                            append("Content-Length: ${body.size}\r\n")
                        }
                        append("\r\n")
                    }
                output.write(head.toByteArray(Charsets.US_ASCII))
                if (body != null) output.write(body)
                output.flush()
                socket.getInputStream().readBytes()
            }

        var headerEnd = -1
        var i = 0
        while (i < raw.size - 3) {
            if (raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte() &&
                raw[i + 2] == '\r'.code.toByte() && raw[i + 3] == '\n'.code.toByte()
            ) {
                headerEnd = i
                break
            }
            i++
        }
        if (headerEnd < 0) throw AliceStationException(AliceErrorKind.UNKNOWN)
        val headerLines = raw.copyOfRange(0, headerEnd).toString(Charsets.US_ASCII).lines()
        val statusCode =
            headerLines
                .firstOrNull()
                ?.split(' ')
                ?.getOrNull(1)
                ?.toIntOrNull()
        if (statusCode == null || statusCode !in 200..299) {
            throw AliceStationException(AliceErrorKind.UNKNOWN)
        }
        val headers =
            headerLines
                .drop(1)
                .mapNotNull { line ->
                    val separator = line.indexOf(':')
                    if (separator <= 0) {
                        null
                    } else {
                        line.substring(0, separator).trim().lowercase() to line.substring(separator + 1).trim()
                    }
                }.toMap()
        var responseBody = raw.copyOfRange(headerEnd + 4, raw.size)
        if (headers["transfer-encoding"]?.contains("chunked", true) == true) {
            responseBody = decodeChunked(responseBody)
        }
        return responseBody.toString(Charsets.UTF_8)
    }

    private fun decodeChunked(body: ByteArray): ByteArray {
        val text = body.toString(Charsets.ISO_8859_1)
        val output = ByteArrayOutputStream()
        var offset = 0
        while (offset < text.length) {
            val lineEnd = text.indexOf("\r\n", offset)
            if (lineEnd < 0) break
            val size =
                text
                    .substring(offset, lineEnd)
                    .trim()
                    .substringBefore(';')
                    .toIntOrNull(16) ?: break
            if (size <= 0) break
            val chunkStart = lineEnd + 2
            val chunkEnd = minOf(chunkStart + size, text.length)
            output.write(text.substring(chunkStart, chunkEnd).toByteArray(Charsets.ISO_8859_1))
            offset = minOf(chunkEnd + 2, text.length)
        }
        return output.toByteArray()
    }

    companion object {
        fun fromSetting(value: String): AliceStationClient {
            val trimmed =
                value
                    .trim()
                    .removePrefix("http://")
                    .removePrefix("https://")
                    .trimEnd('/')
            val hostPart: String
            val portPart: String?
            if (trimmed.startsWith("[")) {
                val closing = trimmed.indexOf(']')
                hostPart = if (closing >= 0) trimmed.substring(1, closing) else trimmed
                portPart = if (closing >= 0 && trimmed.getOrNull(closing + 1) == ':') trimmed.substring(closing + 2) else null
            } else {
                val separator = trimmed.lastIndexOf(':')
                if (separator > 0 && trimmed.substring(separator + 1).all(Char::isDigit)) {
                    hostPart = trimmed.substring(0, separator)
                    portPart = trimmed.substring(separator + 1)
                } else {
                    hostPart = trimmed
                    portPart = null
                }
            }
            return AliceStationClient(hostPart, portPart?.toIntOrNull() ?: ALICE_DEFAULT_PORT)
        }
    }
}

private fun JSONObject.stationDurationMs(): Long {
    val durationMs = optLong("duration_ms", 0L)
    if (durationMs > 0L) return durationMs
    val durationMsAlt = optLong("durationMs", 0L)
    if (durationMsAlt > 0L) return durationMsAlt
    val duration = optLong("duration", 0L)
    if (duration > 0L) return if (duration < 100_000L) duration * 1_000L else duration
    val length = optLong("length", 0L)
    if (length > 0L) return if (length < 100_000L) length * 1_000L else length
    return 0L
}

private fun isLocalNetworkAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
    val bytes = address.address
    return address is Inet6Address && bytes.isNotEmpty() && (bytes[0].toInt() and 0xfe) == 0xfc
}
