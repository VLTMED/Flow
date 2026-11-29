package io.github.aedev.flow.player.error

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** The player operation which received the eligible YouTube 403. */
enum class Safe403Stage {
    MANIFEST,
    AUDIO,
    VIDEO,
    FALLBACK,
}

/** The bounded HTTP client family which made the request. */
enum class Safe403Transport {
    MEDIA3_OKHTTP,
    INNERTUBE_OKHTTP,
}

/** The finite client identity used by YouTube. */
enum class Safe403Client {
    WEB,
    MWEB,
    VISIONOS,
    ANDROID,
    ANDROID_VR,
    IOS,
    TVHTML5,
    TVHTML5_SIMPLY_EMBEDDED_PLAYER,
    UNKNOWN,
}

/** The only classifications exposed by the safe diagnostic. */
enum class Safe403Reason {
    BOT_WALL,
    RATE_LIMITED,
    UNKNOWN,
}

/** A deliberately small, non-sensitive representation of one eligible 403. */
data class Safe403Diagnostic(
    val stage: Safe403Stage,
    val statusCode: Int,
    val host: Safe403Host,
    val client: Safe403Client,
    val transport: Safe403Transport,
    val reason: Safe403Reason,
) {
    init {
        require(statusCode == 403)
    }

    /** Stable six-key text for a UI-owned clipboard action. */
    fun toClipboardText(): String =
        buildString {
            append("stage=").append(stage.name).append('\n')
            append("http_status=").append(statusCode).append('\n')
            append("host=").append(host.name).append('\n')
            append("client=").append(client.name).append('\n')
            append("transport=").append(transport.name).append('\n')
            append("reason=").append(reason.name)
        }
}

/** Canonical base domains; no subdomain, address, path, or query is retained. */
enum class Safe403Host {
    YOUTUBE_COM,
    GOOGLEVIDEO_COM,
    GOOGLE_COM,
    GOOGLEAPIS_COM,
}

/**
 * In-memory, latest-only storage. Expiration is both scheduled and checked on reads, so a stale
 * delayed job can never clear a replacement event.
 */
class Safe403DiagnosticStore(
    private val scope: CoroutineScope,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clockMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLISECOND },
) {
    private val lock = Any()
    private val state = MutableStateFlow<Safe403Diagnostic?>(null)
    private var expiresAt = 0L
    private var generation = 0L
    private var expiryJob: Job? = null

    val events: StateFlow<Safe403Diagnostic?> = state.asStateFlow()

    fun snapshot(): Safe403Diagnostic? =
        synchronized(lock) {
            val current = state.value
            if (current != null && clockMs() >= expiresAt) {
                clearLocked()
                null
            } else {
                current
            }
        }

    fun record(event: Safe403Diagnostic) {
        synchronized(lock) {
            generation += 1
            val thisGeneration = generation
            expiryJob?.cancel()
            expiresAt = clockMs() + ttlMillis.coerceAtLeast(0L)
            state.value = event
            expiryJob = scope.launchExpiry(thisGeneration, event)
        }
    }

    fun clear() {
        synchronized(lock) {
            generation += 1
            clearLocked()
        }
    }

    private fun clearLocked() {
        expiryJob?.cancel()
        expiryJob = null
        expiresAt = 0L
        state.value = null
    }

    private fun CoroutineScope.launchExpiry(
        expectedGeneration: Long,
        expectedEvent: Safe403Diagnostic,
    ): Job =
        launch {
            delay(ttlMillis.coerceAtLeast(0L))
            synchronized(lock) {
                if (
                    generation == expectedGeneration &&
                    state.value === expectedEvent
                ) {
                    clearLocked()
                }
            }
        }

    private companion object {
        const val DEFAULT_TTL_MILLIS = 120_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

/** Process-local facade; it stores only the most recent safe diagnostic in memory. */
object Safe403Diagnostics {
    private val store =
        Safe403DiagnosticStore(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )

    val events: StateFlow<Safe403Diagnostic?> = store.events

    fun snapshot(): Safe403Diagnostic? = store.snapshot()

    fun record(
        stage: Safe403Stage,
        statusCode: Int,
        url: String,
        responseBody: ByteArray,
        transport: Safe403Transport,
        clientHint: Safe403Client = Safe403Client.UNKNOWN,
    ) {
        if (statusCode != HTTP_FORBIDDEN) return
        val host = canonicalHost(url) ?: return
        store.record(
            Safe403Diagnostic(
                stage = stage,
                statusCode = statusCode,
                host = host,
                client = clientFrom(url, clientHint),
                transport = transport,
                reason = classifyBody(responseBody),
            ),
        )
    }

    fun clear() = store.clear()

    private fun canonicalHost(url: String): Safe403Host? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.encodedUsername.isNotEmpty() || parsed.encodedPassword.isNotEmpty()) return null
        val normalizedHost = parsed.host.lowercase(Locale.ROOT)
        val host = if (normalizedHost.endsWith('.')) normalizedHost.dropLast(1) else normalizedHost
        if (host.isEmpty()) return null
        if (host.endsWith('.')) return null
        return HOSTS.entries.firstOrNull { (base, _) -> host == base || host.endsWith(".$base") }?.value
    }

    private fun clientFrom(
        url: String,
        hint: Safe403Client,
    ): Safe403Client {
        val parsed = url.toHttpUrlOrNull()
        val fromQuery =
            parsed
                ?.queryParameterValues("c")
                ?.firstNotNullOfOrNull { CLIENTS[it] }
        return fromQuery ?: hint
    }

    private fun classifyBody(body: ByteArray): Safe403Reason {
        val length = body.size.coerceAtMost(MAX_BODY_BYTES)
        if (length == 0) return Safe403Reason.UNKNOWN
        val text = String(body, 0, length, Charsets.UTF_8).lowercase(Locale.ROOT)
        return when {
            BOT_PHRASES.any(text::contains) -> Safe403Reason.BOT_WALL
            RATE_LIMIT_PHRASES.any(text::contains) -> Safe403Reason.RATE_LIMITED
            else -> Safe403Reason.UNKNOWN
        }
    }

    private const val HTTP_FORBIDDEN = 403
    private const val MAX_BODY_BYTES = 16 * 1024
    private val CLIENTS =
        mapOf(
            "WEB" to Safe403Client.WEB,
            "MWEB" to Safe403Client.MWEB,
            "VISIONOS" to Safe403Client.VISIONOS,
            "ANDROID" to Safe403Client.ANDROID,
            "ANDROID_VR" to Safe403Client.ANDROID_VR,
            "IOS" to Safe403Client.IOS,
            "TVHTML5" to Safe403Client.TVHTML5,
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER" to Safe403Client.TVHTML5_SIMPLY_EMBEDDED_PLAYER,
        )
    private val HOSTS =
        mapOf(
            "youtube.com" to Safe403Host.YOUTUBE_COM,
            "googlevideo.com" to Safe403Host.GOOGLEVIDEO_COM,
            "google.com" to Safe403Host.GOOGLE_COM,
            "googleapis.com" to Safe403Host.GOOGLEAPIS_COM,
        )
    private val BOT_PHRASES =
        listOf(
            "sign in to confirm you're not a bot",
            "confirm you’re not a bot",
            "confirm you're not a bot",
            "confirm you are not a bot",
            "unusual traffic",
            "automated queries",
        )
    private val RATE_LIMIT_PHRASES =
        listOf(
            "too many requests",
            "rate limit",
            "rate-limited",
            "quota exceeded",
        )
}
