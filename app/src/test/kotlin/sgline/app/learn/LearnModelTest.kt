package sgline.app.learn

import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-ui 資料層的定向單測：只驗「Starry rebuild 的 state + F-core 的 sources / chapterMembers /
 * remember() 怎麼變成畫面要用的模型」，不碰 Android 與資料層。
 * 夾具按 ai/src/main/assets/starry/PROTOCOL.md §5 與 app/.../knowledge/CONTRACT.md 手寫。
 */
class LearnModelTest {

    private val tsOld = 1_763_000_000_000L
    private val tsNew = 1_763_100_000_000L
    private val tsAsked = 1_763_200_000_000L

    private fun arr(vararg items: Any?): JSONArray = JSONArray().apply { items.forEach { put(it) } }

    private fun rel(id: String, to: String, rel: String, why: String = "理由") =
        JSONObject().put("id", id).put("to", to).put("rel", rel).put("why", why).put("by", "ai")

    private fun spot(id: String, raw: String, nature: String, ts: Long?, cond: Any? = null) = JSONObject()
        .put("id", id).put("raw", raw).put("nature", nature).put("by", "ai").put("ev", "me")
        .put("cond", cond ?: JSONObject.NULL).put("ts", ts ?: JSONObject.NULL)

    private fun claim(id: String, by: String, text: String, status: String = "live", vararg src: String) = JSONObject()
        .put("id", id).put("by", by).put("text", text).put("src", arr(*src))
        .put("fact", by != "ai").put("status", status).put("replacedBy", JSONObject.NULL)

    private fun node(id: String, kind: String, name: String) = JSONObject()
        .put("id", id).put("kind", kind).put("name", name).put("names", arr(name)).put("by", "article")
        .put("src", JSONArray()).put("claims", JSONArray()).put("rels", JSONArray())
        .put("needs", JSONArray()).put("spots", JSONArray()).put("level", 0).put("wrong", false).put("stale", false)

    private fun source(id: String, vararg pairs: Pair<String, Any>) = JSONObject().apply {
        put("id", id)
        for ((k, v) in pairs) put(k, v)
    }

