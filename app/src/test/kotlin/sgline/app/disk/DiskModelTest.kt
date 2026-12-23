package sgline.app.disk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/**
 * A-disk 純邏輯測試：方向、門檻、第二圈條目、兩個旋鈕、左右手鏡射、文案與選單等價。
 * 幾何期望值全部取自總設計「圓盤」一節與可操作畫面（05～09）原型的 GROUPS／aim／mm。
 */
class DiskModelTest {
    private val groups = DiskModel.groups

    private fun at(angleDeg: Float, radius: Float): Pair<Float, Float> {
        val a = Math.toRadians(angleDeg.toDouble())
        return (Math.sin(a) * radius).toFloat() to (-Math.cos(a) * radius).toFloat()
    }

    private fun aimAt(state: DiskState, angleDeg: Float, radius: Float, leftHanded: Boolean = false): DiskState {
        val (dx, dy) = at(angleDeg, radius)
        return DiskModel.point(state, dx, dy, leftHanded)
    }

    private fun releaseAt(state: DiskState, angleDeg: Float, radius: Float, leftHanded: Boolean = false): DiskOutcome {
        val (dx, dy) = at(angleDeg, radius)
        return DiskModel.release(state, dx, dy, leftHanded)
    }

    private fun assertCommit(action: String, value: Float, outcome: DiskOutcome) {
        assertEquals(DiskOutcome.Commit(action, value), outcome)
    }

    @Test
    fun groupsMatchBlueprintClockwiseTable() {
        assertEquals(listOf("ask", "pick", "insert", "eraser", "undo", "pen", "width"), groups.map { it.id })
        assertEquals(listOf(0f, 45f, 90f, 180f, 225f, 270f, 315f), groups.map { it.angle })
        assertEquals(135f, 360f - 225f) // 右下 135° 留空：沒有任何組在 135°
        assertTrue(groups.none { Math.abs(DiskModel.wrap(135f - it.angle)) <= DiskModel.GROUP_HALF_ANGLE })
        // 條目組的預設格（短推）都對正組方向（slot 0）
        groups.filter { it.dial == DiskDial.NONE }.forEach { assertEquals(0, it.preset.slot) }
        assertEquals(setOf("undo", "width"), groups.filter { it.dial != DiskDial.NONE }.map { it.id }.toSet())
    }

    @Test
    fun everyActionIsReachableFromChoicesAndDials() {
        assertEquals(25, DiskAction.ALL.size)
        assertEquals(25, DiskAction.ALL.toSet().size)
        val fromChoices = groups.flatMap { it.choices }.map { it.action }.toSet()
        val dials = setOf(DiskAction.UNDO, DiskAction.REWIND, DiskAction.WIDTH)
        assertEquals(DiskAction.ALL.toSet(), fromChoices + dials)
        assertTrue(fromChoices.intersect(dials).isEmpty())
        // 選單只列條目組與兩個旋鈕 → 與圓盤可發出的動作集合必然相同
        val menu = DiskModel.menuChoiceGroups.flatMap { it.choices }.map { it.action }.toSet() + dials
        assertEquals(DiskAction.ALL.toSet(), menu)
        assertTrue(DiskModel.menuChoiceGroups.all { it.dial == DiskDial.NONE })
    }

    @Test
    fun wrapNormalizesToHalfOpenRange() {
        assertEquals(0f, DiskModel.wrap(0f), 1e-6f)
        assertEquals(-180f, DiskModel.wrap(180f), 1e-6f)
        assertEquals(-180f, DiskModel.wrap(-180f), 1e-6f)
        assertEquals(-170f, DiskModel.wrap(190f), 1e-6f)
        assertEquals(170f, DiskModel.wrap(-190f), 1e-6f)
        assertEquals(10f, DiskModel.wrap(370f), 1e-6f)
    }

    @Test
    fun compassAngleZeroIsUpAndClockwise() {
        assertEquals(0f, DiskModel.compassAngle(0f, -1f), 1e-4f)
        assertEquals(90f, DiskModel.compassAngle(1f, 0f), 1e-4f)
        assertEquals(180f, DiskModel.compassAngle(0f, 1f), 1e-4f)
        assertEquals(270f, DiskModel.compassAngle(-1f, 0f), 1e-4f)
        assertEquals(45f, DiskModel.compassAngle(1f, -1f), 1e-4f)
        assertEquals(315f, DiskModel.compassAngle(-1f, -1f), 1e-4f)
    }

