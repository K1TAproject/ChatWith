package com.k1taproject.chatwith

// Reconstruct this role's ephemeral focus from delivered rows only. Most recent first.
// A long split answer must not crowd the initiating user message out of the window.
internal fun conversationTopic(recent: List<Message>, role: Int): String {
    val rows = recent.filter { it.chatId == role }.take(18)
    if (rows.size <= 3) return rows.asReversed().joinToString(" ") { it.text }
    val focus = mutableListOf<String>()
    var users = 0
    var replies = 0
    for (row in rows) {
        val line = row.text.trim()
        if (row.role == "assistant") {
            if (replies++ < 2) focus.add(line.takeLast(26))
            continue
        }
        if (row.role != "user") continue
        val change = transition.find(line)
        if (change != null) {
            focus.add(line.substring(change.range.last + 1).takeLast(48))
            break
        }
        if (line.length <= 2 && terms(line).none { it.length > 1 }) continue
        focus.add(line.takeLast(48))
        if (++users >= 3 || !needsTopic(line) && line.length >= 5) break
        replies = 0
    }
    return focus.asReversed().joinToString(" ").takeLast(120)
}

internal fun demand(query: String, history: String): String {
    val excluded = excludedTopic(query)
    val context = if (needsTopic(query) && excluded == null) history.takeLast(100) else ""
    return buildList {
        add(when {
            comparison.containsMatchIn(query) -> "比较对象与条件"
            multiple.containsMatchIn(query) || joint.containsMatchIn(query) || questionPart.findAll(query).take(2).count() > 1 -> "多项需求"
            pastQuestion.containsMatchIn(query) -> "历史状态"
            currentQuestion.containsMatchIn(query) -> "当前状态"
            context.isNotEmpty() -> "承接追问"
            else -> "当前消息"
        })
        if (context.isNotEmpty()) add("近期话题 · $context")
        if (excluded != null) add("仅本轮排除 · $excluded")
    }.joinToString("\n")
}
