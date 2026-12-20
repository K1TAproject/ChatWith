package com.k1taproject.chatwith

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*

suspend fun checkSemanticTrial(engine: ChatEngine, vectors: LocalVectors): String {
    val pairs = listOf(
        "上次出门拍照时，备用电池忘在另一个包里了" to "又忘带给相机供电的东西了",
        "工作日早上不喝咖啡，通常泡一杯茶" to "我平日早餐喜欢喝什么饮料",
        "小满对猫毛过敏" to "她为什么见到猫就打喷嚏",
        "周日打算去取冲洗好的胶卷" to "周末什么时候去拿底片",
        "毕业设计答辩已通过" to "学校论文最后的口头考核怎么样了",
        "林舟搬到了杭州" to "林舟现在住在哪座城市",
        "昨天忘记带雨伞" to "下雨天落下了什么",
        "最近睡得很晚，凌晨两点才入睡" to "我最近总是熬夜吗",
        "喜欢吃辣，不爱吃甜食" to "我口味偏甜还是偏辣",
        "相机是去年生日买的" to "拍照的设备是何时购入的"
    )
    val book = engine.memories
    for ((text, _) in pairs) book.save(Memory(text = text))
    assertTrue(engine.preview("相机电池", RecallMode.OFF).recall!!.selected.isEmpty())
    assertTrue(engine.preview("相机电池", RecallMode.WORDS).recall!!.selected.isNotEmpty())
    val started = System.nanoTime()
    val result = withTimeout(60000) { vectors.state.first { !it.working } }
    assertTrue(result.label, result.ready)
    val loaded = System.nanoTime()
    withTimeout(30000) { book.items.first { list -> list.all { !book.needsIndex(it) } } }
    val indexed = System.nanoTime()
    val before = book.items.value
    var top = 0
    val ms = pairs.mapIndexed { i, (_, query) ->
        val view = engine.preview(query).recall!!
        assertEquals(RecallMode.HYBRID.label, view.mode)
        if (view.selected.firstOrNull()?.startsWith("#${i+1} ") == true) top++
        if (i == 0) assertTrue(view.toString(), view.selected.firstOrNull()?.startsWith("#1 ") == true)
        view.elapsed
    }
    assertTrue(engine.preview("早安").recall!!.selected.isEmpty())
    assertTrue("top=$top", top >= 8)
    assertTrue(engine.traces?.rounds?.value.isNullOrEmpty())
    assertEquals(before, book.items.value)
    assertTrue(book.messages().isEmpty())
    book.rebuildIndex()
    withTimeout(30000) { book.items.first { rows -> rows.all { !book.needsIndex(it) } } }
    assertEquals(before.map { it.history }, book.items.value.map { it.history })
    vectors.enable(false)
    assertTrue(engine.preview("备用电池").recall!!.mode.contains("关键词"))
    assertEquals(10, book.items.value.size)
    vectors.enable(true)
    assertTrue(withTimeout(30000) { vectors.state.first { !it.working } }.ready)
    assertEquals(RecallMode.HYBRID.label, engine.preview("备用电池").recall!!.mode)
    return "top=$top/10 installMs=${(loaded-started)/1000000} index10Ms=${(indexed-loaded)/1000000} medianMs=${ms.sorted()[5]}"
}