    private fun state(): JSONObject {
        val graph = JSONObject()
        graph.put(
            "c-cont",
            node("c-cont", "concept", "每項連續")
                .put("def", "每一項在區間 I 上連續")
                .put("level", 4),
        )
        graph.put(
            "c-pt",
            node("c-pt", "concept", "逐點收斂")
                .put("def", "每個 x 處的數列極限")
                .put("level", 4),
        )
        graph.put(
            "c-uni",
            node("c-uni", "concept", "一致收斂")
                .put("def", "逐點收斂且 N 與 x 無關")
                .put("level", 3).put("wrong", true)
                .put("needs", arr("c-pt"))
                .put("rels", arr(rel("pc14", "c-pt", "def", "定義裡用到逐點收斂")))
                .put("spots", arr(spot("s1", "raw-def1", "def", tsOld), spot("s2", "raw-def2", "def", tsNew)))
                .put("src", arr("art-pp")),
        )
        graph.put(
            "p-int",
            node("p-int", "proposition", "逐項積分定理")
                .put("concl", "可逐項積分")
                .put("level", 3).put("wrong", true)
                .put(
                    "conds",
                    arr(
                        JSONObject().put("text", "每項連續").put("of", "c-cont").put("level", 4).put("wrong", false),
                        JSONObject().put("text", "一致收斂").put("of", "c-uni").put("level", 3).put("wrong", true),
                        JSONObject().put("text", "在閉區間上").put("of", JSONObject.NULL).put("level", 0).put("wrong", false),
                    ),
                )
                .put("needs", arr("c-cont", "c-old"))
                .put(
                    "claims",
                    arr(
                        claim("pad7", "article", "每項連續且一致收斂，則積分與求和可交換", "live", "art-int"),
                        claim("pad8", "ai", "每項連續即可逐項積分", "void", "talk-ai1"),
                        claim("pc1", "ai", "還需要一致收斂：每項連續且一致收斂才可逐項積分", "live", "art-int"),
                        claim("pc2", "me", "我自己的說法：兩個條件都要", "live", "art-int"),
                    ),
                )
                .put(
                    "spots",
                    arr(
                        spot("pad10", "raw-wrong", "wrong", tsOld, cond = 1),
                        spot("pad11", "raw-asked", "asked", tsAsked),
                        spot("pad12", "raw-right", "right", tsNew),
                    ),
                )
                .put(
                    "rels",
                    arr(rel("pad5", "c-uni", "cond", "條件之一"), rel("pad6", "c-cont", "cond", "條件之一")),
                )
                .put("src", arr("art-int")),
        )
        graph.put(
            "p-ws",
            node("p-ws", "proposition", "Weierstrass 判別法")
                .put("concl", "一致收斂")
                .put("level", 4)
                .put("conds", arr(JSONObject().put("text", "|uₙ(x)| ≤ Mₙ").put("of", JSONObject.NULL).put("level", 0).put("wrong", false)))
                .put("rels", arr(rel("pc6", "c-uni", "proof", "證明一致收斂"))),
        )
        graph.put(
            "p-dini",
            node("p-dini", "proposition", "Dini 定理")
                .put("concl", "一致收斂")
                .put("level", 0)
                .put("conds", arr(JSONObject().put("text", "閉區間").put("of", JSONObject.NULL).put("level", 0).put("wrong", false))),
        )
        graph.put(
            "n-ch1",
            node("n-ch1", "chapter", "第十二章 函數項級數")
                .put("course", "數學分析").put("order", 12),
        )
        graph.put(
            "n-ch2",
            node("n-ch2", "chapter", "第十一章 數項級數")
                .put("course", "數學分析").put("order", 11),
        )
        graph.put(
            "q-loose",
            node("q-loose", "question", "一致收斂和逐點收斂差在哪")
                .put("ask", "一致收斂和逐點收斂差在哪？").put("plain", "N 是否與 x 無關")
                .put("stuck", "忘了檢查一致收斂").put("solved", false)
                .put("rels", arr(rel("r-q", "c-loose", "def", "問到這個概念"))),
        )
        graph.put("c-loose", node("c-loose", "concept", "逐項運算").put("def", "逐項微分與積分"))
        graph.put("c-orphan", node("c-orphan", "method", "放縮").put("when", "要證一致收斂").put("how", "找收斂的正項級數控制"))

        // F-core 契約的形狀：章節 id → 主題 id 陣列
        val chapterMembers = JSONObject()
            .put("n-ch2", arr("c-cont", "c-uni", "c-pt"))
            .put("n-ch1", arr("p-int", "p-ws", "p-dini"))

        val sources = JSONObject()
            .put("art-pp", source("art-pp", "kind" to "article", "by" to "article", "side" to "front", "sample" to true, "file" to "calculus/ch12.md", "text" to "每項連續且一致收斂則和函數連續"))
            .put("art-int", source("art-int", "kind" to "article", "by" to "article", "side" to "front", "sample" to true, "file" to "calculus/ch12.md", "text" to "逐項積分定理：每項連續且一致收斂，則可逐項積分。"))
            .put("talk-ai1", source("talk-ai1", "kind" to "talk", "by" to "ai", "side" to "front", "sample" to true, "text" to "AI 答：一致收斂比逐點收斂強"))
            .put("raw-def1", source("raw-def1", "kind" to "page", "by" to "me", "side" to "front", "book" to "函數列的一致收斂", "number" to 2, "itemId" to "L1000001", "text" to "任意 ε > 0，存在 N", "at" to tsOld))
            .put("raw-def2", source("raw-def2", "kind" to "page", "by" to "me", "side" to "front", "book" to "函數列的一致收斂", "number" to 2, "itemId" to "L1000002", "text" to "對所有 x ∈ D：|fₙ(x) − f(x)| < ε", "at" to tsNew))
            .put("raw-wrong", source("raw-wrong", "kind" to "page", "by" to "me", "side" to "front", "book" to "習題", "number" to 5, "itemId" to "L1000017", "text" to "∫ Σ fₙ = Σ ∫ fₙ\n沒檢查就交換", "at" to tsOld))
            .put("raw-asked", source("raw-asked", "kind" to "page", "by" to "me", "side" to "front", "book" to "函數列的一致收斂", "number" to 21, "itemId" to "L1000099", "text" to "fₙ(x) → f(x)\nN 可以隨 x 變", "at" to tsAsked))
            .put("raw-right", source("raw-right", "kind" to "page", "by" to "me", "side" to "front", "book" to "習題", "number" to 6, "itemId" to "L1000020", "text" to "|uₙ(x)| ≤ 1/n²\n⇒ 一致收斂", "at" to tsNew))
            .put("raw-plain", source("raw-plain", "kind" to "page", "by" to "me", "side" to "front", "book" to "習題", "number" to 9, "itemId" to "L1000030", "at" to tsOld))

        return JSONObject()
            .put("version", 1)
            .put("graph", graph)
            .put("bad", 0)
            .put("problems", JSONArray())
            .put("alias", JSONObject().put("c-old", "c-uni"))
            .put("splits", JSONObject())
            .put("sources", sources)
            .put("chapterMembers", chapterMembers)
    }

