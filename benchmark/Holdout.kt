package com.k1taproject.chatwith

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.File

// Unseen questions use a separate database. Keep them out of threshold selection.
suspend fun holdout(v: LocalVectors) = withDb { db ->
    val cases = File("benchmark/holdout025.tsv").readLines().map { it.split('\t') }
    val targets = cases.map { it.first() }.filter { it != "-" }
    check(targets.distinct().size == 25 && cases.size == 31)
    val e = ChatEngine(db, Synthetic(), ChatApi(), vectors = v)
    val book = e.memories
    book.load()
    val batch = (targets + notes.drop(40).take(475)).mapIndexed { i, text ->
        Memory(id = i + 1L, text = text, created = 1797000000000).revised("手动新增")
    }
    book.gate.withLock { book.commit(batch) }
    withTimeout(60000) { book.items.first { rows -> rows.size == 500 && rows.none(book::needsIndex) } }
    output.resolve("holdout.jsonl").writeText("")
    for ((target, query) in cases) for (mode in listOf(RecallMode.WORDS, RecallMode.HYBRID)) {
        val ids = e.preview(query, mode).recall!!.selected.map { it.substringBefore(' ').drop(1).toInt() }
        "holdout".write("query" to query, "mode" to mode.name, "target" to targets.indexOf(target) + 1, "ids" to ids)
    }
    engineStop(e)
}
