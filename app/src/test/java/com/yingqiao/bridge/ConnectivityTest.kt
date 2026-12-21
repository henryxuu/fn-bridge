package com.yingqiao.bridge

import com.yingqiao.bridge.platform.connectionStates
import com.yingqiao.bridge.ui.LibraryAction
import com.yingqiao.bridge.ui.libraryAction
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectivityTest {
    @Test fun startupCanBecomeUsableAfterTheLastSystemCallback() = runBlocking {
        var queries = 0
        val states = flowOf(Unit).connectionStates { ++queries >= 3 }.take(2).toList()
        assertEquals(listOf(false, true), states)
        assertEquals(LibraryAction.VERIFY_SESSION, libraryAction(true, false, states.last(), true))
        assertEquals(LibraryAction.STAY, libraryAction(true, true, states.last(), true))
    }

    @Test fun lossAndRecoveryBothArriveEvenWhenTheFirstQueryStillSeesTheOldNetwork() = runBlocking {
        val changes = Channel<Unit>(Channel.CONFLATED)
        changes.send(Unit)
        var active = true
        var pending: Boolean? = null
        val observed = mutableListOf<Boolean>()
        withTimeout(5_000) {
            changes.receiveAsFlow().connectionStates {
                val snapshot = active
                active = pending ?: active
                pending = null
                snapshot
            }.take(3).collect { online ->
                observed += online
                if (observed.size < 3) {
                    pending = !online
                    changes.send(Unit)
                }
            }
        }
        assertEquals(listOf(true, false, true), observed)
    }

    @Test fun duplicateSignalsForAnOldRouteDoNotInterruptItsReplacementOrPollForever() = runBlocking {
        var queries = 0
        val states = withTimeout(5_000) {
            flowOf(Unit, Unit, Unit).connectionStates { queries++; true }.toList()
        }
        assertEquals(listOf(true), states)
        assertTrue(queries in 2..6)
    }

    @Test fun leavingTheScreenUnregistersTheListenerAndCancelsPendingRechecks() = runBlocking {
        var removed = false
        var queries = 0
        val changes = callbackFlow<Unit> {
            trySend(Unit)
            awaitClose { removed = true }
        }
        assertTrue(changes.connectionStates { queries++; true }.first())
        assertTrue(removed)
        assertEquals(1, queries)
    }
}
