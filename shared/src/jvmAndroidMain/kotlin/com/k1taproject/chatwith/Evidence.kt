package com.k1taproject.chatwith

internal data class Citation(val message: Long, val quote: String)
internal val evidenceTypes = setOf("明确陈述", "实际经历", "主观判断", "假设", "不确定", "提问", "转述", "虚构")

private val fictional = Regex("梦见|梦到|梦里|剧本|(?:小说|故事)(?:里|主角|中的)|开玩笑|说着玩|扮演")
private val hypothetical = Regex("如果|假如|要是|假设|万一|倘若|假使")
private val unsure = Regex("不确定|记不清|可能|好像|似乎|听说|大概|没说过|从来没说|不代表|未确认|也许|呵呵")
private val asks = Regex("是不是|有没有|[吗呢？?][。！!\\s]*$|你记得|还记得|(?<!没)什么|哪[个儿里种]|怎么|谁的|你猜")
private val retract = Regex("说反了|说错了|打错了|看错了|弄错了|不对[，, ]*是|纠正一下|更正|其实是|撤回|改到|改成|改为")
private val reported = Regex("(?:别人|有人|他|她|朋友|同事|家人|老师|教练|室友|邻居)(?:跟我|对我|给我|发消息|短信)?(?:说|写道|告诉我|发来)|[：:]\\s*[「“\"]")
private val thirdPerson = Regex("^(?:我(?:的)?)?(朋友|家人|同事|同学|同桌|室友|邻居|老师|教练|爸爸?|妈妈?|父亲|母亲|哥哥?|姐姐?|弟弟?|妹妹?|表[哥姐弟妹]|他|她)")
private val intention = Regex("打算|计划|希望|以后|准备|考虑|想要|想[去住买养开装]|等.+再")
private val denials = Regex("从不|未曾|从未|没有|没(?!什么)|不是|不会|不再|不喜欢|不爱|并非|讨厌|拒绝")
private val number = Regex("[0-9]+(?:[.:/-][0-9]+)*")
private val redirect = Regex("^(?:不是指|不是说|不是|别提)([^，,。？?]{1,16})[，,](?:我(?:指|说)|另|那|这|而是|是|换)")
private val unknownActor = Regex("^(?:有个人|某人|有人|不知道谁|不清楚是谁|不知是谁)")
private val dropTopic = Regex("^(?:别说|不说|先不提|不谈)([^，,。？?]{1,12}?)了[，,]")
internal fun excludedTopic(s: String) = (redirect.find(s.trim()) ?: dropTopic.find(s.trim()))?.groupValues?.get(1)
    ?.takeUnless { retract.containsMatchIn(s) }

// Older manual notes may have no proof. Use the leading actor only as a retrieval hint.
internal fun Memory.actorHint(): String? {
    proof?.subject?.takeIf { it.isNotBlank() && it != "未知" }?.let { return it }
    val body = if (text.startsWith("用户")) "我" + text.drop(2) else text
    return thirdPerson.find(body)?.groupValues?.get(1) ?: "用户".takeIf { body.startsWith("我") }
}

// Ignore connective words when comparing two renderings of the same statement.
// Keep numbers and polarities intact. A new clause must contribute its own evidence.
private val contentUnit = Regex("""[a-z0-9]+(?:[.:/-][0-9]+)*|[\p{IsHan}]""")
private fun units(s: String) = contentUnit.findAll(normalized(s))
    .map { it.value }.filterNot { it in "是了在的和与因而为于就也" }.toSet()

internal fun Operation.increment(old: Memory, evidence: List<Message>): Boolean {
    if (action != Action.UPDATE || old.proof?.confirmed == false || old.kind in listOf("印象","独立经历")) return false
    val before = units(old.text)
    val after = units(note.text)
    val added = after - before
    if (!after.containsAll(before) || added.isEmpty() || denials.containsMatchIn(old.text) != denials.containsMatchIn(note.text)) return false
    if (old.date.isNotEmpty() && note.date.isNotEmpty() && old.date != note.date ||
        old.people.isNotEmpty() && note.people.isNotEmpty() && old.people != note.people) return false
    val basis = evidence.filter { it.role == "user" && it.id !in old.sources }
    if (basis.isEmpty() || basis.any { nature(it.text) != "明确陈述" || reported.containsMatchIn(it.text) ||
            excludedTopic(it.text) != null }) return false
    if (delta.isNotBlank() && basis.none { delta in it.text }) return false
    val source = basis.joinToString(" ") { it.text }
    if (denials.containsMatchIn(source) && !denials.containsMatchIn(note.text)) return false
    if (intention.containsMatchIn(source) && !intention.containsMatchIn(note.text)) return false
    if (thirdPerson.find(source)?.groupValues?.get(1)?.let { it !in old.text } == true) return false
    val fresh = units(source)
    return fresh.containsAll(added) && ((fresh intersect before).size >= 2 ||
        delta.isNotBlank() && units(delta).containsAll(added))
}

