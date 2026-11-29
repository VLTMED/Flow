package io.github.aedev.flow.player.datasource

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import io.github.aedev.flow.player.error.Safe403Diagnostics
import io.github.aedev.flow.player.error.Safe403Stage
import io.github.aedev.flow.player.error.Safe403Transport
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Captures only an eligible, sanitized 403 diagnostic; it never retains or returns raw data. */
@UnstableApi
internal object Safe403Capture {
    /** Infers the media operation from the request URL, or null when it is ambiguous. */
    fun stageOf(url: String): Safe403Stage? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val mime = parsed.queryParameter("mime")?.lowercase()
        when {
            mime?.startsWith("audio/") == true -> return Safe403Stage.AUDIO
            mime?.startsWith("video/") == true -> return Safe403Stage.VIDEO
        }

        val path = parsed.encodedPath.lowercase()
        return when {
            path.startsWith("/api/manifest/") ||
                path.endsWith(".mpd") ||
                path.endsWith(".m3u8") -> Safe403Stage.MANIFEST

            else -> null
        }
    }

    /** Delegates sanitization to core and deliberately preserves the caller's exception flow. */
    fun capture(
        exception: HttpDataSource.InvalidResponseCodeException,
        dataSpec: DataSpec,
    ) {
        if (exception.responseCode != HTTP_FORBIDDEN) return
        val stage = stageOf(dataSpec.uri.toString()) ?: return
        Safe403Diagnostics.record(
            stage = stage,
            statusCode = exception.responseCode,
            url = dataSpec.uri.toString(),
            responseBody = exception.responseBody,
            transport = Safe403Transport.MEDIA3_OKHTTP,
        )
    }

    private const val HTTP_FORBIDDEN = 403
}