    @Test
    fun eachDirectionSelectsItsGroup() {
        for (i in groups.indices) {
            val g = groups[i]
            for (offset in listOf(-21f, 0f, 21f)) {
                val s = aimAt(DiskState(), g.angle + offset, 40f)
                assertEquals(g.id, DiskModel.groupOf(s)?.id)
                assertEquals(1, s.level)
                assertEquals(i, s.groupIndex)
            }
        }
    }

    @Test
    fun deadSectorAndCenterSelectNothing() {
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 135f, 80f)))
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 130f, 80f)))
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 140f, 80f)))
        assertEquals(DiskOutcome.Cancel, releaseAt(DiskState(), 135f, 80f))
        // 小於 20 dp 在中心：無論方向都是取消
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 0f, 19.9f)))
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 270f, 10f)))
        assertEquals(DiskOutcome.Cancel, releaseAt(DiskState(), 270f, 19.9f))
    }

    @Test
    fun enterThresholdIsTwentyDp() {
        assertEquals("ask", DiskModel.groupOf(aimAt(DiskState(), 0f, 20f))?.id)
        assertNull(DiskModel.groupOf(aimAt(DiskState(), 0f, 19.99f)))
    }

    @Test
    fun expandThresholdIsOneHundredSixteenDp() {
        val inside = aimAt(DiskState(), 0f, 115.9f)
        assertEquals(1, inside.level)
        assertEquals("ask", DiskModel.groupOf(inside)?.id)
        val outside = aimAt(DiskState(), 0f, 116f)
        assertEquals(2, outside.level)
        assertEquals("ask", DiskModel.groupOf(outside)?.id)
        // 空方向再遠也不展開
        val dead = aimAt(DiskState(), 135f, 300f)
        assertEquals(1, dead.level)
        assertNull(dead.groupIndex)
    }

    @Test
    fun shortPushCommitsEachGroupPreset() {
        assertCommit(DiskAction.ASK, 0f, releaseAt(DiskState(), 0f, 40f))
        assertCommit(DiskAction.LASSO, 0f, releaseAt(DiskState(), 45f, 40f))
        assertCommit(DiskAction.FORMULA, 0f, releaseAt(DiskState(), 90f, 40f))
        assertCommit(DiskAction.ERASE, 0f, releaseAt(DiskState(), 180f, 40f))
        assertCommit(DiskAction.UNDO, 0f, releaseAt(DiskState(), 225f, 40f))
        assertCommit(DiskAction.BLACK, 0f, releaseAt(DiskState(), 270f, 40f))
        assertCommit(DiskAction.WIDTH, DiskModel.WIDTH_PRESET_MM, releaseAt(DiskState(), 315f, 40f))
        // 進入第二圈前的最後一刻（115.9 dp）仍是短推
        assertCommit(DiskAction.ASK, 0f, releaseAt(DiskState(), 0f, 115.9f))
    }

    @Test
    fun secondRingSelectsEveryItem() {
        val expected = mapOf(
            "ask" to listOf("hint", "check", "ask", "draw", "explain"),
            "pick" to listOf("copy", "convert", "lasso", "line", "pin"),
            "insert" to listOf("image", "figure", "plot", "formula"),
            "eraser" to listOf("erase", "partial", "eraseLine", "eraseAI"),
            "pen" to listOf("highlight", "red", "black", "blue"),
        )
        for (g in groups.filter { it.dial == DiskDial.NONE }) {
            assertEquals(expected.getValue(g.id), g.choices.map { it.action })
            for (choice in g.choices) {
                val expanded = aimAt(DiskState(), g.angle, 120f)
                assertEquals(2, expanded.level)
                assertEquals(g.id, DiskModel.groupOf(expanded)?.id)
                val slotAngle = g.angle + choice.slot * DiskModel.ITEM_STEP_DEGREES
                val picked = aimAt(expanded, slotAngle, 130f)
                assertEquals(2, picked.level)
                assertEquals(g.id, DiskModel.groupOf(picked)?.id)
                assertEquals(choice, DiskModel.choiceOf(picked))
                assertCommit(choice.action, 0f, releaseAt(picked, slotAngle, 130f))
            }
        }
    }

    @Test
    fun secondRingKeepsLevelUntilKeepRadius() {
        // 條目組：低於 66 dp 退回第一圈（66 dp 整仍在第二圈）
        val items = aimAt(DiskState(), 0f, 120f)
        assertEquals(2, items.level)
        assertEquals(2, aimAt(items, 0f, 66.1f).level)
        val dropped = aimAt(items, 0f, 65.9f)
        assertEquals(1, dropped.level)
        assertEquals("ask", DiskModel.groupOf(dropped)?.id)
        assertCommit(DiskAction.ASK, 0f, DiskModel.commit(dropped))

        // 旋鈕組：低於 36 dp 退回第一圈
        val dial = aimAt(DiskState(), 225f, 120f)
        assertEquals(2, dial.level)
        assertEquals(2, aimAt(dial, 225f, 36.1f).level)
        val dialDropped = aimAt(dial, 225f, 35.9f)
        assertEquals(1, dialDropped.level)
        assertCommit(DiskAction.UNDO, 0f, DiskModel.commit(dialDropped))
    }

    @Test
    fun droppingOutOfUndoDialResetsSweepAndRestoresNothing() {
        val dial = aimAt(DiskState(), 225f, 120f)
        val rotated = aimAt(dial, 249f, 130f)
        assertEquals(1, DiskModel.rewindSteps(rotated.sweep))
        val dropped = aimAt(rotated, 225f, 30f)
        assertEquals(1, dropped.level)
        assertEquals(0f, dropped.sweep, 1e-4f)
        // 再展開一次：累積角度從零開始
        val again = aimAt(dropped, 225f, 120f)
        assertEquals(2, again.level)
        assertEquals(0f, again.sweep, 1e-4f)
        assertCommit(DiskAction.REWIND, 0f, DiskModel.commit(aimAt(again, 225f, 120f)))
        // 直接在第一圈放開只復原一步
        assertCommit(DiskAction.UNDO, 0f, DiskModel.commit(dropped))
    }

    @Test
    fun undoDialCountsTwentyFourDegreesPerStep() {
        // 順時針 = 重做（正步數）
        val dial = aimAt(DiskState(), 225f, 120f)
        val plus24 = aimAt(dial, 249f, 130f)
        assertEquals(24f, plus24.sweep, 1e-3f)
        assertEquals(1, DiskModel.rewindSteps(plus24.sweep))
        assertCommit(DiskAction.REWIND, 1f, DiskModel.release(plus24, at(249f, 130f).first, at(249f, 130f).second, false))

        val plus60 = aimAt(dial, 285f, 130f)
        assertEquals(60f, plus60.sweep, 1e-3f)
        assertEquals(3, DiskModel.rewindSteps(plus60.sweep)) // 2.5 → 3（與原型 Math.round 相同）
        assertCommit(DiskAction.REWIND, 3f, DiskModel.commit(plus60))

        // 逆時針 = 倒回（負步數）
        val minus48 = aimAt(dial, 177f, 130f)
        assertEquals(-48f, minus48.sweep, 1e-3f)
        assertCommit(DiskAction.REWIND, -2f, DiskModel.commit(minus48))

        // 剛展開、尚未轉動：提交 0 步
        assertCommit(DiskAction.REWIND, 0f, DiskModel.commit(dial))
    }

    @Test
    fun undoDialAccumulatesAcrossZeroAndBothDirections() {
        val dial = aimAt(DiskState(), 225f, 120f)
        val atZero = aimAt(dial, 348f, 130f)
        assertEquals(123f, atZero.sweep, 1e-2f)
        val crossed = aimAt(atZero, 12f, 130f)
        // 348° → 12° 是 +24°，不是 -336°
        assertEquals(147f, crossed.sweep, 1e-2f)
        assertEquals(6, DiskModel.rewindSteps(crossed.sweep)) // 147 / 24 = 6.125
        // 反向轉回：12° → 348° 是 -24°
        val back = aimAt(crossed, 348f, 130f)
        assertEquals(123f, back.sweep, 1e-2f)
    }

    @Test
    fun widthDialMapsArcToMillimeters() {
        val dial = aimAt(DiskState(), 315f, 120f)
        assertEquals(2, dial.level)
        assertEquals("width", DiskModel.groupOf(dial)?.id)

        // 正對組方向 = 弧中央 = 0.90 mm
        assertEquals(0.9f, DiskModel.widthMm(dial.angle), 1e-4f)
        assertEquals("0.90", DiskModel.centerLabel(dial))
        assertEquals("mm", DiskModel.centerSub(dial))
        assertCommit(DiskAction.WIDTH, 0.9f, DiskModel.commit(dial))

        // 兩端與中段
        assertEquals(0.2f, DiskModel.widthMm(245f), 1e-4f)
        assertEquals(1.6f, DiskModel.widthMm(25f), 1e-4f) // 385° 等於 25°
        assertEquals(0.75f, DiskModel.widthMm(300f), 1e-4f)
        assertEquals(0.55f, DiskModel.widthMm(280f), 1e-4f)
        assertEquals(1.35f, DiskModel.widthMm(0f), 1e-4f)

        // 弧外夾住（不超過 0.2～1.6）
        assertEquals(0.2f, DiskModel.widthMm(135f), 1e-4f)
        assertEquals(1.6f, DiskModel.widthMm(100f), 1e-4f)

        // 化身為第二圈的粗細旋鈕：拖到 300° → 送出 0.75 mm
        val moved = aimAt(dial, 300f, 130f)
        assertEquals(2, moved.level)
        assertCommit(DiskAction.WIDTH, 0.75f, releaseAt(moved, 300f, 130f))
    }

    @Test
    fun widthDialStaysExpandedDownToDialRadius() {
        val dial = aimAt(DiskState(), 315f, 120f)
        val pulled = aimAt(dial, 300f, 36.1f)
        assertEquals(2, pulled.level)
        assertEquals(0.75f, DiskModel.widthMm(pulled.angle), 1e-4f)
        assertEquals(1, aimAt(dial, 300f, 35.9f).level)
    }

    @Test
    fun widthShortPushSendsPreset() {
        assertCommit(DiskAction.WIDTH, 1.0f, releaseAt(DiskState(), 315f, 50f))
        assertEquals(1.0f, DiskModel.WIDTH_PRESET_MM, 0f)
        assertEquals("粗细", DiskModel.centerLabel(aimAt(DiskState(), 315f, 50f)))
        assertEquals("", DiskModel.centerSub(aimAt(DiskState(), 315f, 50f)))
    }

    @Test
    fun snapWidthAndSliderSteps() {
        assertEquals(0.95f, DiskModel.snapWidth(0.932f), 0f)
        assertEquals(0.2f, DiskModel.snapWidth(0f), 0f)
        assertEquals(1.6f, DiskModel.snapWidth(9f), 0f)
        assertEquals(0.9f, DiskModel.snapWidth(DiskModel.WIDTH_DEFAULT_MM), 0f)
        assertEquals(27, DiskModel.WIDTH_SLIDER_STEPS)
    }

    @Test
    fun theClosedRingHasSevenActionsAndOneMirroredCancelSector() {
        assertEquals((0..7).map { it * 45f }, (groups.map { it.angle } + DiskModel.CANCEL_ANGLE).sorted())
        for (left in listOf(false, true)) {
            fun display(angle: Float) = if (left) 360f - angle else angle
            for (g in groups) {
                assertTrue(releaseAt(DiskState(), display(g.angle), DiskModel.INNER_RADIUS, left) is DiskOutcome.Commit)
            }
            val pending = aimAt(DiskState(), 0f, DiskModel.INNER_RADIUS, left)
            assertEquals(DiskOutcome.Cancel, releaseAt(pending, display(DiskModel.CANCEL_ANGLE), DiskModel.INNER_RADIUS, left))
        }
    }

    @Test
    fun leftHandedMirrorsOnlyTheHorizontalAxis() {
        val (dx, dy) = at(45f, 40f) // 螢幕右上
        assertEquals("pick", DiskModel.groupOf(DiskModel.point(DiskState(), dx, dy, false))?.id)
        assertEquals("width", DiskModel.groupOf(DiskModel.point(DiskState(), dx, dy, true))?.id)

        val (lx, ly) = at(315f, 40f) // 螢幕左上
        assertEquals("width", DiskModel.groupOf(DiskModel.point(DiskState(), lx, ly, false))?.id)
        assertEquals("pick", DiskModel.groupOf(DiskModel.point(DiskState(), lx, ly, true))?.id)

        // 上下不動
        val (ux, uy) = at(0f, 40f)
        assertEquals("ask", DiskModel.groupOf(DiskModel.point(DiskState(), ux, uy, true))?.id)
        val (bx, by) = at(180f, 40f)
        assertEquals("eraser", DiskModel.groupOf(DiskModel.point(DiskState(), bx, by, true))?.id)

        // 左手模式下視覺右上短推 = 粗細預設
        assertCommit(DiskAction.WIDTH, DiskModel.WIDTH_PRESET_MM, DiskModel.release(DiskState(), dx, dy, true))
        // 左手模式下視覺左上的第二圈條目
        val expanded = DiskModel.point(DiskState(), lx, ly, true) // 視覺左上 = 邏輯 45° = 套索
        assertEquals(1, expanded.level)
        val (px, py) = at(315f, 130f)
        val far = DiskModel.point(expanded, px, py, true) // 視覺左上 130 dp → 邏輯 45°、展開
        assertEquals(2, far.level)
        assertEquals("pick", DiskModel.groupOf(far)?.id)
    }

    @Test
    fun centerLabelsDescribeSelection() {
        assertEquals("取消", DiskModel.centerLabel(DiskState()))
        assertEquals("", DiskModel.centerSub(DiskState()))

        assertEquals("问", DiskModel.centerLabel(aimAt(DiskState(), 0f, 40f)))
        assertEquals("套索", DiskModel.centerLabel(aimAt(DiskState(), 45f, 40f)))
        assertEquals("公式", DiskModel.centerLabel(aimAt(DiskState(), 90f, 40f)))
        assertEquals("擦整笔", DiskModel.centerLabel(aimAt(DiskState(), 180f, 40f)))
        assertEquals("撤销", DiskModel.centerLabel(aimAt(DiskState(), 225f, 40f)))
        assertEquals("黑笔", DiskModel.centerLabel(aimAt(DiskState(), 270f, 40f)))
        assertEquals("粗细", DiskModel.centerLabel(aimAt(DiskState(), 315f, 40f)))

        // 第二圈條目文字
        val ask = aimAt(DiskState(), 0f, 120f)
        assertEquals("提示", DiskModel.centerLabel(aimAt(ask, 304f, 130f)))
        assertEquals("检查", DiskModel.centerLabel(aimAt(ask, 332f, 130f)))
        assertEquals("问", DiskModel.centerLabel(aimAt(ask, 0f, 130f)))
        assertEquals("画图", DiskModel.centerLabel(aimAt(ask, 28f, 130f)))
        assertEquals("讲解", DiskModel.centerLabel(aimAt(ask, 56f, 130f)))
    }

    @Test
    fun penChoicesUseFullPenNamesAtCenter() {
        val pen = aimAt(DiskState(), 270f, 120f)
        assertEquals("highlight", DiskModel.choiceOf(aimAt(pen, 214f, 130f))?.action)
        assertEquals("荧光笔", DiskModel.centerLabel(aimAt(pen, 214f, 130f)))
        assertEquals("red", DiskModel.choiceOf(aimAt(pen, 242f, 130f))?.action)
        assertEquals("红笔", DiskModel.centerLabel(aimAt(pen, 242f, 130f)))
        assertEquals("black", DiskModel.choiceOf(aimAt(pen, 270f, 130f))?.action)
        assertEquals("黑笔", DiskModel.centerLabel(aimAt(pen, 270f, 130f)))
        assertEquals("blue", DiskModel.choiceOf(aimAt(pen, 298f, 130f))?.action)
        assertEquals("蓝笔", DiskModel.centerLabel(aimAt(pen, 298f, 130f)))
    }

    @Test
    fun undoCenterShowsRelativeStepsAndDirection() {
        val dial = aimAt(DiskState(), 225f, 120f)
        assertEquals("现在", DiskModel.centerLabel(dial))
        assertEquals("", DiskModel.centerSub(dial))

        val back = aimAt(dial, 201f, 130f) // -24°
        assertEquals("1 步", DiskModel.centerLabel(back))
        assertEquals("倒回", DiskModel.centerSub(back))

        val forward = aimAt(back, 249f, 130f) // 201 → 249 = +48 → 淨 +24
        assertEquals(1, DiskModel.rewindSteps(forward.sweep))
        assertEquals("1 步", DiskModel.centerLabel(forward))
        assertEquals("重做", DiskModel.centerSub(forward))
    }

    @Test
    fun rewindRoundAndLabel() {
        assertEquals(0, DiskModel.rewindSteps(0f))
        assertEquals(1, DiskModel.rewindSteps(24f))
        assertEquals(2, DiskModel.rewindSteps(48f))
        assertEquals(3, DiskModel.rewindSteps(60f))
        assertEquals(-2, DiskModel.rewindSteps(-48f))
        assertEquals(-2, DiskModel.rewindSteps(-60f)) // 平手向正無限大，與 JS Math.round 相同
        assertEquals("现在", DiskModel.rewindLabel(0))
        assertEquals("倒回 2 步", DiskModel.rewindLabel(-2))
        assertEquals("重做 3 步", DiskModel.rewindLabel(3))
    }

    @Test
    fun clampAxisKeepsDiskInsideScreen() {
        assertEquals(188f, DiskModel.clampAxis(50f, 900f, 188f), 0f)
        assertEquals(450f, DiskModel.clampAxis(450f, 900f, 188f), 0f)
        assertEquals(712f, DiskModel.clampAxis(880f, 900f, 188f), 0f)
        assertEquals(150f, DiskModel.clampAxis(50f, 300f, 188f), 0f)
        assertEquals(188f, DiskModel.clampAxis(50f, 376f, 188f), 0f)
    }

    @Test
    fun groupIndexByIdAndUnknownGroup() {
        assertEquals(0, DiskModel.groupIndexOf("ask"))
        assertEquals(6, DiskModel.groupIndexOf("width"))
        assertEquals(-1, DiskModel.groupIndexOf("nope"))
        assertEquals(DiskOutcome.Cancel, DiskModel.commit(DiskState()))
        assertEquals(DiskOutcome.Cancel, DiskModel.commit(DiskState(level = 2, groupIndex = null)))
    }

    @Test
    fun menuGroupsFollowFirstRingOrder() {
        assertEquals(listOf("ask", "pick", "insert", "eraser", "pen"), DiskModel.menuChoiceGroups.map { it.id })
        // 選單分節與圓盤第二圈使用同一份條目與文字
        DiskModel.menuChoiceGroups.forEach { g ->
            assertEquals(g.choices, DiskModel.groups.first { it.id == g.id }.choices)
        }
    }

    @Test
    fun malformedSecondRingStateFallsBackToFirstRing() {
        val broken = DiskState(level = 2, groupIndex = null, angle = 10f, sweep = 99f)
        val fixed = aimAt(broken, 0f, 40f)
        assertEquals(1, fixed.level)
        assertEquals("ask", DiskModel.groupOf(fixed)?.id)
        assertCommit(DiskAction.ASK, 0f, DiskModel.commit(fixed))
    }

    @Test
    fun randomPointerWalkNeverLeavesValidState() {
        val random = java.util.Random(20261222L)
        var state = DiskState()
        repeat(4000) {
            val angle = random.nextFloat() * 360f
            val radius = random.nextFloat() * 260f
            val (dx, dy) = at(angle, radius)
            state = DiskModel.point(state, dx, dy, random.nextBoolean())
            assertTrue(state.level == 1 || state.level == 2)
            if (state.level == 2) assertTrue(state.groupIndex != null)
            state.groupIndex?.let { gi ->
                assertTrue(gi in groups.indices)
                val g = groups[gi]
                if (state.level == 2 && g.choices.isNotEmpty()) {
                    assertTrue(state.choiceIndex in g.choices.indices)
                }
            }
            if (random.nextInt(7) == 0) {
                when (val outcome = DiskModel.release(state, dx, dy, false)) {
                    is DiskOutcome.Commit -> {
                        assertTrue(outcome.action in DiskAction.ALL)
                        assertTrue(outcome.value.isFinite())
                        if (outcome.action == DiskAction.WIDTH) {
                            assertTrue(outcome.value in DiskModel.WIDTH_MIN_MM..DiskModel.WIDTH_MAX_MM)
                        }
                        if (outcome.action == DiskAction.REWIND) {
                            assertEquals(outcome.value, outcome.value.roundToInt().toFloat(), 0f)
                        }
                    }
                    DiskOutcome.Cancel -> Unit
                }
                state = DiskState()
            }
        }
    }

    @Test
    fun expandedNonSelectedGroupStillCommitsItsOwnItems() {
        // 在第二圈把角度滑到別的組方向（半徑仍在 66 dp 以上）：停在原組，不換組
        val ask = aimAt(DiskState(), 0f, 120f)
        val slid = aimAt(ask, 56f, 130f)
        assertEquals(2, slid.level)
        assertEquals("ask", DiskModel.groupOf(slid)?.id)
        assertEquals("explain", DiskModel.choiceOf(slid)?.action)
        // 一旦縮回第一圈再看角度：換組（70 dp 仍在第二圈，60 dp 才退回）
        assertEquals(2, aimAt(slid, 90f, 70f).level)
        val shrunk = aimAt(slid, 90f, 60f)
        assertEquals(1, shrunk.level)
        assertEquals("insert", DiskModel.groupOf(shrunk)?.id)
        assertCommit(DiskAction.FORMULA, 0f, DiskModel.commit(shrunk))
    }
}
