package com.k1taproject.chatwith

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplyTimingTest {
    @Test fun noDeadlineWhileTypingThenEightSecondsOfSilence() = runTest {
        val timing = ReplyTiming { currentTime }
        val request = launch { timing.awaitRequest() }
        advanceTimeBy(1799)
        repeat(12) {
            assertFalse(request.isCompleted)
            timing.edited(true)
            advanceTimeBy(3000)
        }
        timing.edited(true)
        advanceTimeBy(7999)
        runCurrent()
        assertFalse(request.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(request.isCompleted)
    }

    @Test fun emptyDraftAndFreshSendRestartShortWindow() = runTest {
        val timing = ReplyTiming { currentTime }
        val request = launch { timing.awaitRequest() }
        advanceTimeBy(1400)
        timing.edited(true)
        advanceTimeBy(3000)
        timing.edited(false)
        advanceTimeBy(1799)
        timing.edited(false)
        advanceTimeBy(1799)
        assertFalse(request.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(request.isCompleted)
    }

    @Test fun pausesAndResumesRemainingDelayWithoutRestarting() = runTest {
        val timing = ReplyTiming { currentTime }
        val message = launch { timing.awaitDelivery(1000) }
        advanceTimeBy(400)
        assertTrue(timing.isTyping.value)
        timing.edited(true)
        advanceTimeBy(2000)
        assertFalse(timing.isTyping.value)
        timing.edited(true)
        advanceTimeBy(7999)
        runCurrent()
        assertFalse(message.isCompleted)
        assertFalse(timing.isTyping.value)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(timing.isTyping.value)
        advanceTimeBy(599)
        assertFalse(message.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(message.isCompleted)
        assertFalse(timing.isTyping.value)
    }

    @Test fun deletingDraftUnblocksEvenAnAlreadyDueMessage() = runTest {
        val timing = ReplyTiming { currentTime }
        timing.edited(true)
        val message = launch { timing.awaitDelivery(0) }
        advanceTimeBy(1000)
        assertFalse(message.isCompleted)
        timing.edited(false)
        runCurrent()
        assertTrue(message.isCompleted)
    }

    @Test fun delayBoundsAndNetworkCredit() {
        repeat(30) {
            assertTrue(typingDelay("……") in 300L..800L)
            assertTrue(typingDelay("哈哈哈哈哈") in 800L..1500L)
            assertTrue(typingDelay("这是一条普通长度的聊天消息") in 1500L..3000L)
            assertTrue(typingDelay("长".repeat(31)) in 3000L..6000L)
            assertEquals(0L, typingDelay("啊？", 1200))
        }
    }
}