    private fun remember(): JSONArray = arr(
        JSONObject()
            .put("id", "memory:p-int")
            .put("node", "p-int")
            .put("name", "逐項積分定理")
            .put("kind", "proposition")
            .put("text", "交換積分和求和時，沒檢查一致收斂")
            .put("claims", arr(claim("pad7", "article", "每項連續且一致收斂，則積分與求和可交換", "live", "art-int")))
            .put("evidence", arr(spot("pad10", "raw-wrong", "wrong", tsOld, cond = 1), spot("pad11", "raw-asked", "asked", tsAsked)))
            .put("needs", arr("c-cont", "c-uni")),
        JSONObject()
            .put("id", "memory:c-uni")
            .put("node", "c-uni")
            .put("name", "一致收斂")
            .put("kind", "concept")
            .put("text", "同一個 N 對所有 x 都夠用")
            .put("claims", JSONArray())
            .put("evidence", arr(spot("s2", "raw-def2", "def", tsNew)))
            .put("needs", arr("c-pt")),
    )

    @Test
    fun parseReadsGraphSourcesAliasAndChapterMembers() {
        val s = LearnModel.parse(state())
        assertEquals(11, s.nodes.size)
        assertEquals("逐項積分定理", s.node("p-int")?.name)
        assertEquals("c-uni", s.resolve("c-old"))
        assertEquals("一致收斂", s.node("c-old")?.name)
        val raw = s.raw("raw-wrong")
        assertNotNull(raw)
        assertEquals("習題", raw?.book)
        assertEquals(5, raw?.number)
        assertEquals("L1000017", raw?.item)
        assertEquals("沒檢查就交換", raw?.text?.lines()?.get(1))
        assertEquals(true, s.raw("art-int")?.sample)
        assertEquals("calculus/ch12.md", s.raw("art-int")?.file)
        assertEquals(listOf("n-ch2"), s.chaptersOf("c-uni"))
    }

    @Test
    fun chapterIdsAcceptMembersMapRelsAndNodeField() {
        val s = LearnModel.parse(state())
        assertEquals(listOf("n-ch2"), LearnModel.chapterIds(s.nodes.getValue("c-uni"), s))
        assertEquals(listOf("n-ch1"), LearnModel.chapterIds(s.nodes.getValue("p-int"), s))
        assertTrue(LearnModel.chapterIds(s.nodes.getValue("q-loose"), s).isEmpty())

        // 章節用 rel 指向主題，或主題自報 chapters，都算數。
        val viaRel = state()
        viaRel.getJSONObject("graph").getJSONObject("n-ch1")
            .put("rels", arr(rel("r1", "c-uni", "def", "屬於第十二章")))
        viaRel.getJSONObject("chapterMembers").put("n-ch2", arr("c-cont", "c-pt"))
        val s2 = LearnModel.parse(viaRel)
        assertTrue("n-ch1" in LearnModel.chapterIds(s2.nodes.getValue("c-uni"), s2))

        val viaField = state()
        viaField.getJSONObject("chapterMembers").put("n-ch1", arr("p-ws", "p-dini"))
        viaField.getJSONObject("graph").getJSONObject("p-int").put("chapters", arr("n-ch1"))
        val s3 = LearnModel.parse(viaField)
        assertEquals(listOf("n-ch1"), LearnModel.chapterIds(s3.nodes.getValue("p-int"), s3))

        // 反過來寫的「主題 id → 章節 id 陣列」也認
        val inverse = state()
        inverse.put("chapterMembers", JSONObject().put("c-uni", arr("n-ch2")))
        val s4 = LearnModel.parse(inverse)
        assertEquals(listOf("n-ch2"), LearnModel.chapterIds(s4.nodes.getValue("c-uni"), s4))
    }

