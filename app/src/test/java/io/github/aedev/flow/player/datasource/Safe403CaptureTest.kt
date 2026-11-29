package io.github.aedev.flow.player.datasource

import android.app.Application
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.github.aedev.flow.player.error.Safe403Diagnostics
import io.github.aedev.flow.player.error.Safe403Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class Safe403CaptureTest {
    @Before
    fun clearDiagnostics() {
        Safe403Diagnostics.clear()
    }

    @Test
    fun stageOfRecognizesAudioVideoAndManifest() {
        assertEquals(
            Safe403Stage.AUDIO,
            Safe403Capture.stageOf("https://rr1---sn.googlevideo.com/videoplayback?mime=audio%2Fmp4"),
        )
        assertEquals(
            Safe403Stage.VIDEO,
            Safe403Capture.stageOf("https://rr1---sn.googlevideo.com/videoplayback?mime=video%2Fmp4"),
        )
        assertEquals(
            Safe403Stage.MANIFEST,
            Safe403Capture.stageOf("https://www.youtube.com/api/manifest/dash/id"),
        )
        assertEquals(
            Safe403Stage.MANIFEST,
            Safe403Capture.stageOf("https://www.youtube.com/video.m3u8"),
        )
    }

    @Test
    fun unknownStageIsSkipped() {
        val spec = spec("https://rr1---sn.googlevideo.com/videoplayback?foo=bar")
        Safe403Capture.capture(httpError(403, "secret@example.test"), spec)
        assertNull(Safe403Diagnostics.snapshot())
    }

    @Test
    fun non403IsSkipped() {
        val spec = spec("https://rr1---sn.googlevideo.com/videoplayback?mime=audio%2Fmp4")
        Safe403Capture.capture(httpError(429, "too many requests"), spec)
        assertNull(Safe403Diagnostics.snapshot())
    }

    @Test
    fun externalHostIsRejectedByCore() {
        val spec = spec("https://example.com/video.m3u8")
        Safe403Capture.capture(httpError(403, "sign in to confirm you're not a bot"), spec)
        assertNull(Safe403Diagnostics.snapshot())
    }

    @Test
    fun captureStoresOnlySafeEnumFieldsAndNeverPotOrBody() {
        val spec =
            spec(
                "https://rr1---sn.googlevideo.com/videoplayback?mime=video%2Fmp4&pot=secret-pot",
            )
        Safe403Capture.capture(
            httpError(403, "user@example.com pot=secret-pot unusual unrelated text"),
            spec,
        )

        val event = Safe403Diagnostics.snapshot()
        requireNotNull(event)
        assertEquals(Safe403Stage.VIDEO, event.stage)
        assertEquals(403, event.statusCode)
        assertEquals("GOOGLEVIDEO_COM", event.host.name)
        assertEquals("UNKNOWN", event.reason.name)
        val exported = event.toClipboardText()
        assertFalse(exported.contains("secret-pot"))
        assertFalse(exported.contains("user@example.com"))
        assertFalse(exported.contains("unusual"))
    }

    private fun spec(url: String) = DataSpec.Builder().setUri(url).build()

    private fun httpError(
        status: Int,
        body: String,
    ) = HttpDataSource.InvalidResponseCodeException(
        status,
        null,
        null,
        emptyMap(),
        spec("https://rr1---sn.googlevideo.com/videoplayback?mime=audio%2Fmp4"),
        body.toByteArray(),
    )
}