// Keep the user's own words, never the rejected model paraphrase.
internal fun Operation.supplement(old: Memory, evidence: List<Message>): Memory? {
    if (action != Action.UPDATE || old.kind in listOf("独立经历","印象")) return null
    val row = evidence.singleOrNull { it.role == "user" && it.id !in old.sources } ?: return null
    val text = row.text.trim()
    val fresh = units(text) - units(old.text)
    if (text.length !in 3..500 || fresh.isEmpty() || excludedTopic(text) != null ||
        nature(text) in listOf("提问","虚构") || reported.containsMatchIn(text) ||
        (fresh intersect units(note.text)).size < 2 ||
        (units(text) intersect units(old.text)).size < 2 && (delta.isBlank() || delta !in text)) return null
    val part = copy(action = Action.CREATE, note = Memory(text = text), evidenceType = "")
    val proof = part.provenance(listOf(row), "事实", listOf(old.id))
    if (part.wrongOwner(listOf(row),proof) || proof.subject != (old.proof?.subject ?: "用户")) return null
    return part.note.copy(sources = listOf(row.id), proof = proof)
}
private val hedge = Regex("猜测|未确认|不确定|也许|可能|似乎|尚不清楚|不代表")
private val other = Regex("(?:我(?:的)?|用户(?:的)?)(朋友|同桌|同事|室友|弟弟|妹妹|姐姐|哥哥|爸爸|妈妈|表姐|表弟)(?:很|也|特别|最|一直|在|从|会|喜欢|住|去了|不|说|是|[，。]|$)")
private val correction = Regex("(?:说的是|不对，是|打错了，是)(?:我|我的)?(弟弟|妹妹|姐姐|哥哥|朋友|同事|室友|我姐|我哥|姐|哥)")

private fun nature(source: String): String = when {
    source.contains("开玩笑") && source.substringAfter("开玩笑").contains(Regex("其实|实际|真的|事实上")) -> "明确陈述"
    fictional.containsMatchIn(source) -> "虚构"
    hypothetical.containsMatchIn(source) -> "假设"
    unsure.containsMatchIn(source) || source.contains("才怪") || source.contains("不知道") -> "不确定"
    asks.containsMatchIn(source.trim()) -> "提问"
    else -> "明确陈述"
}

// A genuine citation proves a message exists. Also check whether it supports the proposed claim.
// Use asymmetric overlap so an unrelated detail in a long source cannot by itself confirm a fact.
private fun supported(claim: String, source: String): Boolean {
    fun wording(s: String) = normalized(s).replace(Regex("此前|只是|已经|确实|实际|其实"), "")
    val value = wording(claim)
    val basis = wording(source)
    if (value.isBlank()) return false
    if (value == basis) return true
    if (number.findAll(value).any { it.value !in number.findAll(basis).map { hit -> hit.value } }) return false
    if (denials.containsMatchIn(value) != denials.containsMatchIn(basis)) {
        val clauses = source.split('，', ',', '。', '；', ';')
        return clauses.size > 1 && clauses.any { supported(claim, it) }
    }
    if (value.replace("了", "") in basis.replace("了", "") && value.length >= 2) return true
    if (value in basis) return true
    val parts = terms(value)
    val matches = parts.filter { it in basis }
    return matches.any { it.length > 1 } && matches.size * 2 >= parts.size
}

internal fun Operation.explicitCorrection(rows: List<Message>) = rows.any {
    it.role == "user" && (retract.containsMatchIn(it.text) || denials.containsMatchIn(it.text) ||
        (it.text.contains("仅") || it.text.contains("只在")) && supported(note.text, it.text))
}

