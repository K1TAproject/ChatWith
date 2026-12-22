package com.k1taproject.chatwith

internal data class Citation(val message: Long, val quote: String)
internal val evidenceTypes = setOf("明确陈述", "实际经历", "主观判断", "假设", "不确定", "提问", "转述", "虚构")

private val fictional = Regex("梦见|梦到|梦里|剧本里|小说里|故事里的|开玩笑|说着玩")
private val hypothetical = Regex("如果|假如|要是|假设|万一|倘若")
private val unsure = Regex("不确定|记不清|可能|好像|似乎|听说|大概|没说过|从来没说|不代表|未确认|也许|呵呵")
private val asks = Regex("是不是|有没有|[吗么呢？?][。！!\\s]*$|你记得|还记得|什么|哪[个儿里种]|怎么|谁的")
private val other = Regex("(?:我(?:的)?|用户(?:的)?)(朋友|同桌|同事|室友|弟弟|妹妹|姐姐|哥哥|爸爸|妈妈|表姐|表弟)(?:很|也|特别|最|一直|在|从|会|喜欢|住|去了|不|说|是|[，。]|$)")
private val correction = Regex("(?:说的是|不对，是|打错了，是)(?:我|我的)?(弟弟|妹妹|姐姐|哥哥|朋友|同事|室友|我姐|我哥|姐|哥)")

private fun nature(source: String): String = when {
    fictional.containsMatchIn(source) -> "虚构"
    hypothetical.containsMatchIn(source) -> "假设"
    unsure.containsMatchIn(source) -> "不确定"
    asks.containsMatchIn(source.trim()) -> "提问"
    else -> "明确陈述"
}

// Numbering is local to the merged user turn. Archive citations use real message IDs.
internal fun Operation.evidence(rows: List<Message>, archive: Boolean, sent: Message?): List<Message> {
    if (!archive && bubble > 0) return listOfNotNull(sent)
    val eligible = if (archive) rows.filter { it.id in sources } else rows
    if (citations.isEmpty()) return eligible
    if (!archive && eligible.any { '\n' in it.text }) {
        val lines = eligible.flatMap { row -> row.text.lines().map { line -> row to line } }
        return citations.map { ref ->
            if (ref.message !in 1L..lines.size.toLong()) return emptyList()
            val (row, line) = lines[ref.message.toInt() - 1]
            if (ref.quote.isBlank() || ref.quote !in line) return emptyList()
            row
        }.distinctBy { it.id }
    }
    return citations.map { ref ->
        val row = if (archive) eligible.find { it.id == ref.message }
            else eligible.getOrNull((ref.message - 1).toInt())
        if (ref.message <= 0L || (!archive && ref.message > eligible.size) || row == null || ref.quote.isBlank() || !row.text.contains(ref.quote)) return emptyList()
        row
    }.distinctBy { it.id }
}

internal fun Operation.provenance(rows: List<Message>, kind: String, links: List<Long>): Proof {
    val texts = rows.filter { it.role == "user" }.map { it.text }
    val original = texts.joinToString("\n")
    val person = correction.find(original)?.groupValues?.get(1) ?: other.find(original)?.groupValues?.get(1)
    val owner = when {
        kind == "独立经历" -> "角色"
        person != null && (person in note.text || subject.contains(person)) -> person
        subject in setOf("我", "本人") -> "用户"
        subject.isNotBlank() -> subject
        else -> "用户"
    }
    val risk = texts.map { source ->
        // A declarative clause may precede a separate question. Never strip a hypothetical
        // antecedent or a later correction just because a shorter excerpt was supplied.
        val full = nature(source)
        val first = source.substringBefore('，').substringBefore('。').substringBefore('？').trim()
        if (full == "提问" && first.length >= 4 && first.length < source.length && source[first.length] in "，。" &&
            nature(first) == "明确陈述" && first.startsWith("我") &&
            (citations.any { it.quote == first } || normalized(note.text) == normalized(first))) "明确陈述"
        else full
    }.firstOrNull { it != "明确陈述" }
    val type = when {
        kind == "印象" -> "主观判断"
        kind == "独立经历" -> "实际经历"
        risk != null -> risk
        evidenceType in evidenceTypes && evidenceType != "明确陈述" -> evidenceType
        owner !in listOf("用户","我","本人") -> "转述"
        kind == "经历" -> "实际经历"
        else -> "明确陈述"
    }
    return Proof(owner, type, type in setOf("明确陈述", "实际经历", "转述"), links)
}

