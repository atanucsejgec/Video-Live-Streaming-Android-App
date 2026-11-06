package com.ctpl.livestreamer.stream

import com.ctpl.livestreamer.session.StreamSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tries to get a lost camera back during a broadcast, on the same schedule as a lost
 * connection. All calls must be made on the single thread that runs [scope].
 */
class CameraRecovery(
    private val scope: CoroutineScope,
    private val reopen: () -> Unit,
    private val onGaveUp: () -> Unit,
) {
    private var job: Job? = null

    /** Starts the retries. A further failure during them does not extend the deadline. */
    fun lost() {
        if (job != null) return
        job = scope.launch {
            var waited = 0L
            while (true) {
                delay(StreamSession.RETRY_INTERVAL_MS)
                waited += StreamSession.RETRY_INTERVAL_MS
                if (waited >= StreamSession.GRACE_PERIOD_MS) {
                    job = null
                    onGaveUp()
                    return@launch
                }
                reopen()
            }
        }
    }

    fun recovered() = cancel()

    fun cancel() {
        job?.cancel()
        job = null
    }
}
