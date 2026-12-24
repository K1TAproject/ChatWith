package com.k1taproject.chatwith

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class ReliabilityTest {
    private fun user(text: String) = Message(id = 12, role = "user", text = text)
    private fun op(text: String, extra: String = "") = operations(
        """{"messages":["嗯"],"memories":[{"op":"CREATE","text":"$text"$extra}]}""", "").single()

    @Test fun questionsAndFictionAreNotEvidenceOfAbility() {
        val claim = op("用户会滑翔")
        for (source in listOf("我跟你说过我会滑翔吗？","如果我会滑翔就好了","我梦到自己会滑翔","小时候好像滑翔过，记不清了")) {
            assertFalse(claim.provenance(listOf(user(source)), "事实", emptyList()).confirmed)
        }
        assertTrue(claim.provenance(listOf(user("我会滑翔，练三年了")), "事实", emptyList()).confirmed)
        assertTrue(claim.provenance(listOf(user("我会滑翔，你呢？")), "事实", emptyList()).confirmed)
        assertFalse(claim.provenance(listOf(user("我会滑翔？")), "事实", emptyList()).confirmed)
    }

    @Test fun subjectAndMessageReference() {
        val claim = op("用户喜欢摄影", ""","evidence":[{"message":2,"quote":"摄影"}]""")
        val rows = listOf(user("我住在西安"), user("我喜欢摄影，啊不对，我说的是我弟弟").copy(id = 13))
        val selected = claim.evidence(rows, false, null)
        assertEquals(listOf(rows.last()), selected)
        assertTrue(claim.wrongOwner(selected, claim.provenance(selected, "偏好", emptyList())))
        assertTrue(claim.evidence(rows.reversed(), false, null).isEmpty())
        assertTrue(claim.evidence(rows.take(1), false, null).isEmpty())
    }

    @Test fun distinguishRepetitionFromNewEvents() {
        val a = Memory(text = "我喜欢摄影", sources = listOf(12))
        assertTrue(a.sameClaim(a.copy(text = "用户特别中意拍照", sources = listOf(17))))
        assertFalse(a.sameClaim(a.copy(text = "我不喜欢摄影")))
        assertFalse(a.sameClaim(a.copy(text = "我喜欢摄影和绘画")))
        assertFalse(a.sameClaim(a.copy(text = "我喜欢在家摄影")))
        val e = a.copy(text = "错过末班车", kind = "经历")
        assertFalse(e.sameClaim(e.copy(sources = listOf(17))))
        assertFalse(e.copy(date = "周三").sameClaim(e.copy(date = "周四")))
        val owner = Proof("朋友", "转述", true)
        assertFalse(a.copy(proof = owner).sameClaim(a.copy(proof = owner.copy(subject = "用户"))))
    }

    @Test fun oldRowsRemainReadableAndCanBeReviewed() {
        val old = Memory(text = "用户会滑翔", sources = listOf(12)).revised("即时记忆", op = "CREATE")
        val restored = Gson().fromJson(Gson().toJson(old), Memory::class.java)
        assertEquals(old, restored)
        val evidence = listOf(user("我跟你说过我会滑翔吗？"))
        assertFalse(restored.reviewRisk(evidence)!!.confirmed)
        assertNull(restored.copy(locked = true).reviewRisk(evidence))
        assertNull(restored.reviewRisk(emptyList()))
    }

    @Test fun deliveredTextAndDeclaredIds() {
        val n = Memory(id = 7, text = "豆包在外婆家")
        assertEquals(setOf(7L), usedIds("""{"usedMemories":[7,7,0,9,7.5,"7"]}""", listOf(n)))
        assertFalse(n.referencedIn("我想想", true))
        assertTrue(n.referencedIn("应该是豆包", true))
        assertTrue(n.referencedIn("小猫豆包在外婆家", false))
    }

    @Test fun keepTimePriceAndAddressIntact() {
        assertEquals(listOf("早上08:30:25", "票价1,299.50元", "看https://a.test/x?a=1&b=2", "好的！"),
            replyBubbles("早上08:30:25，票价1,299.50元。看https://a.test/x?a=1&b=2，好的！"))
    }

    @Test fun quotedClaimsAndCorrectionsRemainDistinct() {
        fun confirm(source: String, text: String) =
            op(text).provenance(listOf(user(source)), "事实", emptyList()).confirmed
        assertFalse(confirm("邻居报名了帆船课", "我报名了帆船课"))
        assertFalse(confirm("教练说我有空再学", "我有空再学"))
        assertFalse(confirm("本来想买表", "我买表"))
        assertFalse(confirm("比赛是周一，说错了是周二", "比赛是周一"))
        assertTrue(confirm("最近没什么时间练琴", "最近没什么时间练琴"))
        assertTrue(confirm("我喜欢编织，你呢？", "用户喜欢编织"))
        assertFalse(confirm("我去过南岛", "我去过南岛3次"))
        assertTrue(confirm("开玩笑的，我其实没报名", "我没报名"))
    }

    @Test fun discussionDoesNotStrengthenAnUnrelatedClaim() {
        val old = Memory(text = "用户精通滑雪", sources = listOf(1))
        assertFalse(op(old.text).supports(old, listOf(user("今天我刚看了滑雪比赛"))))
        assertFalse(op(old.text).supports(old, listOf(user("我精通滑雪").copy(id = 1))))
        assertTrue(op(old.text).supports(old, listOf(user("我精通滑雪"))))
    }

    @Test fun doNotDropConditionsOrRecoverManuallyReplacedText() {
        val item = Memory(text = "雨天只在室内训练").revised("记录")
        assertFalse(item.retainedBy(Memory(text = "在室内训练")))
        assertTrue(Memory(text = "我的爱好包括长跑").retainedBy(Memory(text = "我喜欢长跑")))
        assertTrue(item.retainedBy(Memory(text = "雨天只在室内训练，天气好去操场")))
        assertNull(item.copy(text = "人工改写").revised("编辑", item).priorRevision())
    }

    @Test fun preferenceTransitionRequiresTheSameScopeAndExplicitComparison() {
        val old = Memory(text = "我喜欢写作")
        val next = Memory(text = "我最近更偏爱登山")
        val said = listOf(user(next.text))
        assertTrue(old.preferenceChange(next, said))
        assertFalse(old.preferenceChange(next.copy(people = "朋友"), said))
        assertFalse(old.copy(text = "在家我喜欢写作").preferenceChange(next, said))
        assertFalse(old.preferenceChange(next, listOf(user("我喜欢登山"))))
    }

    @Test fun shortTopicAndExplicitSwitch() {
        assertTrue(needsTopic("后来在哪上班"))
        assertFalse(needsTopic("换个话题，他呢"))
        assertFalse(needsTopic("早安"))
    }
}
