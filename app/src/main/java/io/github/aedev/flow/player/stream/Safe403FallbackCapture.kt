package io.github.aedev.flow.player.stream

import io.github.aedev.flow.player.error.Safe403Client
import io.github.aedev.flow.player.error.Safe403Diagnostics
import io.github.aedev.flow.player.error.Safe403Stage
import io.github.aedev.flow.player.error.Safe403Transport
import io.ktor.client.plugins.ResponseException
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

internal object Safe403FallbackCapture {
    private const val MAX_BODY_BYTES = 16 * 1024
    private const val OBSERVATION_TIMEOUT_MS = 50L

    suspend fun capture(
        error: Throwable?,
        clientHint: Safe403Client = Safe403Client.UNKNOWN,
    ) {
        val response = (error as? ResponseException)?.response ?: return
        if (response.status.value != 403) return
        val prefix =
            try {
                withTimeoutOrNull(OBSERVATION_TIMEOUT_MS) { readPrefix(response.bodyAsChannel()) } ?: ByteArray(0)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ByteArray(0)
            }
        Safe403Diagnostics.record(
            stage = Safe403Stage.FALLBACK,
            statusCode = response.status.value,
            url =
                response.call.request.url
                    .toString(),
            responseBody = prefix,
            transport = Safe403Transport.INNERTUBE_OKHTTP,
            clientHint = clientHint,
        )
    }

    internal suspend fun readPrefix(channel: ByteReadChannel): ByteArray {
        val buffer = ByteArray(MAX_BODY_BYTES)
        var count = 0
        while (count < buffer.size) {
            val read = channel.readAvailable(buffer, count, buffer.size - count)
            if (read <= 0) break
            count += read
        }
        return buffer.copyOf(count)
    }
}