    @Test
    fun chapterMembersForwardShapeMatchesFcoreContract() {
        val graph = JSONObject()
        graph.put("n-ch", node("n-ch", "chapter", "第十二章 函數項級數").put("course", "數學分析").put("order", 12))
        graph.put("c-uni", node("c-uni", "concept", "一致收斂").put("def", "定義"))
        graph.put("p-int", node("p-int", "proposition", "逐項積分定理").put("concl", "可逐項積分").put("conds", arr()))
        graph.put("n-q", node("n-q", "question", "差在哪").put("ask", "差在哪？"))
        val st = JSONObject().put("graph", graph)
            .put("chapterMembers", JSONObject().put("n-ch", arr("c-uni", "p-int")))
        val s = LearnModel.parse(st)
        assertEquals(listOf("n-ch"), s.chaptersOf("p-int"))
        assertEquals(listOf("n-ch"), LearnModel.chapterIds(s.nodes.getValue("p-int"), s))
        val catalog = LearnModel.catalog(s)
        assertEquals(listOf("數學分析", "沒有章節"), catalog.courses.map { it.name })
        assertEquals("n-ch", catalog.courses[0].chapters.single().id)
        assertEquals(listOf("c-uni", "p-int"), catalog.courses[0].chapters.single().cells.map { it.id })
        // 沒列進 chapterMembers 的問題留散頁
        assertEquals(listOf("n-q"), catalog.courses[1].rows.single().cells.map { it.id })

        // 章節節點還沒進 graph 時，正向鍵仍當章節 id（不會誤判成主題）
        val s2 = LearnModel.parse(JSONObject().put("graph", graph).put("chapterMembers", JSONObject().put("n-ghost", arr("p-int"))))
        assertEquals(listOf("n-ghost"), s2.chaptersOf("p-int"))
    }

    @Test
    fun catalogSortsChaptersCountsSeenAndKeepsLooseRows() {
        val s = LearnModel.parse(state())
        val catalog = LearnModel.catalog(s)
        assertEquals(listOf("數學分析", "沒有章節"), catalog.courses.map { it.name })
        val course = catalog.courses.first()
        assertEquals(listOf("第十一章 數項級數", "第十二章 函數項級數"), course.chapters.map { it.name })
        val ch2 = course.chapters[0]
        assertEquals(setOf("c-cont", "c-pt", "c-uni"), ch2.cells.map { it.id }.toSet())
        // 概念排在命題前面
        assertEquals("concept", ch2.cells.first().kind)
        val ch1 = course.chapters[1]
        assertEquals(setOf("p-int", "p-ws", "p-dini"), ch1.cells.map { it.id }.toSet())
        assertEquals(6, course.total)
        // c-cont(4) c-pt(4) c-uni(3) p-int(3) p-ws(4) 碰過 5 格，p-dini 0
        assertEquals(5, course.seen)

        val loose = catalog.courses[1]
        assertEquals(2, loose.rows.size)
        assertEquals("一致收斂和逐點收斂差在哪", loose.rows[0].title)
        assertEquals(setOf("q-loose", "c-loose"), loose.rows[0].cells.map { it.id }.toSet())
        assertEquals("沒有章節", loose.rows[1].title)
        assertEquals(listOf("c-orphan"), loose.rows[1].cells.map { it.id })
    }

