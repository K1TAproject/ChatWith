package com.k1taproject.chatwith

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime
import java.time.ZoneId

class DailyTest {
    private val time = ZonedDateTime.parse("2026-12-19T23:59:00+08:00[Asia/Shanghai]")
    private val ms = time.toInstant().toEpochMilli()
    private val policy = AutoPolicy(true, 0, 0)
    private val ledger = Ledger(auto = policy)
    private fun message(id: Long, ago: Long = 1, text: String = "晚安") =
        Message(id, "user", text, ms - ago * MINUTE)
    private val rows = listOf(message(1))
    private val completed = ledger.copy(receipts = listOf(BatchReceipt(1,1,100,90,10,400,null,0,
        at = ms, days = listOf("2026-12-19"))))

    @Test fun oneAt2359AndEmpty() {
        assertEquals(ms, schedule(time.minusSeconds(1), ledger, rows, false).at)
        assertEquals("", schedule(time.minusSeconds(1), ledger, rows, false).trigger)
        assertEquals(DAILY, schedule(time, ledger, rows, false).trigger)
        assertEquals("", schedule(time, ledger, emptyList(), false).trigger)
        assertEquals("", schedule(time, ledger, rows, true).trigger)
        assertEquals("", schedule(time, ledger, listOf(message(1, 0)), false).trigger)
        assertEquals(DAILY, schedule(time.plusSeconds(20), ledger, listOf(message(1, 0)), false).trigger)
        assertEquals("", schedule(time, completed, rows, false).trigger)
    }

    @Test fun tailsWaitUntilNextNightAndRecoverAcrossMidnight() {
        val tail = rows + message(2, 0)
        assertEquals("", schedule(time.plusHours(1), completed, tail, false).trigger)
        assertEquals("", schedule(time.plusHours(3), completed, tail, false).trigger)
        assertEquals(RECOVERY, schedule(time.plusDays(1), completed, tail, false).trigger)
        assertEquals(RECOVERY, schedule(time.plusHours(3), ledger, rows, false).trigger)
        assertEquals(RECOVERY, schedule(time.plusDays(4).minusHours(1), ledger, rows, false).trigger)
        assertEquals(0, schedule(time.plusDays(4), completed, rows, false).pending)
    }

    @Test fun deferredRevisionDoesNotBlockOtherMessagesOrLoop() {
        val issue = RevisionConflict(1, 2, 1, "修订冲突", ms + 86400000)
        val deferred = ledger.copy(conflicts = listOf(issue))
        assertEquals(issue.retryAt, schedule(time, deferred, rows, false).at)
        assertEquals(2L, schedule(time, deferred, rows + message(2), false).first)
        assertEquals(DAILY, schedule(time.plusDays(1), deferred, rows, false).trigger)
        val held = ledger.copy(conflicts = listOf(issue.copy(retryAt = Long.MAX_VALUE)))
        assertEquals(0L, schedule(time.plusDays(4), held, rows, false).at)
        assertEquals(1, schedule(time.plusDays(4), held, rows, false).pending)
    }

    @Test fun thresholdsIdleAndReserve() {
        val before = time.minusHours(1)
        val many = (1L..30L).map { message(it, 91) }
        assertEquals(ORDINARY, schedule(before, ledger, many, false).trigger)
        assertEquals(ORDINARY, schedule(before, ledger, listOf(message(1, 91, "字".repeat(2000))), false).trigger)
        assertEquals("", schedule(before, ledger, many.drop(1), false).trigger)
        assertEquals("", schedule(before, ledger, many + message(31, 89), false).trigger)
        assertEquals("", schedule(before, ledger.copy(auto = policy.copy(lastOrdinary = ms - 180 * MINUTE)), many, false).trigger)
        val reserved = ledger.copy(auto = policy.copy(calls = 1))
        assertEquals("", schedule(before, reserved, many, false).trigger)
        assertEquals(DAILY, schedule(time, reserved, many, false).trigger)
    }

    @Test fun clockRollbackAndZoneChangeDoNotResetQuota() {
        val charged = policy.copy(calls = 1, charges = listOf(AutoCharge("2026-12-19", 100, ms)))
        val changed = time.withZoneSameInstant(ZoneId.of("Pacific/Auckland"))
        assertEquals(1, charged.today(changed).size)
        assertEquals("", schedule(time.minusHours(1), ledger.copy(auto = charged), rows, false).trigger)
        assertEquals("", schedule(time, ledger.copy(auto = charged), rows, false).trigger)
        assertEquals(0, schedule(changed, completed, rows, false).pending)
        assertEquals("", schedule(time, Ledger(), rows, false).trigger)
    }
}
