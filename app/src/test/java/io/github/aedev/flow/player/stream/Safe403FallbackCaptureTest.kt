package io.github.aedev.flow.player.stream

import io.github.aedev.flow.player.error.Safe403Diagnostics
import io.ktor.client.plugins.ResponseException
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Safe403FallbackCaptureTest {
    @After
    fun clear() {
        Safe403Diagnostics.clear()
    }

    @Test
    fun bodyPrefixIsLimitedToSixteenKiB() =
        runTest {
            val input = ByteArray(32 * 1024) { 'x'.code.toByte() }
            "SECRET_AFTER_THE_LIMIT".toByteArray().copyInto(input, 16 * 1024)
            val prefix = Safe403FallbackCapture.readPrefix(ByteReadChannel(input))
            assertEquals(16 * 1024, prefix.size)
            assertArrayEquals(input.copyOf(16 * 1024), prefix)
        }

    @Test
    fun shortAndEmptyResponsesAreReadWithoutPadding() =
        runTest {
            val input = "Sign in to confirm you’re not a bot".toByteArray()
            assertArrayEquals(input, Safe403FallbackCapture.readPrefix(ByteReadChannel(input)))
            assertArrayEquals(ByteArray(0), Safe403FallbackCapture.readPrefix(ByteReadChannel(ByteArray(0))))
        }

    @Test
    fun ordinaryExceptionTextIsNeverTreatedAsAnHttpResponse() =
        runTest {
            Safe403Diagnostics.clear()
            Safe403FallbackCapture.capture(IllegalStateException("403 SECRET_TOKEN email=private@example.test"))
            Safe403FallbackCapture.capture(null)
            assertNull(Safe403Diagnostics.snapshot())
        }

    @Test
    fun non403ResponseDoesNotReplaceLast403OrReadBody() =
        runTest {
            Safe403Diagnostics.clear()
            val response = mockk<HttpResponse>()
            every { response.status } returns HttpStatusCode.TooManyRequests
            val error = mockk<ResponseException>()
            every { error.response } returns response
            Safe403FallbackCapture.capture(error)
            assertNull(Safe403Diagnostics.snapshot())
        }
}