    @Test
    fun looseQuestionsEachGetTheirOwnRow() {
        val graph = JSONObject()
        graph.put("q1", node("q1", "question", "問題一").put("ask", "問題一").put("rels", arr(rel("r1", "c-shared", "def", "問到"))))
        graph.put("q2", node("q2", "question", "問題二").put("ask", "問題二").put("rels", arr(rel("r2", "c-shared", "def", "問到"))))
        graph.put("c-shared", node("c-shared", "concept", "共用概念").put("def", "定義"))
        val s = LearnModel.parse(JSONObject().put("graph", graph))
        val course = LearnModel.catalog(s).courses.single()
        assertEquals("沒有章節", course.name)
        assertEquals(listOf("問題一", "問題二"), course.rows.map { it.title })
        assertEquals(listOf("c-shared", "q1"), course.rows[0].cells.map { it.id })
        assertEquals(listOf("q2"), course.rows[1].cells.map { it.id })
    }

    @Test
    fun propositionCardShowsPerConditionStatusAndConclusion() {
        val s = LearnModel.parse(state())
        val card = LearnModel.card(s.nodes.getValue("p-int"), s)
        assertEquals("逐項積分定理", card.name)
        assertEquals("命題，要同時滿足", card.kind)
        assertEquals(3, card.rows.size)
        assertEquals("每項連續", card.rows[0].text)
        assertEquals("獨立做對", card.rows[0].label)
        assertFalse(card.rows[0].warn)
        assertEquals("一致收斂", card.rows[1].text)
        assertEquals("做錯過，還沒做對", card.rows[1].label)
        assertTrue(card.rows[1].warn)
        assertEquals("在閉區間上", card.rows[2].text)
        assertEquals("看題目", card.rows[2].label)
        assertEquals("那麼：可逐項積分", card.then)
        assertEquals("", card.ways)
    }

    @Test
    fun dependenciesMarkNeedsConditionsAndRels() {
        val s = LearnModel.parse(state())
        val deps = LearnModel.dependencies(s.nodes.getValue("p-int"), s)
        // c-old 經 alias 指回 c-uni；c-cont 同時來自 needs、條件與 rel
        assertEquals(setOf("c-cont", "c-uni"), deps)
        val concept = LearnModel.dependencies(s.nodes.getValue("c-uni"), s)
        assertEquals(setOf("c-pt"), concept)
    }

    @Test
    fun conceptCardListsWhatItNeedsAndWhichTheoremsYieldIt() {
        val s = LearnModel.parse(state())
        val card = LearnModel.card(s.nodes.getValue("c-uni"), s)
        assertEquals("概念", card.kind)
        assertEquals(1, card.rows.size)
        assertEquals("先要逐點收斂", card.rows[0].text)
        assertEquals("獨立做對", card.rows[0].label)
        assertEquals("意思是：逐點收斂且 N 與 x 無關", card.then)
        // rel(proof)、conds[].of、以及結論文字相同（Dini 定理）都算「能得到它的定理」
        assertTrue(card.ways.startsWith("能得到它的定理："))
        assertTrue(card.ways.contains("Weierstrass 判別法"))
        assertTrue(card.ways.contains("逐項積分定理"))
        assertTrue(card.ways.contains("Dini 定理"))
    }

    @Test
    fun methodAndQuestionCardsUseTheirOwnFields() {
        val s = LearnModel.parse(state())
        val method = LearnModel.card(s.nodes.getValue("c-orphan"), s)
        assertEquals("方法", method.kind)
        assertEquals(listOf("什麼情況用：要證一致收斂", "怎麼做：找收斂的正項級數控制"), method.rows.map { it.text })
        val question = LearnModel.card(s.nodes.getValue("q-loose"), s)
        assertEquals("問題", question.kind)
        assertEquals("還沒解決", question.then)
        assertEquals("真正想問的：一致收斂和逐點收斂差在哪？", question.rows[0].text)
    }

