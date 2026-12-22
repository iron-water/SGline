package sgline.app.quiz

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt

class QuizTest {

    // ── 測試替身：不碰 Android，量測是固定比例 ───────────────────────────────

    private class FakeMetrics : TextMetrics {
        override fun width(text: String, size: Float): Float {
            var w = 0f
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                w += if (cp >= 0x2E80) size else size * 0.55f
                i += Character.charCount(cp)
            }
            return w
        }

        override fun ascent(size: Float): Float = size * 0.8f
        override fun descent(size: Float): Float = size * 0.2f
    }

    private class FakeMath(override val width: Float, override val height: Float) : MathBox

    private val metrics = FakeMetrics()
    private val box = Box(24f, 100f, 571f, 300f)

    private fun obj(kind: String, body: String, box: Box = this.box, id: String = "C1") = Obj(id, kind, box, body)

    private fun prepare(o: Obj, math: (String) -> MathBox? = { null }) = Quiz.prepare(o, math, metrics)

    private fun body(o: Obj) = JSONObject(o.body)

    // ── 示例 ────────────────────────────────────────────────────────────────

    @Test fun samplesCoverTheThreeKindsWithDopsCompatibleFields() {
        val choice = JSONObject(Quiz.sample("choice"))
        assertEquals("L1", choice.getString("near"))
        assertTrue(choice.getString("question").contains("\$f_n(x)=x^n\$"))
        assertEquals(4, choice.getJSONArray("options").length())

        val fill = JSONObject(Quiz.sample("fill"))
        assertEquals("L1", fill.getString("near"))
        assertTrue(fill.getString("question").contains("___"))
        assertEquals(1, fill.getJSONArray("blanks").length())

        val steps = JSONObject(Quiz.sample("steps"))
        assertEquals("L1", steps.getString("near"))
        assertEquals(3, steps.getJSONArray("steps").length())
        assertTrue(steps.getJSONArray("steps").getJSONObject(0).getString("body").isNotBlank())

        for (kind in Quiz.kinds) {
            val o = obj(kind, Quiz.sample(kind))
            prepare(o)
            assertTrue("$kind 示例應有部件", Quiz.parts(o).isNotEmpty())
        }
    }

    @Test fun unknownSampleKindIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { Quiz.sample("plot") }
    }

    // ── 選擇題 ──────────────────────────────────────────────────────────────

    @Test fun choiceOptionsBecomeNumberedPartsInsideTheBox() {
        val o = obj("choice", """{"question":"選一個","options":["甲","乙","丙"]}""")
        prepare(o)
        val parts = Quiz.parts(o)

        assertEquals(setOf("C1.question", "C1.option1", "C1.option2", "C1.option3"), parts.keys)
        val question = parts.getValue("C1.question")
        val first = parts.getValue("C1.option1")
        val second = parts.getValue("C1.option2")
        val third = parts.getValue("C1.option3")

        assertTrue("題目在選項上方", question.bottom < first.top)
        assertTrue(first.bottom < second.top)
        assertTrue(second.bottom < third.top)
        assertEquals(first.left, second.left, 0.01f)
        assertEquals(first.right, second.right, 0.01f)
        assertEquals(547f - 28f, first.width, 0.01f)
        assertTrue(first.height >= 28f)
        for (b in parts.values) {
            assertTrue("$b 應在框內", b.left >= box.left - 0.01f && b.right <= box.right + 0.01f)
            assertTrue("$b 應在框內", b.top >= box.top - 0.01f && b.bottom <= box.bottom + 0.01f)
        }
    }

    @Test fun tapSelectsOptionAndReturnsANewObject() {
        val o = obj("choice", """{"question":"選一個","options":["甲","乙","丙"]}""")
        prepare(o)
        val second = Quiz.parts(o).getValue("C1.option2")

        val picked = Quiz.tap(o, Pt(second.cx, second.cy))
        assertNotNull(picked)
        picked!!
        assertEquals(1, body(picked).getInt("selected"))
        assertEquals("C1", picked.id)
        assertEquals(o.box, picked.box)
        assertEquals(o.kind, picked.kind)
        assertEquals(o.qa, picked.qa)
        assertFalse("原物件不可被改動", body(o).has("selected"))

        prepare(picked)
        assertNull("再點同一項沒有變化", Quiz.tap(picked, Pt(second.cx, second.cy)))

        val first = Quiz.parts(picked).getValue("C1.option1")
        val switched = Quiz.tap(picked, Pt(first.cx, first.cy))
        assertEquals(0, body(switched!!).getInt("selected"))

        assertNull("框外不回傳", Quiz.tap(o, Pt(2f, 2f)))
    }

    @Test fun choiceOptionsSupportInlineAndObjectFormulas() {
        val seen = mutableListOf<String>()
        val o = obj(
            "choice",
            """{"question":"哪個對？","options":["${'$'}\\frac{1}{2}${'$'}",{"latex":"x^2"},{"text":"文字 ${'$'}a+b${'$'}"}]}""",
        )
        prepare(o) { tex -> seen += tex; FakeMath(30f, 12f) }

        assertEquals(listOf("\\frac{1}{2}", "x^2", "a+b"), seen)
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.question", "C1.option1", "C1.option2", "C1.option3"), parts.keys)

        val layout = Quiz.layout(o)!!
        val math = layout.shapes.filterIsInstance<Shape.Math>()
        assertEquals(3, math.size)
        assertEquals(1f, math[0].scale, 0.001f)
        assertEquals(30f, math[0].box.width, 0.01f)
    }

    @Test fun brokenFormulaProviderDegradesToTextWithoutLosingOptions() {
        val o = obj("choice", """{"question":"選","options":["${'$'}\\frac{1}{2}${'$'}","乙"]}""")
        prepare(o) { error("RaTeX 不在") }
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.question", "C1.option1", "C1.option2"), parts.keys)
        val layout = Quiz.layout(o)!!
        assertTrue(layout.shapes.filterIsInstance<Shape.Math>().isEmpty())
        val texts = layout.shapes.filterIsInstance<Shape.Text>().map { it.text }
        assertTrue("降級後仍看得到原始 LaTeX", texts.any { it.contains("\\frac{1}{2}") })
    }

    @Test fun oversizedFormulaIsScaledToFitTheOptionWidth() {
        val o = obj("choice", """{"options":["${'$'}x${'$'}"]}""")
        prepare(o) { FakeMath(2000f, 10f) }
        val math = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Math>().single()
        assertTrue(math.scale < 1f)
        assertTrue("公式不得超出可用寬度", math.box.width * math.scale <= 470f)
    }

    @Test fun tallFormulaIsCappedByHeight() {
        val o = obj("choice", """{"options":["${'$'}x${'$'}"]}""")
        prepare(o) { FakeMath(20f, 200f) }
        val math = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Math>().single()
        assertTrue(math.box.height * math.scale <= 46.01f)
    }

    // ── 填空題 ──────────────────────────────────────────────────────────────

    @Test fun fillBlanksFollowTheQuestionPlaceholders() {
        val o = obj("fill", """{"question":"若 x = ___ ，則 2x = ___ 。","blanks":["整數",""]}""")
        prepare(o)
        val parts = Quiz.parts(o)
        val blank1 = parts.getValue("C1.blank1")
        val blank2 = parts.getValue("C1.blank2")
        val question = parts.getValue("C1.question")

        assertTrue("兩個填空在同一行", kotlin.math.abs(blank1.top - blank2.top) < 0.01f)
        assertTrue(blank1.right <= blank2.left)
        assertTrue(question.left <= blank1.left && question.right >= blank2.right)
        assertTrue(question.top <= blank1.top && question.bottom >= blank1.bottom)
        assertTrue(blank1.width >= 62f)
    }

    @Test fun answerBoxAndFillAdvanceThroughBlanks() {
        val o = obj("fill", """{"question":"若 x = ___ ，則 2x = ___ 。","blanks":["整數",""]}""")
        prepare(o)

        assertEquals(Quiz.parts(o).getValue("C1.blank1"), Quiz.answerBox(o))

        val one = Quiz.fill(o, "3")
        assertFalse("原物件不可被改動", body(o).has("answers"))
        assertEquals("""["3",""]""", body(one).getJSONArray("answers").toString())
        assertEquals(1, body(one).getInt("active"))

        prepare(one)
        assertEquals(Quiz.parts(one).getValue("C1.blank2"), Quiz.answerBox(one))

        val two = Quiz.fill(one, "6")
        assertEquals("""["3","6"]""", body(two).getJSONArray("answers").toString())
        assertEquals(1, body(two).getInt("active"))

        prepare(two)
        val cleared = Quiz.fill(two, "   ")
        assertEquals("""["3",""]""", body(cleared).getJSONArray("answers").toString())
        assertEquals(1, body(cleared).getInt("active"))
    }

    @Test fun fillWithoutPlaceholdersLaysBlanksOutInRows() {
        val o = obj("fill", """{"question":"求值。","blanks":["a","b","c"]}""")
        prepare(o)
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.question", "C1.blank1", "C1.blank2", "C1.blank3"), parts.keys)
        val b1 = parts.getValue("C1.blank1")
        val b2 = parts.getValue("C1.blank2")
        val b3 = parts.getValue("C1.blank3")
        assertTrue(b1.right <= b2.left && b2.right <= b3.left)
        assertEquals(b1.top, b2.top, 0.01f)
        assertTrue(parts.getValue("C1.question").bottom >= b1.bottom)

        val third = Quiz.tap(o, Pt(b3.cx, b3.cy))
        assertNotNull(third)
        assertEquals(2, body(third!!).getInt("active"))
        prepare(third)
        assertEquals(Quiz.parts(third).getValue("C1.blank3"), Quiz.answerBox(third))
        assertNull("再點同一格沒有變化", Quiz.tap(third, Pt(b3.cx, b3.cy)))
    }

    @Test fun fillKeepsAnswersWhenSwitchingBlanks() {
        val o = obj("fill", """{"question":"甲 ___ 乙 ___ 丙 ___","blanks":["","",""]}""")
        prepare(o)
        val filled = Quiz.fill(o, "7")
        assertEquals(1, body(filled).getInt("active"))
        prepare(filled)
        val third = Quiz.parts(filled).getValue("C1.blank3")
        val switched = Quiz.tap(filled, Pt(third.cx, third.cy))!!
        assertEquals(2, body(switched).getInt("active"))
        assertEquals("""["7","",""]""", body(switched).getJSONArray("answers").toString())
        assertNull("目前作答格再點一下不變", Quiz.tap(filled, Pt(Quiz.parts(filled).getValue("C1.blank2").cx, Quiz.parts(filled).getValue("C1.blank2").cy)))
    }

    @Test fun longAnswersAreClippedInsideTheBlank() {
        val o = obj("fill", """{"question":"答：___","blanks":[""]}""")
        prepare(o)
        val filled = Quiz.fill(o, "很長的答案".repeat(20))
        prepare(filled)
        val blank = Quiz.parts(filled).getValue("C1.blank1")
        assertTrue(blank.right <= box.right)
        val answer = Quiz.layout(filled)!!.shapes.filterIsInstance<Shape.Text>().last { it.tone == Tone.INK }
        assertTrue("過長答案要截斷", answer.text.endsWith("…"))
    }

    // ── 分步提示 ────────────────────────────────────────────────────────────

    @Test fun stepsStartFoldedAndTapTogglesThem() {
        val o = obj("steps", """{"steps":["第一步內容","第二步內容"]}""")
        prepare(o)
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.step1", "C1.step2"), parts.keys)
        val header1 = parts.getValue("C1.step1")
        val header2 = parts.getValue("C1.step2")
        assertTrue(header1.bottom <= header2.top)

        val opened = Quiz.tap(o, Pt(header2.cx, header2.cy))
        assertNotNull(opened)
        assertEquals("""[1]""", body(opened!!).getJSONArray("open").toString())

        prepare(opened)
        val openParts = Quiz.parts(opened)
        assertEquals(setOf("C1.step1", "C1.step2", "C1.step2.body"), openParts.keys)
        assertTrue(openParts.getValue("C1.step2.body").top >= openParts.getValue("C1.step2").bottom)
        assertEquals(header1, openParts.getValue("C1.step1"))

        val closed = Quiz.tap(opened, Pt(header2.cx, header2.cy))!!
        assertEquals("""[]""", body(closed).getJSONArray("open").toString())
        prepare(closed)
        assertFalse(Quiz.parts(closed).containsKey("C1.step2.body"))
    }

    @Test fun openingAStepPushesFollowingHeadersDown() {
        val o = obj("steps", """{"steps":["第一步內容","第二步內容"]}""")
        prepare(o)
        val foldedTop = Quiz.parts(o).getValue("C1.step2").top

        val opened = Quiz.tap(o, Pt(Quiz.parts(o).getValue("C1.step1").cx, Quiz.parts(o).getValue("C1.step1").cy))!!
        prepare(opened)
        val parts = Quiz.parts(opened)
        assertTrue(parts.containsKey("C1.step1.body"))
        assertTrue("展開內容要推開後面的標頭", parts.getValue("C1.step2").top > foldedTop + 10f)
        assertTrue(parts.getValue("C1.step1.body").top >= parts.getValue("C1.step1").bottom)
        assertTrue(parts.getValue("C1.step1.body").bottom <= parts.getValue("C1.step2").top)
    }

    @Test fun stepsAcceptLabelledObjectsAndKeepLabelOnHeader() {
        val o = obj("steps", """{"steps":[{"label":"提示一","body":"內容 ${'$'}x^2${'$'}"},{"label":"解答"}]}""")
        prepare(o)
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.step1", "C1.step2"), parts.keys)
        val texts = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Text>().map { it.text }
        assertTrue(texts.contains("提示一"))
        assertTrue(texts.contains("解答"))

        val opened = Quiz.tap(o, Pt(parts.getValue("C1.step1").cx, parts.getValue("C1.step1").cy))!!
        prepare(opened)
        assertTrue(Quiz.parts(opened).containsKey("C1.step1.body"))
        assertFalse("沒有內容的步驟展開也不生 body 框", Quiz.parts(Quiz.tap(opened, Pt(Quiz.parts(opened).getValue("C1.step2").cx, Quiz.parts(opened).getValue("C1.step2").cy))!!).containsKey("C1.step2.body"))
    }

    // ── 座標、快取與退化 ─────────────────────────────────────────────────────

    @Test fun partsAreAbsoluteAndFollowTheBoxPosition() {
        val a = obj("choice", """{"question":"選","options":["甲","乙"]}""", Box(24f, 100f, 571f, 300f))
        prepare(a)
        val b = a.copy(box = Box(124f, 300f, 671f, 500f))
        val local = Quiz.layout(a)!!.parts
        val partsA = Quiz.parts(a)
        val partsB = Quiz.parts(b)
        for ((name, boxLocal) in local) {
            assertEquals(boxLocal.translate(24f, 100f), partsA.getValue("C1.$name"))
            assertEquals(boxLocal.translate(124f, 300f), partsB.getValue("C1.$name"))
        }
    }

    @Test fun layoutIsDeterministicAndSharedByEqualSize() {
        val a = obj("choice", """{"question":"選","options":["甲","乙"]}""")
        prepare(a)
        val first = Quiz.parts(a)
        prepare(a)
        assertEquals(first, Quiz.parts(a))
        val moved = a.copy(box = a.box.translate(50f, 60f))
        assertEquals(first.getValue("C1.option1").translate(50f, 60f), Quiz.parts(moved).getValue("C1.option1"))
    }

    @Test fun smallBoxScalesTheWholeComponentToFit() {
        val small = Box(24f, 100f, 24f + 460f, 100f + 160f)
        val o = obj("choice", """{"question":"選一個","options":["甲","乙","丙","丁"]}""", small)
        prepare(o)
        val parts = Quiz.parts(o)
        assertEquals(5, parts.size)
        for (b in parts.values) {
            assertTrue("$b 應在框內", b.top >= small.top - 0.01f && b.bottom <= small.bottom + 0.01f)
        }
        val text = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Text>().first()
        assertTrue("縮放後字級要變小", text.size < 15f)
    }

    @Test fun plainTextBodyDegradesWithoutThrowing() {
        val o = obj("choice", "這不是 JSON")
        prepare(o)
        val parts = Quiz.parts(o)
        assertEquals(setOf("C1.question"), parts.keys)
        assertNull(Quiz.tap(o, Pt(parts.getValue("C1.question").cx, parts.getValue("C1.question").cy)))
        assertSame(o, Quiz.fill(o, "x"))
        assertNull(Quiz.answerBox(o))
    }

    @Test fun malformedFieldsNeverThrow() {
        val bodies = listOf(
            "{}",
            "[]",
            """{"question":123,"options":"x"}""",
            """{"question":"q","options":[null,1,true,{"weird":true}]}""",
            """{"question":"q","options":[]}""",
            """{"steps":"x"}""",
            """{"steps":[null,1,{"label":"a"}]}""",
            """{"question":"q","blanks":"x"}""",
            """{"question":"q","blanks":[null,{"hint":"h"}]}""",
            """{"question":"___ ___ ___","blanks":["a"]}""",
            """{"question":"q","options":["a"],"selected":"oops"}""",
            """{"steps":["a"],"open":"x"}""",
        )
        for (kind in Quiz.kinds) {
            for (body in bodies) {
                val o = obj(kind, body)
                prepare(o)
                Quiz.parts(o)
                Quiz.answerBox(o)
                Quiz.fill(o, "t")
                val hit = Quiz.parts(o).values.firstOrNull()
                if (hit != null) Quiz.tap(o, Pt(hit.cx, hit.cy))
            }
        }
    }

    @Test fun nullOptionStillKeepsIndicesAligned() {
        val o = obj("choice", """{"question":"q","options":[null,1,true,{"weird":true}]}""")
        prepare(o)
        assertEquals(
            setOf("C1.question", "C1.option1", "C1.option2", "C1.option3", "C1.option4"),
            Quiz.parts(o).keys,
        )
    }

    @Test fun listsAreCappedToKeepTheComponentReadable() {
        val options = JSONArray().apply { for (i in 0 until 30) put("選項 $i") }
        val choice = obj("choice", JSONObject().put("question", "q").put("options", options).toString())
        prepare(choice)
        assertEquals(MAX_OPTIONS, Quiz.parts(choice).keys.count { it.contains(".option") })

        val steps = JSONArray().apply { for (i in 0 until 20) put("步驟內容 $i") }
        val stepObj = obj("steps", JSONObject().put("steps", steps).toString())
        prepare(stepObj)
        assertEquals(MAX_STEPS, Quiz.parts(stepObj).keys.count { it.contains(".step") })

        val blanks = JSONArray().apply { for (i in 0 until 20) put("提示 $i") }
        val fill = obj("fill", JSONObject().put("question", "q").put("blanks", blanks).toString())
        prepare(fill)
        assertEquals(MAX_BLANKS, Quiz.parts(fill).keys.count { it.contains(".blank") })
    }

    @Test fun veryLongQuestionWrapsIntoSeveralLines() {
        val long = "這是一段很長的題目敘述".repeat(30)
        val o = obj("choice", JSONObject().put("question", long).put("options", JSONArray().put("甲")).toString())
        prepare(o)
        val question = Quiz.parts(o).getValue("C1.question")
        assertTrue("題目要折成多行", question.height > 60f)
        val firstOption = Quiz.parts(o).getValue("C1.option1")
        assertTrue(question.bottom <= firstOption.top)
    }

    @Test fun overlongQuestionIsClippedWithEllipsis() {
        val o = obj("choice", JSONObject().put("question", "題".repeat(1500)).put("options", JSONArray().put("甲")).toString())
        prepare(o)
        val joined = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Text>().joinToString("") { it.text }
        assertTrue("超長題目要截斷", joined.contains("…"))
    }

    @Test fun choiceAndStepsHaveNoAnswerBox() {
        val choice = obj("choice", """{"question":"q","options":["甲"]}""")
        val steps = obj("steps", """{"steps":["甲"]}""")
        prepare(choice); prepare(steps)
        assertNull(Quiz.answerBox(choice))
        assertNull(Quiz.answerBox(steps))
    }

    @Test fun partsWithoutIdKeepShortNames() {
        val o = obj("choice", """{"question":"q","options":["甲"]}""", id = "")
        prepare(o)
        assertTrue(Quiz.parts(o).containsKey("option1"))
    }

    @Test fun tapOutsideAnyHitDoesNothing() {
        val o = obj("steps", """{"steps":["甲"]}""")
        prepare(o)
        assertNull(Quiz.tap(o, Pt(box.left + 2f, box.top + 2f)))
    }

    @Test fun fillOnOtherKindsReturnsTheSameObject() {
        val choice = obj("choice", """{"question":"q","options":["甲"]}""")
        prepare(choice)
        assertSame(choice, Quiz.fill(choice, "x"))
    }

    @Test fun pickedStateSurvivesRepreparation() {
        val o = obj("choice", """{"question":"q","options":["甲","乙"]}""")
        prepare(o)
        val picked = Quiz.tap(o, Pt(Quiz.parts(o).getValue("C1.option2").cx, Quiz.parts(o).getValue("C1.option2").cy))!!
        prepare(picked)
        val layout = Quiz.layout(picked)!!
        val check = layout.shapes.filterIsInstance<Shape.Check>()
        assertEquals("選中的選項要畫勾", 1, check.size)
        val selectedRow = layout.shapes.filterIsInstance<Shape.Rect>().first { it.stroke == Tone.ACCENT }
        assertEquals(Quiz.layout(picked)!!.parts.getValue("option2"), selectedRow.box)
    }

    @Test fun legacyPickedFieldIsStillHonoured() {
        val o = obj("choice", """{"question":"q","options":["甲","乙"],"picked":1}""")
        prepare(o)
        val layout = Quiz.layout(o)!!
        assertEquals(1, layout.shapes.filterIsInstance<Shape.Check>().size)
        val selectedRow = layout.shapes.filterIsInstance<Shape.Rect>().first { it.stroke == Tone.ACCENT }
        assertEquals(layout.parts.getValue("option2"), selectedRow.box)
        val second = Quiz.parts(o).getValue("C1.option2")
        assertNull("舊欄位已選中，再點不變", Quiz.tap(o, Pt(second.cx, second.cy)))
        val first = Quiz.parts(o).getValue("C1.option1")
        assertEquals(0, body(Quiz.tap(o, Pt(first.cx, first.cy))!!).getInt("selected"))
    }

    @Test fun hitReportsControlsEvenWithoutStateChange() {
        val choice = obj("choice", """{"question":"q","options":["甲","乙"]}""")
        prepare(choice)
        val option = Quiz.parts(choice).getValue("C1.option1")
        assertTrue(Quiz.hit(choice, Pt(option.cx, option.cy)))
        assertFalse(Quiz.hit(choice, Pt(box.left + 1f, box.top + 1f)))
        val picked = Quiz.tap(choice, Pt(option.cx, option.cy))!!
        prepare(picked)
        assertNull("已選中的選項再點不回新物件", Quiz.tap(picked, Pt(option.cx, option.cy)))
        assertTrue("但仍是可操作控件", Quiz.hit(picked, Pt(option.cx, option.cy)))

        val fill = obj("fill", """{"question":"答：___","blanks":[""]}""")
        prepare(fill)
        val blank = Quiz.parts(fill).getValue("C1.blank1")
        assertTrue(Quiz.hit(fill, Pt(blank.cx, blank.cy)))
        assertFalse("題目區本身不是控件", Quiz.hit(fill, Pt(Quiz.parts(fill).getValue("C1.question").cx, blank.cy)))

        val steps = obj("steps", """{"steps":["甲"]}""")
        prepare(steps)
        val header = Quiz.parts(steps).getValue("C1.step1")
        assertTrue(Quiz.hit(steps, Pt(header.cx, header.cy)))
    }

    @Test fun numericAnswersStoredInBodyStillShow() {
        val o = obj("fill", """{"question":"答：___","blanks":[""],"answers":[5],"active":0}""")
        prepare(o)
        val texts = Quiz.layout(o)!!.shapes.filterIsInstance<Shape.Text>().map { it.text }
        assertTrue(texts.contains("5"))
        val next = Quiz.fill(o, "6")
        assertEquals("""["6"]""", body(next).getJSONArray("answers").toString())
    }

    @Test fun outOfRangeActiveFallsBackToFirstEmptyBlank() {
        val o = obj("fill", """{"question":"甲 ___ 乙 ___","blanks":["",""],"answers":["已填",""],"active":9}""")
        prepare(o)
        assertEquals(Quiz.parts(o).getValue("C1.blank2"), Quiz.answerBox(o))
    }

    @Test fun everyShapeStaysFiniteAndInsideTheBox() {
        val cases = Quiz.kinds.flatMap { kind ->
            listOf(
                kind to Quiz.sample(kind),
                kind to JSONObject()
                    .put("question", "很長的題目".repeat(12) + " ${'$'}x^2${'$'}")
                    .put("options", JSONArray().put("甲").put("乙").put("丙").put("丁").put("戊"))
                    .put("blanks", JSONArray().put("提示一").put("提示二"))
                    .put("steps", JSONArray().put("第一步").put(JSONObject().put("label", "第二步").put("body", "內容")))
                    .toString(),
            )
        }
        for ((kind, body) in cases) {
            for (target in listOf(box, Box(24f, 100f, 24f + 460f, 100f + 198f))) {
                val o = obj(kind, body, target)
                prepare(o)
                val layout = Quiz.layout(o) ?: error("$kind 應有版面")
                assertTrue("$kind 應有內容", layout.shapes.isNotEmpty())
                for (shape in layout.shapes) {
                    val xs: List<Float>
                    val ys: List<Float>
                    when (shape) {
                        is Shape.Rect -> { xs = listOf(shape.box.left, shape.box.right); ys = listOf(shape.box.top, shape.box.bottom) }
                        is Shape.Text -> { xs = listOf(shape.x); ys = listOf(shape.baseline) }
                        is Shape.Math -> { xs = listOf(shape.x); ys = listOf(shape.y) }
                        is Shape.Dot -> { xs = listOf(shape.cx - shape.r, shape.cx + shape.r); ys = listOf(shape.cy - shape.r, shape.cy + shape.r) }
                        is Shape.Check -> { xs = listOf(shape.cx - shape.r, shape.cx + shape.r); ys = listOf(shape.cy - shape.r, shape.cy + shape.r) }
                        is Shape.Chevron -> { xs = listOf(shape.cx - shape.size, shape.cx + shape.size); ys = listOf(shape.cy - shape.size, shape.cy + shape.size) }
                    }
                    assertTrue("$kind $shape 座標必須有限", xs.all(Float::isFinite) && ys.all(Float::isFinite))
                    assertTrue("$kind $shape 超出左右邊界", xs.all { it >= -2f && it <= target.width + 2f })
                    assertTrue("$kind $shape 超出上下邊界：$ys / ${target.height}", ys.all { it >= -2f && it <= target.height + 2f })
                }
            }
        }
    }

    @Test fun nonFiniteBoxIsIgnoredInsteadOfCrashing() {
        val o = Obj("C1", "choice", Box(Float.NaN, 0f, Float.NaN, 0f), """{"options":["甲"]}""")
        prepare(o)
        assertTrue(Quiz.parts(o).isEmpty())
        assertNull(Quiz.tap(o, Pt(10f, 10f)))
        assertNull(Quiz.answerBox(o))
        assertSame(o, Quiz.fill(o, "x"))
        assertFalse(Quiz.hit(o, Pt(10f, 10f)))
    }
}