internal fun Operation.wrongOwner(rows: List<Message>, proof: Proof): Boolean {
    if (note.text.isEmpty()) return false
    val src = rows.filter { it.role == "user" }.joinToString("\n") { it.text }
    val who = correction.find(src) ?: other.find(src) ?: return false
    if (proof.subject !in listOf("用户","我","本人") && !note.text.startsWith("用户")) return false
    return who.groupValues[1] !in note.text && (who.value.contains("说的是") ||
        src.startsWith(who.value) || src.contains("打错了") || src.contains("不对，是"))
}

internal fun Memory.sameClaim(other: Memory): Boolean {
    if (normalized(text) != normalized(other.text) || incompatible(other)) return false
    if (kind != other.kind && !(kind in listOf("事实","偏好") && other.kind in listOf("事实","偏好"))) return false
    if (kind in listOf("经历","独立经历") && (date.isBlank() || other.date.isBlank()) &&
        sources.none { it in other.sources }) return false
    return true
}

private val like = Regex("(?:特别|非常|挺|很|比较)?(?:中意|喜爱|喜欢|爱好|偏爱|热爱)")
private val prefix = Regex("^(?:用户|本人|我)(?:本人)?")
private val companion = Regex("喜欢(?:跟|和|与)")
private val spaces = Regex("""[\s，,。.!！]+""")
private fun normalized(t: String): String = t.trim().lowercase().replace(prefix,"")
    .replace(like,"喜欢").replace(companion,"喜欢").replace("一起","")
    .replace("外出","出门").replace("拍照","摄影").replace(spaces,"")

// Only propose candidates. A high cosine alone never authorizes a merge.
internal fun MemoryBook.suspects(candidate: Memory, notes: List<Memory>): List<Long> {
    val words = terms(candidate.text).filter { it.length > 1 }
    val embedding = if (vectors?.state?.value?.ready == true && notes.any { it.active && !needsIndex(it) })
        vectors.embed(candidate.text) else null
    return notes.asSequence().filter { it.active && !it.deleted && !candidate.incompatible(it) }
        .mapNotNull { row ->
            val sim = if (embedding != null && !needsIndex(row)) row.vector?.let { similarity(embedding,it) } ?: 0f else 0f
            val overlap = words.count { it in row.text }
            if (sim >= .78f || (overlap >= 2 && overlap * 2 >= words.size)) row.id to (sim + overlap) else null
        }.sortedByDescending { it.second }.take(3).map { it.first }.toList()
}

// Recheck legacy automatic writes when their original evidence is in the current batch.
internal fun Memory.reviewRisk(rows: List<Message>): Proof? {
    if (locked || !active || proof != null || history.lastOrNull()?.op != "CREATE" || sources.isEmpty()) return null
    val quotes = rows.filter { it.id in sources && it.role == "user" }
    if (quotes.size != sources.size) return null
    val risk = quotes.map { nature(it.text) }.firstOrNull { it != "明确陈述" } ?: return null
    return Proof("用户",risk,false)
}

internal fun usedIds(raw: String, allowed: List<Memory>): Set<Long> {
    val array = strictObject(raw)?.optJSONArray("usedMemories") ?: return emptySet()
    val ids = buildSet<Long> {
        for (i in 0 until array.length()) {
            val id = array.opt(i) as? Number ?: continue
            if (id.toLong().toDouble()==id.toDouble()) add(id.toLong())
        }
    }
    return ids.intersect(allowed.map { it.id }.toSet())
}

internal fun Memory.referencedIn(reply: String, declared: Boolean): Boolean {
    if (text.length >= 3 && reply.contains(text)) return true
    val words = terms(text).filter { it.length > 1 }
    val hits = words.count { it in reply }
    return if (declared) hits >= 1 else hits >= 2 && hits * 2 >= words.size
}