    @Test
    fun topicGroupsSplitClaimsAndSpotsAndDropVoidClaims() {
        val s = LearnModel.parse(state())
        val groups = LearnModel.topicGroups(s.nodes.getValue("p-int"), s)
        assertEquals(listOf("定義", "懂的說法", "做錯過", "做對、寫過", "問過的"), groups.map { it.title })

        val def = groups[0]
        assertEquals(1, def.cards.size)
        assertEquals("每項連續且一致收斂，則積分與求和可交換", def.cards[0].lines.joinToString(" "))
        assertTrue(def.cards[0].from.startsWith("範例 calculus/ch12.md"))
        assertNull("範例沒有本機落點", def.cards[0].jump)
        assertFalse(def.cards[0].ai)

        val talk = groups[1]
        assertEquals(2, talk.cards.size)
        assertTrue(talk.cards[0].ai)
        assertTrue(talk.cards[0].from.startsWith("AI 說的（不算事實）"))
        assertFalse(talk.cards[1].ai)
        assertEquals("你寫的說法", talk.cards[1].from.substringBefore("，"))
        assertFalse("作廢的說法不再出現", groups.flatMap { it.cards }.any { c -> c.lines.any { it.contains("每項連續即可逐項積分") } })

        val wrong = groups[2]
        assertTrue(wrong.twoCols)
        val wrongCard = wrong.cards.single()
        assertTrue(wrongCard.red)
        assertEquals(listOf("∫ Σ fₙ = Σ ∫ fₙ", "沒檢查就交換"), wrongCard.lines)
        assertTrue(wrongCard.from.contains("習題"))
        assertTrue(wrongCard.from.contains("第 5 頁"))
        assertEquals(Jump("習題", 5, "L1000017"), wrongCard.jump)

        val done = groups[3]
        assertEquals("做對", done.cards.single().note)
        assertFalse(done.cards.single().red)
        assertTrue(done.cards.single().from.contains("第 6 頁"))

        val asked = groups[4]
        assertEquals(listOf("fₙ(x) → f(x)", "N 可以隨 x 變"), asked.cards.single().lines)
        assertEquals(Jump("函數列的一致收斂", 21, "L1000099"), asked.cards.single().jump)
    }

    @Test
    fun definitionSpotsStackAndKeepTheNewest() {
        val s = LearnModel.parse(state())
        val groups = LearnModel.topicGroups(s.nodes.getValue("c-uni"), s)
        val def = groups.first()
        assertEquals("定義", def.title)
        val card = def.cards.single()
        assertEquals(3, card.stack)
        assertEquals("寫過 3 次，顯示最新的", card.note)
        assertEquals(listOf("對所有 x ∈ D：|fₙ(x) − f(x)| < ε"), card.lines)
        assertEquals(Jump("函數列的一致收斂", 2, "L1000002"), card.jump)
    }

    @Test
    fun questionNodeShowsItsQuestionInAskedGroup() {
        val s = LearnModel.parse(state())
        val groups = LearnModel.topicGroups(s.nodes.getValue("q-loose"), s)
        val asked = groups.single { it.title == "問過的" }
        val card = asked.cards.first()
        assertEquals(listOf("一致收斂和逐點收斂差在哪？", "N 是否與 x 無關"), card.lines)
        assertTrue(card.from.contains("還沒解決"))
    }

    @Test
    fun rememberRowsBecomeMemoryItemsWithSourceTextAndJump() {
        val s = LearnModel.parse(state())
        val items = LearnModel.memoryItems(remember(), s)
        assertEquals(2, items.size)
        val first = items[0]
        assertEquals("memory:p-int", first.id)
        assertEquals("p-int", first.node)
        assertEquals("逐項積分定理", first.name)
        assertEquals("交換積分和求和時，沒檢查一致收斂", first.what)
        assertTrue("有做錯證據就畫紅圈", first.wrong)
        // 最新一筆證據（asked，tsAsked）決定左邊的原筆跡與出處
        assertEquals(listOf("fₙ(x) → f(x)", "N 可以隨 x 變"), first.lines)
        assertTrue(first.from.contains("函數列的一致收斂"))
        assertTrue(first.from.contains("第 21 頁"))
        assertEquals(Jump("函數列的一致收斂", 21, "L1000099"), first.jump)

        val second = items[1]
        assertEquals("memory:c-uni", second.id)
        assertEquals("同一個 N 對所有 x 都夠用", second.what)
        assertFalse(second.wrong)
        assertEquals(listOf("對所有 x ∈ D：|fₙ(x) − f(x)| < ε"), second.lines)
        assertTrue(second.from.contains("第 2 頁"))
    }

