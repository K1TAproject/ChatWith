package com.k1taproject.chatwith

internal data class Signals(val similarity: Double, val phrases: Int, val topic: Int,
    val condition: Int, val strong: Boolean, val vectorRank: Int, val bridge: Boolean)

// Rank within the bounded union. Near-duplicates are suppressed only for this request.
internal fun chooseEvidence(ranked: List<Match>, signals: Map<Long, Signals>, words: Set<String>,
    limit: Int, several: Boolean, compare: Boolean, temporal: Boolean, ask: Boolean): List<Match> {
    val available = ranked.filter { it.skip == null && !it.note.pinned }.toMutableList()
    val first = available.firstOrNull() ?: return ranked
    val selected = mutableListOf<Match>()
    val rejected = mutableListOf<Match>()
    val covered = mutableSetOf<String>()
    val phrases = available.associate { it.note.id to terms(it.note.text).filter { t -> t.length > 1 }.toSet() }
    val overlap = available.associate { it.note.id to words.intersect(terms(it.note.text)) }
    val best = signals.getValue(first.note.id)
    fun Memory.linked(n: Memory) = id in n.proof?.related.orEmpty() || n.id in proof?.related.orEmpty() ||
        sources.any(n.sources::contains)
    fun newOwner(m: Memory) = m.actorHint()?.let { owner -> selected.none { it.note.actorHint() == owner } } == true
    fun gain(m: Match): Double {
        val n = m.note
        val novelty = (overlap.getValue(n.id) - covered).count { it.length > 1 }
        val complement = if (selected.any { it.note.linked(n) }) .55 else 0.0
        val shares = phrases.getValue(n.id).intersect(phrases.getValue(first.note.id)).isNotEmpty()
        return m.score + novelty * .3 + complement + (if (shares) .9 else 0.0) +
            (if (compare && newOwner(n)) 1.3 else 0.0) + if (signals.getValue(n.id).vectorRank in 0..1) .65 else 0.0
    }
    while (available.isNotEmpty()) {
        val next = if (selected.isEmpty() || !several) available.first() else available.maxBy(::gain)
        available.remove(next)
        val n = next.note
        val s = signals.getValue(n.id)
        val evidence = overlap.getValue(n.id) - covered
        val linked = selected.any { it.note.linked(n) }
        val shared = phrases.getValue(n.id).intersect(phrases.getValue(first.note.id)).isNotEmpty()
        val extra = evidence.any { it.length > 1 } || linked || s.condition > 0 || s.bridge ||
            compare && (newOwner(n) || s.phrases > 0)
        val ratio = next.score / first.score.coerceAtLeast(.01)
        val duplicate = selected.any {
            val other = it.note
            n.sameClaim(other) || (!n.incompatible(other) && n.kind == other.kind &&
                n.kind in setOf("事实", "偏好") && n.proof?.confirmed == other.proof?.confirmed &&
                equivalentPreference(n.text, other.text))
        }
        val reason = when {
            selected.isEmpty() -> null
            duplicate -> "同义重复，保留代表项"
            selected.size >= limit -> "按意图限量"
            !several && best.topic > 0 && s.topic < best.topic -> "指代对象不同"
            !several && best.condition > s.condition && !s.strong -> "场景不符"
            !several && !linked && best.similarity > s.similarity + .065 &&
                s.phrases <= best.phrases + 1 && !s.strong && s.topic <= best.topic -> "缺少互补证据"
            !several && best.topic > 0 && s.topic > 0 && best.similarity > s.similarity + .09 ->
                "近期话题已有更明确依据"
            !several && best.topic == 0 && !temporal && !s.strong &&
                (best.phrases >= 2 && best.similarity > s.similarity + .08 ||
                    s.vectorRank !in 0..1 && ratio < .60) -> "单项需求已覆盖"
            ask && best.topic == 0 && s.vectorRank in 0..1 && s.similarity >= .51 &&
                best.similarity - s.similarity <= .10 && best.phrases < 2 -> null
            !several && ratio < (if (s.strong || s.topic > 0) .20 else if (ask) .52 else .78) -> "与首选差距较大"
            several && selected.size >= 2 && !linked && !s.bridge && !(compare && extra) &&
                (!shared || !extra || ratio < .55 || s.similarity < .52 && s.phrases < 2) -> "未补充必要信息"
            several && !extra && !s.strong && ratio < .16 &&
                phrases.getValue(n.id).intersect(phrases.getValue(first.note.id)).isEmpty() -> "与首选差距较大"
            else -> null
        }
        if (reason != null) rejected.add(next.copy(skip = reason))
        else {
            covered.addAll(overlap.getValue(n.id))
            val why = listOfNotNull(if (linked) "关联" else null,
                if (compare && newOwner(n)) "补充主体" else null,
                if (s.topic > 0) "话题命中 ${s.topic}" else null,
                if (evidence.isNotEmpty()) "新增词项 " + evidence.take(5).joinToString("/") else null)
            selected.add(next.copy(reason = (why + next.reason).joinToString(" · ")))
        }
    }
    return ranked.filter { it.note.pinned && it.skip == null } + selected + rejected + ranked.filter { it.skip != null }
}
