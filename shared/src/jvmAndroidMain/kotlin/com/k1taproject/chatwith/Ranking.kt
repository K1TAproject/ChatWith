package com.k1taproject.chatwith

import kotlin.math.ln

private val tokens = Regex("""[\p{IsHan}]+|[a-z0-9]+(?:[./-][a-z0-9]+)*""")
private val common = "什么 怎么 哪里 以前 那个 之前 上次 记得 时候 的是 我的 还是 东西 今天 觉得 喜欢 一下 没有 哪个 哪里 有没 了吗 为什 是在 上回 一会 这里 那里 最后 的话 头一 后来 一个 一起".split(" ").toSet()
private val casual = Regex("""^(?:嗯+|哦+|哈+|早安|晚安|你好|早上好|下午好|晚上好|在吗|好吧|好的|换个话题|谢谢|再见)[啦呀啊吧呢哦嘛~～！!。，、？?\s]*$""")
private val specific = Regex("记得|上次|以前|当时|原来|还记|哪|谁|什么|怎么|几[点月号天]|为啥|来着|后来|多少|啥|吗|[?？]")
internal val comparison = Regex("区别|差别|不同|相比|对比|分别|各自|对照|一样吗")
internal val multiple = Regex("哪些|分别|还有什么|回顾|总结|所有|一共|对比|分别|还是|和.+都")
internal val questionPart = Regex("什么|怎么|哪|谁|啥|几|多[久少长远大重高]|[能要是有没有带去]不[能要是带去]|能否|是否|吗")
internal val joint = Regex(".{2,}(?:和|与|以及|还有|另外|及|跟|、).{2,}")
internal val transition = Regex("换个?话题|说回|不说.+了|另外问")
private val exclude = Regex("(?:不算|除了)([^，。？！、,?\\s]{2,12})(?:[，,]|以外|之外)")

internal fun needsTopic(input: String): Boolean {
    val s = input.trim()
    return s.length in 1..28 && !casual.matches(s) && !transition.containsMatchIn(s) &&
        (s.startsWith("那") || s.startsWith("这") || s.any { it in "他她它" } ||
            s.length <= 8 && (specific.containsMatchIn(s) || questionPart.containsMatchIn(s) || s.endsWith("呢")))
}
private val entities = Regex("""[,，、\s]+""")
private val timeWords = Regex("""周[一二三四五六日天末]|星期[一二三四五六日天]|昨天|前天|明天|[0-9]+月[0-9]+日|工作日|小时候|在家|陌生人|熟人""")

internal fun terms(text: String): Set<String> = buildSet {
    for (match in tokens.findAll(text.lowercase())) {
        val word = match.value
        if (word.first().code < 128) add(word)
        else {
            word.windowed(2).filterTo(this) { it !in common }
            for (c in word) if (c !in "我是的在了上有给跟和不这他她它个过也啊吗嘛你呀还那哪么什到着谁去来呢吧会能想就么都很") add(c.toString())
        }
    }
}

internal val pastQuestion = Regex("以前|当时|原来|过去|原先|曾经|最初|之前|一开始|当年|小时候")
internal val currentQuestion = Regex("现在|如今|目前|改成|最终|最近|后来|最新|还在|还会")
private val opinionQuestion = Regex("以为|理解|印象|怎么想|看法|觉得我|判断|误会")

internal data class Match(val note: Memory, val score: Double, val reason: String, val skip: String?)

// Compute only the postings needed by this query. Frequencies belong to this role's active snapshot.
private fun bm25(docs: List<String>, words: Set<String>, scale: Double, scores: DoubleArray, hits: IntArray) {
    val avg = docs.sumOf { it.length }.toDouble().coerceAtLeast(1.0) / docs.size
    val freq = IntArray(docs.size)
    for (word in words) {
        var df = 0
        for ((i, doc) in docs.withIndex()) {
            var at = doc.indexOf(word)
            var count = 0
            while (at >= 0) { count++; at = doc.indexOf(word, at + word.length) }
            freq[i] = count
            if (count > 0) df++
        }
        if (df == 0) continue
        val idf = ln((docs.size + 1.0) / (df + .5)) / ln(docs.size + 1.0)
        val weight = scale * idf * (if (word.length == 1) .45 else 1.0)
        for ((i, tf) in freq.withIndex()) if (tf > 0) {
            scores[i] += weight * 2.2 * tf / (tf + 1.2 * (.4 + .6 * docs[i].length / avg))
            if (word.length > 1 && scale == 1.0) hits[i]++
        }
    }
}