    @Test
    fun memoryLabelsFollowTheNotebookTitleWithoutChangingJumpIds() {
        val snapshot = state()
        val source = snapshot.getJSONObject("sources").getJSONObject("raw-asked")
        source.put("book", "notebook-id")
        for ((title, label) in listOf("" to "未命名", "練習本" to "練習本")) {
            source.put("bookTitle", title)
            val state = LearnModel.parse(snapshot)
            val item = LearnModel.memoryItems(remember(), state).first()
            assertTrue(item.from.startsWith("$label，第 21 頁"))
            assertFalse(item.from.contains("notebook-id"))
            assertEquals(Jump("notebook-id", 21, "L1000099"), item.jump)
        }
    }

    @Test
    fun flatRememberShapeStillWorks() {
        val s = LearnModel.parse(state())
        val flat = arr(
            JSONObject()
                .put("id", "mem-1")
                .put("node", "p-int")
                .put("text", "把條件收斂寫成絕對收斂")
                .put("nature", "wrong")
                .put("raw", "raw-wrong")
                .put("at", tsOld),
        )
        val items = LearnModel.memoryItems(flat, s)
        val item = items.single()
        assertEquals("mem-1", item.id)
        assertEquals("把條件收斂寫成絕對收斂", item.what)
        assertTrue(item.wrong)
        assertTrue(item.from.contains("習題"))
        assertEquals(Jump("習題", 5, "L1000017"), item.jump)
        assertEquals(listOf("∫ Σ fₙ = Σ ∫ fₙ", "沒檢查就交換"), item.lines)
    }

    @Test
    fun rememberRowWithoutSourceTextFallsBackToNameAndNature() {
        val s = LearnModel.parse(state())
        val rows = arr(
            JSONObject()
                .put("id", "memory:p-ws")
                .put("node", "p-ws")
                .put("name", "Weierstrass 判別法")
                .put("kind", "proposition")
                .put("text", "【命題】Weierstrass 判別法：|uₙ(x)| ≤ Mₙ（沒碰過） ⊢ 一致收斂")
                .put("claims", JSONArray())
                .put("needs", JSONArray())
                .put("evidence", arr(spot("s9", "raw-plain", "wrong", tsOld, cond = 0))),
        )
        val item = LearnModel.memoryItems(rows, s).single()
        assertEquals("memory:p-ws", item.id)
        assertEquals("【命題】Weierstrass 判別法：|uₙ(x)| ≤ Mₙ（沒碰過） ⊢ 一致收斂", item.what)
        assertEquals(listOf("Weierstrass 判別法", "做錯：|uₙ(x)| ≤ Mₙ"), item.lines)
        assertTrue(item.wrong)
        assertEquals(Jump("習題", 9, "L1000030"), item.jump)
    }

    @Test
    fun memoryItemsToleratesMissingOrEmptyInput() {
        val s = LearnModel.parse(JSONObject())
        assertTrue(LearnModel.memoryItems(null, s).isEmpty())
        assertTrue(LearnModel.memoryItems(JSONArray(), s).isEmpty())
        assertTrue(LearnModel.catalog(s).courses.isEmpty())
    }

    @Test
    fun screenNamesMapToViews() {
        assertEquals(LearnView.COURSES, LearnModel.screenOf("courses"))
        assertEquals(LearnView.TOPIC, LearnModel.screenOf("topic"))
        assertEquals(LearnView.MEMORY, LearnModel.screenOf("memory"))
        assertEquals(LearnView.COURSES, LearnModel.screenOf(""))
        assertEquals(LearnView.COURSES, LearnModel.screenOf("nope"))
    }

    @Test
    fun dateFormatsMonthAndDayInGivenZone() {
        // 2026-11-28 12:00 Asia/Taipei
        val ts = 1_795_838_400_000L
        val zone = ZoneId.of("Asia/Taipei")
        assertEquals("11/28", LearnModel.date(ts, zone))
        assertNull(LearnModel.date(null, zone))
        assertNull(LearnModel.date(0L, zone))
    }
}
