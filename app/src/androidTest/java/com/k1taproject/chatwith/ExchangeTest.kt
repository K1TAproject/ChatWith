package com.k1taproject.chatwith

import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.File

// Only for dedicated synthetic upgrade fixtures, never normal installations.
class ExchangeTest {
    @Test fun upgradeAndExchange() = runBlocking {
        val mode = InstrumentationRegistry.getArguments().getString("cw13Fixture")
        Assume.assumeTrue(mode == "send" || mode == "receive")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ChatApp
        val source = app.store(2)
        val migrated = InstrumentationRegistry.getArguments().getString("cw20") == "true"
        if (migrated) {
            assertEquals("林舟", source.settings.profile().name)
            assertEquals("周六取照片", source.settings.profile().memory)
            assertFalse(source.settings.hasKey)
        } else {
            assertEquals("Echo", source.settings.profile().name)
            assertTrue(source.settings.key() == "cw-local-fixture")
            assertNotNull(source.settings.profile().avatar)
            assertEquals("周末去取胶卷 📷", source.settings.profile().memory)
            assertEquals("安静但健谈", source.settings.profile().persona)
        }
        assertEquals(8200, source.settings.profile().budget)
        val original = source.exportRole()
        val messages = app.dao.observe(2).first()
        assertEquals(6, messages.size)
        assertEquals(217L, app.dao.usage(2).first().tokens)
        assertFalse(original.decodeToString().contains("cw-local-fixture"))
        if (mode == "send") {
            assertEquals(2, app.lastChat)
            File(app.cacheDir, "android.json").writeBytes(original)
            val clock = java.time.LocalDateTime.of(2026, 12, 18, 12, 34)
            val context = ChatContext(source.settings.profile(), messages.last().text, clock)
            val history = context.selectHistory(messages.last().id, messages.size - 1) { app.dao.recent(it, 2) }
            File(app.cacheDir, "android.json.request").writeText(context.request(history).toString())
        } else {
            val data = File(app.cacheDir, "returned.json").inputStream().use { input ->
                Transfer.read(input) { BitmapFactory.decodeByteArray(it, 0, it.size)?.width == 192 }
            }
            val ids = app.chatIds
            assertTrue(runCatching { app.importCopy(data, source.settings.profile().name) }.isFailure)
            assertEquals(ids, app.chatIds)
            val id = app.importCopy(data, data.uniqueName(ids.map { app.store(it).settings.profile().name }))
            val result = app.store(id)
            assertNotEquals(source.id, id)
            assertFalse(result.settings.hasKey)
            assertEquals(source.settings.profile().copy(name = result.settings.profile().name), result.settings.profile())
            val after = app.dao.observe(id).first()
            assertEquals(messages.map { it.copy(id = 0, chatId = 0) }, after.map { it.copy(id = 0, chatId = 0) })
            assertTrue(after.none { a -> messages.any { it.id == a.id } })
            assertEquals(app.dao.usage(2).first(), app.dao.usage(id).first())
            assertEquals("还有呢", app.dao.unanswered(id).single().text)
            result.clear()
            assertArrayEquals(original, source.exportRole())
            app.delete(id)
            assertEquals(ids, app.chatIds)
        }
    }
}
