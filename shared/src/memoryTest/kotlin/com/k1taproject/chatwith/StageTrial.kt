package com.k1taproject.chatwith

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*

// The same fixture runs through Room and Windows SQLite with intercepted HTTP responses.
suspend fun stageTrial(engine: ChatEngine, db: History, respond: (String) -> Unit) {
    val book = engine.memories
    val archive = book.archive
    suspend fun apply(json: String, prompt: String = "聚会 出门 咖啡 胶卷") {
        val ids = db.insert(listOf(Message(chatId = engine.id, role = "user", text = prompt),
            Message(chatId = engine.id, role = "assistant", text = "好")))
        respond("""{"memories":[${json.replace("SOURCES", "[${ids.first()},${ids.first()},${ids.last()}]")}]}""")
        archive.start(archive.plan(ids.first(), ids.last()))
        withTimeout(5000) { archive.state.first { !it.busy } }
        assertTrue(archive.state.value.text, book.ledger.value.contains(ids.first()))
    }
    fun note(id: Long) = book.items.value.single { it.id == id }
    apply("""{"op":"CREATE","text":"他似乎不喜欢出门","kind":"印象","sources":SOURCES},
        {"op":"CREATE","text":"上周拒绝聚会","kind":"经历","sources":SOURCES}""")
    assertEquals(2, note(1).sources.size)
    apply("""{"op":"UPDATE","id":1,"version":1,"text":"他喜欢和熟人出门，可能偏好小范围活动","reason":"他解释只是不喜欢人多","sources":SOURCES}""",
        "我喜欢和熟人出门，只是不喜欢人多的聚会")
    assertEquals("他似乎不喜欢出门", note(1).history.last().before)
    assertEquals("印象", note(1).kind)
    assertTrue(note(2).active)
    assertFalse(engine.preview("出门").body.contains("他似乎不喜欢出门"))
    assertTrue(engine.preview("以前你怎么看我出门").body.contains("他似乎不喜欢出门"))
    apply("""{"op":"REINFORCE","id":1,"sources":SOURCES},{"op":"REINFORCE","id":1,"sources":SOURCES}""")
    assertEquals(4, note(1).importance)
    assertEquals(0L, note(1).mentioned)
    apply("""{"op":"IGNORE"}""")
    assertEquals(3, note(1).revision)
    apply("""{"op":"SUPERSEDE","id":1,"text":"他现在喜欢大规模聚会","sources":SOURCES}""")
    assertFalse(note(1).active)
    assertTrue(3L in note(1).history.last().related)
    assertTrue(note(3).active)
    book.save(Memory(text = "周日取胶卷", kind = "计划"))
    book.save(Memory(text = "周日拿胶卷", kind = "计划"))
    apply("""{"op":"MERGE","id":4,"mergeIds":[5],"text":"周日取胶卷","sources":SOURCES}""")
    assertFalse(note(5).active)
    assertTrue(5L in note(4).history.last().related)
    apply("""{"op":"INVALIDATE","id":4,"reason":"取消取件","sources":SOURCES}""")
    assertFalse(note(4).active)
    book.save(Memory(text = "喜欢咖啡"))
    book.save(Memory(text = "不喜欢咖啡"))
    apply("""{"op":"MERGE","id":6,"mergeIds":[7],"text":"喜欢咖啡","sources":SOURCES}""")
    assertTrue(note(6).active && note(7).active)
    assertTrue(archive.state.value.events.any { "拒绝" in it })
    book.save(note(7).copy(locked = true))
    apply("""{"op":"UPDATE","id":7,"text":"咖啡","sources":SOURCES}""")
    assertEquals("不喜欢咖啡", note(7).text)

    // Successful sources remain covered while a category conflict can be revisited separately.
    val ids = db.insert(listOf(Message(chatId = engine.id, role = "user", text = "我喜欢和熟人出门聚会"),
        Message(chatId = engine.id, role = "assistant", text = "下次约他们去拍照吧")))
    respond("""{"memories":[{"op":"UPDATE","id":3,"kind":"偏好","text":"喜欢和熟人出门","sources":[${ids.first()}]},
        {"op":"CREATE","kind":"独立经历","text":"我提议约朋友拍照","sources":[${ids.last()}]}]}""")
    archive.start(archive.plan(ids.first(), ids.last()))!!.join()
    assertFalse(book.ledger.value.contains(ids.first()))
    assertTrue(book.ledger.value.contains(ids.last()))
    assertEquals(3L, book.ledger.value.conflicts.single().target)
    assertTrue(archive.state.value.text.contains("部分完成"))
    val retry = archive.plan(ids.first(), ids.last())
    assertEquals(1, retry.count)
    respond("""{"memories":[{"op":"UPDATE","id":3,"text":"他可能更喜欢和熟人出门","sources":[${ids.first()}]}]}""")
    archive.start(retry)!!.join()
    assertTrue(book.ledger.value.conflicts.isEmpty())
    assertTrue(book.ledger.value.contains(ids.first()))
    assertEquals("印象", note(3).kind)
    assertTrue("熟人" in note(3).text)
}

suspend fun dailyTrial(engine: ChatEngine, db: History, respond: (String) -> Unit, calls: () -> Int) {
    val book = engine.memories
    val auto = book.automatic
    suspend fun add(text: String) = db.insert(listOf(Message(chatId = engine.id, role = "user",
        time = System.currentTimeMillis() - 3 * 86_400_000L, text = text))).single()
    val old = add("开启之前")
    auto.configure(true, 3, 20000)
    auto.checkDue()
    assertEquals(0, calls())
    val id = add("仅有一条")
    val before = book.ledger.value
    val preview = book.archive.previewAutomatic()
    assertTrue(preview.request.contains("仅有一条"))
    assertFalse(preview.request.contains("开启之前"))
    assertEquals(before, book.ledger.value)
    assertEquals(0, calls())
    respond("""{"memories":[]}""")
    auto.checkDue()
    assertEquals(1, calls())
    assertFalse(book.ledger.value.contains(old))
    assertTrue(book.ledger.value.contains(id))
    assertEquals(preview.request, book.archive.traces.value.last().request)
    assertTrue(book.ledger.value.receipts.single().automatic)
    auto.checkDue()
    assertEquals(1, calls())
    val tail = add("余额限制")
    auto.configure(true, 3, 1)
    auto.checkDue()
    assertEquals(1, calls())
    assertFalse(book.ledger.value.contains(tail))
    auto.configure(false, 3, 20000)
    auto.checkDue()
    assertEquals(1, calls())
    book.archive.start(book.archive.plan(tail, tail))!!.join()
    assertEquals(2, calls())
    assertTrue(book.ledger.value.contains(tail))
    auto.configure(true, 3, 20000)
    auto.checkDue()
    assertEquals(2, calls())
    assertEquals(1, book.ledger.value.auto.charges.size)
    assertEquals(2, book.ledger.value.receipts.size)
}
