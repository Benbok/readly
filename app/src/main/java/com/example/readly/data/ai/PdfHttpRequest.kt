package com.example.readly.data.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException

private val pdfHttpSlot = Mutex()

/** Release the shared slot only after the blocking call unwinds, even on cancellation. */
internal suspend fun <T> pdfHttpRequest(block: ((HttpURLConnection) -> Unit) -> T): T = pdfHttpSlot.withLock {
    withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            try {
                val result = block { connection ->
                    continuation.invokeOnCancellation {
                        // Closing a connection can block; don't run it on the UI thread.
                        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { runCatching { connection.disconnect() } })
                    }
                    // Cancellation during payload preparation must not send a new request.
                    continuation.context.ensureActive()
                }
                continuation.resumeWith(Result.success(result))
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    }
}
