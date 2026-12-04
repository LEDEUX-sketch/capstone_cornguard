package com.cornguard.app.data.sync

import com.cornguard.app.ui.common.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the farms on the phone in line with the server (FarmRepository.sync) while the owner is
 * signed in and the phone is online: at once, whenever a farm is recorded or removed
 * ([localChanges]), and every [IDLE_REFRESH_MS] otherwise. Failures retry with the same backoff as
 * [ShareQueue]. Going offline or signing out pauses it. Runs only while the app process is alive.
 */
class FarmSync(
    private val sync: suspend (uid: String) -> Boolean,
    private val localChanges: Flow<Unit>,
    private val signedInUid: Flow<String?>,
    private val online: Flow<Boolean>,
) {

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope): Job = scope.launch {
        combine(signedInUid.distinctUntilChanged(), online.distinctUntilChanged()) { uid, isOnline -> uid.takeIf { isOnline } }
            .distinctUntilChanged()
            .collectLatest { uid -> if (uid != null) runWhileOnline(uid) }
    }

    private suspend fun runWhileOnline(uid: String) {
        var backoff = ShareQueue.INITIAL_BACKOFF_MS
        while (true) {
            val ok = runCatchingCancellable { sync(uid) }.getOrDefault(false)
            val wait = if (ok) IDLE_REFRESH_MS else backoff
            backoff = if (ok) ShareQueue.INITIAL_BACKOFF_MS else ShareQueue.nextBackoffMs(backoff)
            withTimeoutOrNull(wait) { localChanges.first() }
        }
    }

    companion object {
        const val IDLE_REFRESH_MS = 15 * 60_000L
    }
}
