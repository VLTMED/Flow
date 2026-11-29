package io.github.aedev.flow.player.error

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class Safe403DiagnosticsTest {
    private val safeUrl = "https://r3---sn-a5meknsl.googlevideo.com/videoplayback"

    @After
    fun clearFacade() {
        Safe403Diagnostics.clear()
    }

    @Test
    fun `allowlisted hosts canonicalize and query client is exact`() {
        Safe403Diagnostics.record(
            Safe403Stage.AUDIO,
            403,
            "HTTPS://R3---SN-A5MEKNSL.GOOGLEVIDEO.COM/path?c=WEB%26secret#token",
            ByteArray(0),
            Safe403Transport.MEDIA3_OKHTTP,
        )
        val event = Safe403Diagnostics.events.value
        assertEquals(Safe403Host.GOOGLEVIDEO_COM, event?.host)
        assertEquals(Safe403Client.UNKNOWN, event?.client)
    }

    @Test
    fun `query and fragment are accepted but never retained`() {
        Safe403Diagnostics.record(
            Safe403Stage.MANIFEST,
            403,
            "https://youtube.com/video/VIDEO_ID?token=secret&v=channel-id#title-like-id",
            ByteArray(0),
            Safe403Transport.INNERTUBE_OKHTTP,
        )
        val event = Safe403Diagnostics.events.value
        assertNotNull(event)
        val output = event!!.toClipboardText()
        listOf("VIDEO_ID", "channel-id", "title-like-id", "token", "secret").forEach {
            assertFalse("leaked $it", output.contains(it, ignoreCase = true))
        }
        assertEquals(Safe403Host.YOUTUBE_COM, event.host)
    }

    @Test
    fun `host lookalikes and addresses and credentials are rejected`() {
        listOf(
            "https://youtube.com.evil.test/x",
            "https://youtube-com.example/x",
            "https://192.168.1.2/x",
            "https://127.0.0.1/x",
            "https://user:secret@youtube.com/x",
        ).forEach { candidate ->
            Safe403Diagnostics.clear()
            Safe403Diagnostics.record(
                Safe403Stage.MANIFEST,
                403,
                candidate,
                ByteArray(0),
                Safe403Transport.INNERTUBE_OKHTTP,
            )
            assertNull(candidate, Safe403Diagnostics.events.value)
        }
    }

    @Test
    fun `typed client hint is retained only when url client is unknown`() {
        Safe403Diagnostics.record(
            Safe403Stage.VIDEO,
            403,
            "$safeUrl?c=not-a-client",
            ByteArray(0),
            Safe403Transport.MEDIA3_OKHTTP,
            Safe403Client.IOS,
        )
        assertEquals(Safe403Client.IOS, Safe403Diagnostics.events.value?.client)
    }

    @Test
    fun `unicode encoded and newline untrusted clients become unknown`() {
        listOf(
            "$safeUrl?c=%E2%80%8BWEB",
            "$safeUrl?c=WEB%0Asecret",
            "$safeUrl?c=WEB\nsecret",
        ).forEach { candidate ->
            Safe403Diagnostics.clear()
            Safe403Diagnostics.record(
                Safe403Stage.VIDEO,
                403,
                candidate,
                ByteArray(0),
                Safe403Transport.MEDIA3_OKHTTP,
                Safe403Client.UNKNOWN,
            )
            assertEquals(Safe403Client.UNKNOWN, Safe403Diagnostics.events.value?.client)
        }
    }

    @Test
    fun `known url client wins over typed hint`() {
        Safe403Diagnostics.record(
            Safe403Stage.VIDEO,
            403,
            "$safeUrl?c=WEB",
            ByteArray(0),
            Safe403Transport.MEDIA3_OKHTTP,
            Safe403Client.IOS,
        )
        assertEquals(Safe403Client.WEB, Safe403Diagnostics.events.value?.client)
    }

    @Test
    fun `body classification is bounded and never serialized`() {
        val secretBody =
            "email=person@example.com ip=192.168.1.7 cookie=session-cookie token=body-token " +
                "video=VIDEO_ID channel=CHANNEL_ID title=secret-title"
        Safe403Diagnostics.record(
            Safe403Stage.FALLBACK,
            403,
            "$safeUrl?token=url-token",
            secretBody.toByteArray(),
            Safe403Transport.INNERTUBE_OKHTTP,
        )
        val output = Safe403Diagnostics.events.value!!.toClipboardText()
        assertEquals(Safe403Reason.UNKNOWN, Safe403Diagnostics.events.value?.reason)
        listOf("person@example.com", "192.168.1.7", "session-cookie", "body-token", "VIDEO_ID").forEach {
            assertFalse("leaked $it", output.contains(it))
        }
        val afterLimit = ByteArray(16 * 1024 + 64) { 'x'.code.toByte() }
        "sign in to confirm you're not a bot".toByteArray().copyInto(afterLimit, 16 * 1024)
        Safe403Diagnostics.record(
            Safe403Stage.FALLBACK,
            403,
            safeUrl,
            afterLimit,
            Safe403Transport.INNERTUBE_OKHTTP,
        )
        assertEquals(Safe403Reason.UNKNOWN, Safe403Diagnostics.events.value?.reason)
    }

    @Test
    fun `known bot rate and unicode phrases classify as enums only`() {
        Safe403Diagnostics.record(
            Safe403Stage.MANIFEST,
            403,
            safeUrl,
            "Sign in to confirm you're not a bot email=secret@example.com".toByteArray(),
            Safe403Transport.MEDIA3_OKHTTP,
        )
        assertEquals(Safe403Reason.BOT_WALL, Safe403Diagnostics.events.value?.reason)
        assertEquals(
            "BOT_WALL",
            Safe403Diagnostics.events.value!!
                .reason.name,
        )
        Safe403Diagnostics.record(
            Safe403Stage.MANIFEST,
            403,
            safeUrl,
            "Too many requests; ip=10.0.0.1 cookie=secret".toByteArray(),
            Safe403Transport.MEDIA3_OKHTTP,
        )
        assertEquals(Safe403Reason.RATE_LIMITED, Safe403Diagnostics.events.value?.reason)
        Safe403Diagnostics.record(
            Safe403Stage.MANIFEST,
            403,
            safeUrl,
            "Confirm you’re not a bot".toByteArray(),
            Safe403Transport.MEDIA3_OKHTTP,
        )
        assertEquals(Safe403Reason.BOT_WALL, Safe403Diagnostics.events.value?.reason)
    }

    @Test
    fun `only status 403 is eligible including unsupported 429`() {
        listOf(200, 401, 404, 429, 500).forEach { status ->
            Safe403Diagnostics.record(
                Safe403Stage.AUDIO,
                status,
                safeUrl,
                "too many requests".toByteArray(),
                Safe403Transport.MEDIA3_OKHTTP,
            )
            assertNull("status $status", Safe403Diagnostics.events.value)
        }
    }

    @Test
    fun `diagnostic constructor rejects non 403`() {
        try {
            Safe403Diagnostic(
                Safe403Stage.AUDIO,
                429,
                Safe403Host.YOUTUBE_COM,
                Safe403Client.WEB,
                Safe403Transport.MEDIA3_OKHTTP,
                Safe403Reason.UNKNOWN,
            )
            throw AssertionError("expected constructor rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `clipboard serialization has exactly six fixed keys and safe enum host`() {
        val event =
            Safe403Diagnostic(
                Safe403Stage.VIDEO,
                403,
                Safe403Host.GOOGLEVIDEO_COM,
                Safe403Client.TVHTML5,
                Safe403Transport.MEDIA3_OKHTTP,
                Safe403Reason.BOT_WALL,
            )
        assertEquals(
            "stage=VIDEO\nhttp_status=403\nhost=GOOGLEVIDEO_COM\nclient=TVHTML5\n" +
                "transport=MEDIA3_OKHTTP\nreason=BOT_WALL",
            event.toClipboardText(),
        )
    }

    @Test
    fun `diagnostic data fields contain only enums and int`() {
        Safe403Diagnostic::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) }
            .forEach { field ->
                assertTrue(
                    "unsafe field ${field.name}: ${field.type}",
                    field.type.isEnum || field.type == Int::class.javaPrimitiveType,
                )
                assertFalse(field.type == String::class.java)
                assertFalse(field.type == ByteArray::class.java)
                assertFalse(Throwable::class.java.isAssignableFrom(field.type))
            }
    }

    @Test
    fun `store replacement expiry uses injected clock and events value`() =
        runTest {
            val now = AtomicLong(0)
            val store = Safe403DiagnosticStore(backgroundScope, ttlMillis = 120_000, clockMs = now::get)
            val first =
                Safe403Diagnostic(
                    Safe403Stage.AUDIO,
                    403,
                    Safe403Host.GOOGLE_COM,
                    Safe403Client.WEB,
                    Safe403Transport.MEDIA3_OKHTTP,
                    Safe403Reason.UNKNOWN,
                )
            val replacement = first.copy(stage = Safe403Stage.VIDEO)
            store.record(first)
            runCurrent()
            now.set(60_000)
            advanceTimeBy(60_000)
            store.record(replacement)
            runCurrent()
            now.set(120_000)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(replacement, store.events.value)
            now.set(180_000)
            advanceTimeBy(60_000)
            runCurrent()
            assertNull(store.events.value)
            store.record(first)
            runCurrent()
            store.clear()
            assertNull(store.events.value)
        }
}