internal fun MemoryBook.rank(notes: List<Memory>, input: String, recent: String, vector: Boolean,
    direct: Boolean, stage: Boolean): List<Match> {
    if (notes.isEmpty()) return emptyList()
    val query = input.trim().lowercase()
    val quiet = !stage && (query.isBlank() || casual.matches(query))
    val omitted = if (stage) null else excludedTopic(query) ?: exclude.find(query)?.groupValues?.get(1)
    val context = if (!stage && omitted == null && needsTopic(query)) recent.takeLast(100) else ""
    val historical = !stage && pastQuestion.containsMatchIn(query)
    val temporal = historical || !stage && currentQuestion.containsMatchIn(query)
    val docs = notes.map { listOf(it.text, it.tags, it.people, it.date, it.proof?.subject.orEmpty(),
        it.proof?.topic.orEmpty(), it.proof?.condition.orEmpty(),
        if (!stage) it.priorRevision()?.before.orEmpty() else "").joinToString(" ").trim().lowercase() }
    val lex = DoubleArray(notes.size)
    val semantic = DoubleArray(notes.size)
    val hits = IntArray(notes.size)
    val exact = BooleanArray(notes.size)
    val focus = if (omitted == null) query else query.replace(omitted,"")
    val words = terms(focus.takeLast(if (stage) 1200 else 300))
    val embedding = if (vector && !quiet) vectors?.embed((context + " " + focus.takeLast(240)).trim()) else null
    if (!quiet) {
        bm25(docs, words, 1.0, lex, hits)
        if (context.isNotBlank()) bm25(docs, terms(context) - words, if (query.length <= 7) .95 else .46, lex, hits)
        for ((i, note) in notes.withIndex()) {
            exact[i] = (query.length >= 2 && docs[i].contains(query)) ||
                listOf(note.tags, note.people, note.date).any { field -> field.isNotBlank() &&
                    field.split(entities).any { it.length >= 2 && query.contains(it, true) } }
            if (exact[i]) lex[i] += 1.5
            if (embedding != null && !needsIndex(note)) note.vector?.let {
                semantic[i] = similarity(embedding, it).toDouble().takeIf { s -> s.isFinite() } ?: 0.0
            }
        }
    }
    fun top(values: DoubleArray) = values.indices.filter { values[it] > 0 }.sortedByDescending { values[it] }.take(20)
    val candidates = (top(lex) + top(semantic) + notes.indices.filter { notes[it].pinned }).distinct()
    val conditions = timeWords.findAll(query).map { it.value }.toSet()
    val peak = semantic.maxOrNull() ?: 0.0
    val now = System.currentTimeMillis()
    val parts = questionPart.findAll(query).take(3).count()
    val compare = !stage && (comparison.containsMatchIn(query) || Regex("我(?:和|与|跟)").containsMatchIn(query))
    val detailed = compare || multiple.containsMatchIn(query) || parts >= 2 || joint.containsMatchIn(query) ||
        questionPart.containsMatchIn(query) && query.contains(Regex("原因|影响|帮助|还得|怎么来|能直接|地点")) ||
        ('\n' in query && parts > 0)
    val ask = direct || specific.containsMatchIn(query) || parts > 0 || query.endsWith("呢")
    val personal = query.any { it in "我咱" } || temporal || context.isNotEmpty()
    val byMeaning = top(semantic)
    val alternatives = if (!stage && ask && (personal || detailed)) byMeaning.take(3) else emptyList()
    // One extra hop via a distinctive phrase from the best semantic match.
    // Scan only when a joint query has a credible anchor and an unfilled second need.
    val bridges = mutableSetOf<Int>()
    if (!stage && detailed && peak >= .53 && !quiet) {
        val seed = byMeaning.first()
        val phrases = terms(notes[seed].text).filter { it.length >= 2 && it !in words }.take(16)
        for (word in phrases) {
            val matches = docs.indices.asSequence().filter { word in docs[it] }.take(4).toList()
            if (matches.size in 2..3) bridges.addAll(matches.filter { it != seed && semantic[it] >= .36 })
        }
    }
    val review = !stage && pastQuestion.containsMatchIn(query) && opinionQuestion.containsMatchIn(query)
    val limit = when {
        stage || (direct && detailed) -> 5
        review -> 3
        detailed || '\n' in query -> 3
        ask -> 2
        else -> 1
    }
    val reason = when {
        stage -> "整理"; detailed -> "多项需求"; direct -> "明确回忆"; context.isNotBlank() -> "承接"; quiet -> "闲聊"; else -> "关联"
    }
    val support = mutableMapOf<Long, Signals>()
    val anchors = terms(context).filter { it.length > 1 && it !in words }
    val expanded = (candidates + bridges).distinct()
    val anchored = expanded.associateWith { i -> anchors.count { it in docs[i] } }
    val bestTopic = anchored.values.maxOrNull() ?: 0
    val peakGap = peak - (top(semantic).getOrNull(1)?.let { semantic[it] } ?: 0.0)
    val ranked = expanded.map { i ->
        val note = notes[i]
        val pinned = note.pinned && !stage
        val sim = semantic[i]
        val bm = lex[i]
        val age = (now - note.created).coerceAtLeast(0) / 86_400_000.0
        val match = conditions.count { it in docs[i] }
        // A rare bigram alone can swamp semantic evidence, especially on small snapshots.
        val lexicalWeight = when {
            !stage && sim > 0 && hits[i] == 0 -> .42
            notes.size < 40 && sim > 0 -> .48
            else -> 1.0
        }
        val meaning = (sim - .38).coerceAtLeast(0.0) * 5 + (sim - .55).coerceAtLeast(0.0) * 5
        val subject = note.actorHint()
        val unrelatedActor = compare && "我" in query && subject != null && subject != "用户" &&
            subject !in query && "用户" !in note.text && !note.text.startsWith("我和")
        val owner = when {
            subject == "用户" && compare && "我" in query -> .7
            subject.isNullOrBlank() || subject == "用户" -> 0.0
            query.contains(subject) -> .6
            query.startsWith("我") || "我的" in query -> -.4
            else -> 0.0
        }
        val topic = anchored.getValue(i)
        val strongest = sim == peak && sim >= .46 && ask && (personal || detailed || peakGap >= .035)
        val changed = note.priorRevision() != null
        val timing = if (changed && temporal && (bm > .2 || i in alternatives)) .65 else 0.0
        val relevance = bm * lexicalWeight + meaning + .32 * match + owner + topic.coerceAtMost(3) * 1.2 +
            timing + (if (strongest) .85 else 0.0) + (if (i in bridges) 1.05 else 0.0)
        val revision = if (review && note.kind == "印象" &&
            (note.history.any { it.before != null && it.before != it.after } ||
                note.proof?.related?.isNotEmpty() == true)) .9 else 0.0
        val score = relevance + revision + .025 * note.importance + .08 / (1 + age / 60) + if (pinned) 10000 else 0
        val weak = when {
            exact[i] -> false
            i in bridges -> false
            !stage && !personal && !direct && !detailed && hits[i] == 0 && sim < .61 &&
                (!ask || query.length < 9) -> true
            !stage && !personal && !direct && !detailed && hits[i] == 1 &&
                sim >= .01 && sim <= .50 && !ask -> true
            !stage && ask && query.length >= 8 && sim == peak && sim >= .52 -> false
            !stage && ask && i in byMeaning.take(2) && sim >= .51 && peak - sim < .065 &&
                (detailed || personal || query.length >= 9) -> false
            !stage && strongest && (peakGap >= .024 || hits[i] > 0 || temporal) -> false
            !stage && topic > 0 && (query.length <= 7 || sim >= .5) -> false
            !stage && detailed && sim >= .45 && (bm >= .1 || sim >= peak - .14) -> false
            i in alternatives && sim >= .51 && sim >= peak - .08 -> false
            timing > 0 && (hits[i] > 0 || sim >= .46) -> false
            !stage && ask && personal && sim >= .49 && sim == peak && (words.size >= 4 || context.isNotEmpty()) -> false
            sim == peak && sim >= .58 && ask -> false
            stage -> hits[i] == 0 && sim < .50 && bm < .68
            context.isNotBlank() && bm >= .35 -> false
            hits[i] > 0 -> bm < .30 && sim < .51 && !direct
            sim == 0.0 -> !stage
            else -> sim < (if (notes.size < 40 && ask) .51 else .60) && !(bm >= .42 && sim >= .47) && !(direct && sim >= .51)
        }
        val skip = when {
            omitted != null && omitted in note.text -> "本轮明确排除"
            pinned -> null
            quiet -> "无检索意图"
            unrelatedActor -> "不在比较对象内"
            !stage && conditions.isNotEmpty() && match == 0 &&
                (("工作日" in conditions && "周末" in note.text) ||
                    ("周末" in conditions && "工作日" in note.text)) -> "日期条件相反"
            !stage && !detailed && bestTopic > 0 && topic < bestTopic && !exact[i] && !strongest -> "非近期焦点"
            weak -> "关联不足"
            !stage && !direct && now - note.mentioned in 0..1_800_000L -> "近期已提及"
            else -> null
        }
        support[note.id] = Signals(sim, hits[i], topic, match, strongest || timing > 0 || exact[i],
            byMeaning.indexOf(i), i in bridges)
        val basis = when {
            i in bridges -> "关联事件"
            compare -> "多主体比较"
            revision > 0 -> "回顾印象修订"
            timing > 0 -> "状态沿革"
            strongest -> "语义首选"
            topic > 0 -> "近期话题"
            else -> reason
        }
        Match(note, score, "$basis · BM25 %.2f · 语义 %.2f · 条件 %d · 得分 %.2f".format(bm, sim, match, score), skip)
    }.sortedByDescending { it.score }
    if (stage) return ranked
    return chooseEvidence(ranked, support, words, limit, detailed || review, compare, temporal, ask)
}