internal fun Operation.supports(old: Memory, evidence: List<Message>): Boolean =
    evidence.any { row ->
        row.id !in old.sources && (row.role == "user" || old.kind == "独立经历") &&
            nature(row.text) == "明确陈述" && !reported.containsMatchIn(row.text) &&
            (supported(old.text, row.text) || old.kind == "印象" &&
                terms(old.text).any { it.length > 1 && it in row.text })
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

internal fun Operation.provenance(rows: List<Message>, kind: String, links: List<Long>, previous: Memory? = null): Proof {
    val texts = rows.filter { it.role == "user" }.map { it.text.trim() }
    val original = texts.joinToString("\n")
    val parties = texts.flatMap { it.split('，', ',', '。', '；', ';') }
        .mapNotNull { thirdPerson.find(it.trim())?.groupValues?.get(1) }.distinct()
    val person = parties.singleOrNull { it in note.text } ?: correction.find(original)?.groupValues?.get(1) ?: other.find(original)?.groupValues?.get(1)
        ?: thirdPerson.find(original)?.groupValues?.get(1)
    val owner = when {
        kind == "独立经历" -> "角色"
        person != null && person in note.text -> person
        subject in setOf("未知", "不明", "待确认") -> "未知"
        subject.isNotBlank() && subject !in listOf("用户","我","本人","角色") &&
            (subject !in note.text || subject !in original && subject != previous?.proof?.subject) -> "未知"
        subject.isBlank() && previous?.proof != null && action != Action.CREATE -> previous.proof.subject
        person == null && unknownActor.containsMatchIn(original) -> "未知"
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
    val claim = note.text
    val valid = texts.any { source ->
        val third = thirdPerson.find(source)
        if (third != null && owner == "用户" && third.groupValues[1] !in claim &&
            !source.substringAfter(third.value).contains(Regex("[，,。；;]我"))) return@any false
        if (intention.containsMatchIn(source) && kind != "计划" && !intention.containsMatchIn(claim)) return@any false
        val lastCorrection = retract.findAll(source).lastOrNull()
        val basis = if (lastCorrection != null) source.substring(lastCorrection.range.last + 1) else source
        val clause = source.split('，', ',', '。', '；', ';').firstOrNull {
            if (owner == "用户") it.startsWith("我") && thirdPerson.find(it) == null else it.startsWith(owner)
        }
        if (lastCorrection == null && clause != null && parties.isNotEmpty() && clause != source)
            return@any supported(claim, clause)
        supported(claim, basis) || (lastCorrection != null && basis.length >= 2 &&
            terms(basis).any { it.length >= 2 && it in claim && it !in source.take(lastCorrection.range.first) } &&
            (supported(claim, source) || previous != null && supported(claim, previous.text + "，" + basis)))
    }
    val type = when {
        kind == "印象" -> "主观判断"
        kind == "独立经历" -> "实际经历"
        owner == "未知" -> "主体待核"
        risk != null -> risk
        hedge.containsMatchIn(claim) -> "不确定"
        owner == "用户" && reported.containsMatchIn(original) -> "转述待核"
        owner == "用户" && evidenceType == "转述" -> "转述待核"
        evidenceType in setOf("假设", "不确定", "提问", "虚构", "主观判断") -> evidenceType
        previous != null && action == Action.UPDATE && increment(previous,rows) -> previous.proof?.type ?: "明确陈述"
        claim.isNotBlank() && !valid && action != Action.MERGE -> "依据不足"
        evidenceType in evidenceTypes && evidenceType != "明确陈述" -> evidenceType
        kind == "计划" -> "计划"
        owner !in listOf("用户","我","本人") -> "转述"
        kind == "经历" -> "实际经历"
        else -> "明确陈述"
    }
    return Proof(owner, type, type in setOf("明确陈述", "实际经历", "转述", "计划"), links,
        topic = topic, condition = condition)
}

internal fun Operation.wrongOwner(rows: List<Message>, proof: Proof): Boolean {
    if (note.text.isEmpty()) return false
    val src = rows.filter { it.role == "user" }.joinToString("\n") { it.text }
    if (proof.subject == "用户" && src.split('，', ',', '。', '；', ';').any {
        it.startsWith("我") && thirdPerson.find(it) == null && supported(note.text, it)
    } && !retract.containsMatchIn(src) && !correction.containsMatchIn(src)) return false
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

private val like = Regex("(?:特别|非常|挺|很|比较)?(?:中意|喜爱|喜欢|爱好|偏爱|热爱|酷爱|钟爱)")
private val interest = Regex("^(?:喜欢(.+)|对(.+)有(?:浓厚)?兴趣|的爱好(?:是|包括)(.+))$")
internal fun equivalentPreference(a: String, b: String): Boolean {
    fun value(t: String) = interest.matchEntire(normalized(t))?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
    return value(a)?.let { it == value(b) } == true
}
private val prefix = Regex("^(?:用户|本人|我)(?:本人)?(?:明确(?:表示|说)自己|自述|表示|提到|说自己)?")
private val companion = Regex("喜欢(?:跟|和|与)")
private val spaces = Regex("""[\s，,。.!！]+""")
private fun normalized(t: String): String = t.trim().lowercase().replace(prefix,"")
    .replace(like,"喜欢").replace(companion,"喜欢").replace("一起","")
    .replace("外出","出门").replace("拍照","摄影").replace(spaces,"")

// Search discards common predicates. A comparative can still link two preferences
// when the speaker explicitly switches and the model proposes a state transition.
private val preference = Regex("^(?:现在|最近|如今|目前)?(?:只|更|最|改为|改成|开始|转而)?喜欢")
internal fun Memory.preferenceChange(next: Memory, evidence: List<Message>): Boolean {
    val current = preference.find(normalized(next.text)) ?: return false
    if (current.value == "喜欢" || !preference.containsMatchIn(normalized(text))) return false
    if (people != next.people || date != next.date || proof?.subject.orEmpty() != next.proof?.subject.orEmpty()) return false
    return evidence.any { it.role == "user" && normalized(it.text).startsWith(current.value) && supported(next.text, it.text) }
}

// A merge has to preserve each participant, including restrictions absent from the result.
// Ambiguous paraphrases can stay linked and be reconsidered in a later batch.
internal fun Memory.retainedBy(result: Memory): Boolean {
    fun comparable(text: String) = normalized(text).replace("拿", "取")
        .removePrefix("的").replace("喜欢包括", "喜欢")
    val before = comparable(text)
    val after = comparable(result.text)
    if (before.isBlank() || before !in after) return false
    if (people.isNotBlank() && result.people != people && people !in result.text) return false
    if (date.isNotBlank() && result.date != date && date !in result.text) return false
    return proof?.confirmed != false || result.proof?.confirmed != true
}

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
