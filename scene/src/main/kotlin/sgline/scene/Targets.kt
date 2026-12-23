package sgline.scene

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A-target：编号命中、指向优先级、纸缝与回答空位。
 *
 * 编号（總設計「編號」一节）：
 * - `L17`：一行手写；按笔迹的上下重叠和书写时间分行，行号由 [line] 判定，app 写入 [Stroke.line]。
 * - `L17.2`：该行第 2 组符号，按左右间隙切分（从 1 起编号；只有一组时也有 `L17.1`）。
 * - `F4` / `C1` / `P1`：物件，键就是 [Obj.id]（编号由 app 分配，用过的编号不重用）。
 * - `F4.den`：子式外框由 app 从公式引擎取出后追加到 [index] 的结果上，本文件不生成。
 *
 * 所有函数都是纯函数、确定性（同输入同输出），只看正面（[Side.FRONT]）；背面不外流、不参与指向。
 */
object Targets {

    /**
     * 分行时间窗口：新笔迹与某一行的时间范围相隔不超过它才算同一行。
     * 手写一行时笔迹间隔通常远小于它；隔了一会儿在旧行旁边写的问题不会并进旧行。
     */
    const val LINE_WINDOW_MS: Long = 4_000L

    // 符号组切分：间隙超过 max(GROUP_GAP_MIN, 行高单位 × GROUP_GAP_RATIO) 就分组。
    private const val GROUP_GAP_MIN = 6f
    private const val GROUP_GAP_RATIO = 0.5f

    // 纸缝：让开跨线的物件后再留一点空隙。
    private const val SEAM_PAD = 2f

    // 回答空位：候选位置与目标之间留的间隙。
    private const val BLANK_GAP = 6f

    // 底线或划线：横向笔画的判定。
    private const val FLAT_MIN_WIDTH = 12f
    private const val FLAT_ASPECT = 2f
    // 目标在横线「上方」的最大距离 = max(UNDER_GAP_MIN, 目标高 × UNDER_GAP_RATIO)。
    private const val UNDER_GAP_MIN = 12f
    private const val UNDER_GAP_RATIO = 0.75f

    // 写在旁边：正上方一行的最大距离 = max(ABOVE_GAP_MIN, 新笔迹高 × ABOVE_GAP_RATIO)。
    private const val ABOVE_GAP_MIN = 32f
    private const val ABOVE_GAP_RATIO = 1.5f
    // 同一行左侧 / 正上方允许的边缘容差。
    private const val SIDE_TOL = 2f

    // 圆盘「问」：笔尖落在行框附近也算命中。
    private const val CURSOR_PAD = 4f

    // 箭头：箭尖 12 点以内找目标；箭尖识别。
    private const val ARROW_REACH = 12f
    private const val ARROW_HEAD_JOIN = 8f
    private const val ARROW_BARB_MAX = 48f
    private const val ARROW_LEG_MAX = 48f
    private const val ARROW_SHAFT_MIN = 12f
    private const val ARROW_TURN_DEG = 125f

    // 封闭的圈。
    private const val LOOP_MIN_SIZE = 4f
    private const val LOOP_MIN_AREA = 16f
    private const val LOOP_CLOSE_MIN = 8f
    private const val LOOP_CLOSE_RATIO = 0.25f

    // ------------------------------------------------------------------ index

    /**
     * 编号命中表：本页所有可被 AI 指到的编号 → 外框。
     *
     * - 手写行：按 [Stroke.line] 归组，`L17` 为整行外框，`L17.k` 为该行第 k 组符号（按左右间隙切分）。
     *   只有正面、USER、钢笔笔迹参与（AI 圈画、荧光笔、背面草稿都不是手写行）。
     * - 物件：键为 [Obj.id]（app 已分配好 `F4`/`C1`/`P1` 之类编号）。
     * - 输出顺序确定：先按自然序排行号（L2 在 L10 前），再按 items 顺序排物件。
     */
    fun index(items: List<Item>): Map<String, Box> {
        val out = LinkedHashMap<String, Box>()
        for ((id, strokes) in linesOf(items)) {
            out[id] = unionOf(strokes.map { it.box })
            splitGroups(strokes).forEachIndexed { i, g -> out["$id.${i + 1}"] = g }
        }
        for (it in items) {
            if (it is Obj && it.side == Side.FRONT) out[it.id] = it.box
        }
        return out
    }

    // ------------------------------------------------------------------- pick

    /**
     * 判断指向：返回目标编号；返回 null 表示「都不符合，把最新这组笔迹本身当作问题」。
     *
     * [recent] 是最新这组笔迹（问题、圈、箭头、底线等）。规则按顺序套用，命中就停：
     * 1. 封闭的圈：圈内面积过半的目标（面积大者优先，其次覆盖率高者，再其次整行优先于符号组）。
     * 2. 箭头：箭尖 12 点以内最近的目标（同距离时更具体的符号组优先）。
     * 3. 底线或划线：线穿过的目标，或线正上方（紧贴）的目标。
     * 4. 写在旁边的字：同一行左侧最近的目标，或正上方最近一行的目标。
     * 5. 都不符合：null。
     *
     * [cursor] 非空时（圆盘点「问」）不套用上述规则：目标就是笔尖所在的那一行；
     * 笔尖在物件上时取该物件，否则取最近的线。
     *
     * [recent] 里的笔迹若已入库并带行号（同一批笔迹被 [line] 分到了某行），该行不参与指向，
     * 避免问题指向自己。
     */
    fun pick(items: List<Item>, recent: List<Stroke>, cursor: Pt? = null): String? {
        // A cursor has no layer identity, so its caller supplies the hit layer. For gestures,
        // infer it from the last front stroke before comparing any overlapping coordinates.
        val latest = recent.lastOrNull { it.side == Side.FRONT }
        if (cursor == null && latest == null) return null
        val layer = if (cursor != null) items else items.filter { it.seam == latest?.seam }
        val lines = linesOf(layer)
        val lineIds = lines.keys
        val idx = index(layer)
        if (cursor != null) return atCursor(idx, lineIds, cursor)
        val ink = recent.filter { it.side == Side.FRONT && it.seam == latest?.seam }

        val recentIds = HashSet<String>()
        for (s in ink) recentIds.add(s.id)
        val dirty = HashSet<String>()
        for ((id, ss) in lines) {
            for (s in ss) {
                if (s.id in recentIds) {
                    dirty.add(id)
                    break
                }
            }
        }
        val targets = LinkedHashMap<String, Box>()
        for ((id, box) in idx) {
            if (id in dirty) continue
            val base = groupBase(id, lineIds)
            if (base != null && base in dirty) continue
            targets[id] = box
        }
        if (targets.isEmpty()) return null

        // 1. 封闭的圈：圈内面积过半的目标。
        val loops = ink.filter { isClosedLoop(it) }
        if (loops.isNotEmpty()) {
            var bestId: String? = null
            var bestInter = 0f
            var bestCover = 0f
            var bestGroup = true
            for (loop in loops) {
                for ((id, box) in targets) {
                    val area = box.width * box.height
                    if (area <= 0f) continue
                    val inter = intersectionArea(loop.points, box)
                    if (inter <= 0.5f * area) continue
                    val cover = inter / area
                    val grp = groupBase(id, lineIds) != null
                    var take = false
                    val cur = bestId
                    if (cur == null) {
                        take = true
                    } else if (inter > bestInter + 1e-3f) {
                        take = true
                    } else if (abs(inter - bestInter) <= 1e-3f) {
                        if (cover > bestCover + 1e-4f) {
                            take = true
                        } else if (abs(cover - bestCover) <= 1e-4f) {
                            if (bestGroup && !grp) take = true
                            else if (bestGroup == grp && compareNatural(id, cur) < 0) take = true
                        }
                    }
                    if (take) {
                        bestId = id
                        bestInter = inter
                        bestCover = cover
                        bestGroup = grp
                    }
                }
            }
            if (bestId != null) return bestId
        }

        // 2. 箭头：箭尖 12 点以内最近的目标。
        val tips = arrowTips(ink)
        if (tips.isNotEmpty()) {
            var bestId: String? = null
            var bestDist = Float.MAX_VALUE
            var bestArea = Float.MAX_VALUE
            var bestGroup = true
            for (tip in tips) {
                for ((id, box) in targets) {
                    val d = pointBoxDistance(tip.x, tip.y, box)
                    if (d > ARROW_REACH) continue
                    val area = box.width * box.height
                    val grp = groupBase(id, lineIds) != null
                    var take = false
                    val cur = bestId
                    if (cur == null) {
                        take = true
                    } else if (d < bestDist - 1e-4f) {
                        take = true
                    } else if (abs(d - bestDist) <= 1e-4f) {
                        if (area < bestArea - 1e-4f) {
                            take = true
                        } else if (abs(area - bestArea) <= 1e-4f) {
                            if (bestGroup && !grp) take = true
                            else if (bestGroup == grp && compareNatural(id, cur) < 0) take = true
                        }
                    }
                    if (take) {
                        bestId = id
                        bestDist = d
                        bestArea = area
                        bestGroup = grp
                    }
                }
            }
            if (bestId != null) return bestId
        }

        // 3. 底线或划线：线穿过的目标，或线正上方（紧贴）的目标。
        var flatBest: String? = null
        var flatCross = false
        var flatScore = -1f
        var flatGap = Float.MAX_VALUE
        var flatArea = Float.MAX_VALUE
        var flatGroup = true
        for (s in ink) {
            val hb = s.box
            if (hb.width < FLAT_MIN_WIDTH || hb.width < FLAT_ASPECT * hb.height) continue
            for ((id, box) in targets) {
                if (box.width <= 0f) continue
                val ox = min(hb.right, box.right) - max(hb.left, box.left)
                if (ox <= 0f) continue
                if (ox < 0.5f * min(hb.width, box.width)) continue
                val crossed = hb.cy >= box.top && hb.cy <= box.bottom
                var above = false
                var gap = 0f
                if (!crossed && box.bottom <= hb.cy) {
                    gap = hb.top - box.bottom
                    val limit = max(UNDER_GAP_MIN, box.height * UNDER_GAP_RATIO)
                    if (gap >= -SIDE_TOL && gap <= limit) above = true
                }
                if (!crossed && !above) continue
                val score = ox / max(hb.width, box.width)
                val area = box.width * box.height
                val grp = groupBase(id, lineIds) != null
                var take = false
                val cur = flatBest
                if (cur == null) {
                    take = true
                } else if (crossed != flatCross) {
                    take = crossed
                } else if (score > flatScore + 1e-4f) {
                    take = true
                } else if (abs(score - flatScore) <= 1e-4f) {
                    if (gap < flatGap - 1e-3f) {
                        take = true
                    } else if (abs(gap - flatGap) <= 1e-3f) {
                        if (area < flatArea - 1e-3f) {
                            take = true
                        } else if (abs(area - flatArea) <= 1e-3f) {
                            if (flatGroup && !grp) take = true
                            else if (flatGroup == grp && compareNatural(id, cur) < 0) take = true
                        }
                    }
                }
                if (take) {
                    flatBest = id
                    flatCross = crossed
                    flatScore = score
                    flatGap = gap
                    flatArea = area
                    flatGroup = grp
                }
            }
        }
        if (flatBest != null) return flatBest

        // 4. 写在旁边的字：同一行左侧，或正上方一行。
        val r = unionOf(ink.map { it.box })
        var leftBest: String? = null
        var leftRight = -Float.MAX_VALUE
        var leftOv = 0f
        for ((id, box) in targets) {
            if (groupBase(id, lineIds) != null) continue
            if (box.right > r.left + SIDE_TOL) continue
            val ov = verticalOverlap(r, box)
            if (ov <= 0f) continue
            var take = false
            val cur = leftBest
            if (cur == null) {
                take = true
            } else if (box.right > leftRight + 1e-3f) {
                take = true
            } else if (abs(box.right - leftRight) <= 1e-3f) {
                if (ov > leftOv + 1e-4f) take = true
                else if (abs(ov - leftOv) <= 1e-4f && compareNatural(id, cur) < 0) take = true
            }
            if (take) {
                leftBest = id
                leftRight = box.right
                leftOv = ov
            }
        }
        if (leftBest != null) return leftBest

        val aboveLimit = max(ABOVE_GAP_MIN, r.height * ABOVE_GAP_RATIO)
        var aboveBest: String? = null
        var aboveGap = Float.MAX_VALUE
        var aboveOv = 0f
        for ((id, box) in targets) {
            if (groupBase(id, lineIds) != null) continue
            if (box.bottom > r.top + SIDE_TOL) continue
            val ox = min(r.right, box.right) - max(r.left, box.left)
            if (ox <= 0f) continue
            val gap = r.top - box.bottom
            if (gap > aboveLimit) continue
            var take = false
            val cur = aboveBest
            if (cur == null) {
                take = true
            } else if (gap < aboveGap - 1e-3f) {
                take = true
            } else if (abs(gap - aboveGap) <= 1e-3f) {
                if (ox > aboveOv + 1e-4f) take = true
                else if (abs(ox - aboveOv) <= 1e-4f && compareNatural(id, cur) < 0) take = true
            }
            if (take) {
                aboveBest = id
                aboveGap = gap
                aboveOv = ox
            }
        }
        return aboveBest
    }

    private fun atCursor(idx: Map<String, Box>, lineIds: Set<String>, cursor: Pt): String? {
        // 笔尖所在的那一行（行框放宽一点点也算）。
        var best: String? = null
        var bestArea = Float.MAX_VALUE
        for ((id, box) in idx) {
            if (id !in lineIds) continue
            if (!box.pad(CURSOR_PAD).contains(cursor.x, cursor.y)) continue
            val area = box.width * box.height
            val cur = best
            if (cur == null || area < bestArea - 1e-3f ||
                (abs(area - bestArea) <= 1e-3f && compareNatural(id, cur) < 0)
            ) {
                best = id
                bestArea = area
            }
        }
        if (best != null) return best
        // 笔尖在物件上。
        for ((id, box) in idx) {
            if (id in lineIds || groupBase(id, lineIds) != null) continue
            if (!box.contains(cursor.x, cursor.y)) continue
            val area = box.width * box.height
            val cur = best
            if (cur == null || area < bestArea - 1e-3f ||
                (abs(area - bestArea) <= 1e-3f && compareNatural(id, cur) < 0)
            ) {
                best = id
                bestArea = area
            }
        }
        if (best != null) return best
        // 都不在：取最近的一行。
        var bestD = Float.MAX_VALUE
        for ((id, box) in idx) {
            if (id !in lineIds) continue
            val d = pointBoxDistance(cursor.x, cursor.y, box)
            val cur = best
            if (cur == null || d < bestD - 1e-3f ||
                (abs(d - bestD) <= 1e-3f && compareNatural(id, cur) < 0)
            ) {
                best = id
                bestD = d
            }
        }
        return best
    }

    // ------------------------------------------------------------------- seam

    /**
     * 纸缝位置：从 [after] 往下找第一个不切断笔画的 y。
     *
     * 纸缝必须落在两行之间：落在某个正面物件（笔迹、公式、图等）的竖直范围内时，
     * 移到它下方再留 [SEAM_PAD] 的空隙，直到不再跨过任何物件。整行手写的合并外框
     * 也算障碍（分子分母之间不留缝）。返回值夹在 0..[PAGE_H]。
     */
    fun seam(items: List<Item>, after: Float): Float {
        val obstacles = ArrayList<Box>()
        val page = items.filter { it.side == Side.FRONT && it.seam == null }
        for (it in page) obstacles.add(it.box)
        for ((_, strokes) in linesOf(page)) obstacles.add(unionOf(strokes.map { it.box }))
        var y = if (after.isNaN()) 0f else after.coerceIn(0f, PAGE_H)
        var guard = obstacles.size + 2
        while (y < PAGE_H && guard-- > 0) {
            var next = y
            for (b in obstacles) if (b.top < y && y < b.bottom) next = max(next, b.bottom)
            if (next <= y) break
            y = min(PAGE_H, next + SEAM_PAD)
        }
        return y.coerceIn(0f, PAGE_H)
    }

    // ------------------------------------------------------------------ blank

    /**
     * 回答空位：在 [near] 旁边找一块 w×h 的空白，不推开任何已有内容。
     *
     * 先试紧贴目标四周的候选位（右、下、上、左，各自三种对齐，再四角），
     * 全部被占时整页逐带扫描找离 [near] 最近的空位；放不下（超出页面）返回 null。
     * 正面物件与 [near] 本身都算障碍，背面不算。
     */
    fun blank(items: List<Item>, near: Box, w: Float, h: Float): Box? {
        if (w.isNaN() || h.isNaN() || w <= 0f || h <= 0f || w > PAGE_W || h > PAGE_H) return null
        val obstacles = ArrayList<Box>(items.size + 1)
        for (it in items) if (it.side == Side.FRONT) obstacles.add(it.box)
        obstacles.add(near)

        val g = BLANK_GAP
        val right = near.right + g
        val left = near.left - g - w
        val below = near.bottom + g
        val above = near.top - g - h
        val midX = near.cx - w / 2f
        val midY = near.cy - h / 2f
        val candidates = arrayOf(
            Box(right, near.top, right + w, near.top + h),
            Box(right, midY, right + w, midY + h),
            Box(right, near.bottom - h, right + w, near.bottom),
            Box(near.left, below, near.left + w, below + h),
            Box(midX, below, midX + w, below + h),
            Box(near.right - w, below, near.right, below + h),
            Box(near.left, above, near.left + w, above + h),
            Box(midX, above, midX + w, above + h),
            Box(near.right - w, above, near.right, above + h),
            Box(left, near.top, left + w, near.top + h),
            Box(left, midY, left + w, midY + h),
            Box(left, near.bottom - h, left + w, near.bottom),
            Box(right, below, right + w, below + h),
            Box(left, below, left + w, below + h),
            Box(right, above, right + w, above + h),
            Box(left, above, left + w, above + h)
        )
        for (c in candidates) {
            if (inPage(c) && isFree(c, obstacles)) return c
        }
        return sweep(near, w, h, obstacles)
    }

    private fun sweep(near: Box, w: Float, h: Float, obstacles: List<Box>): Box? {
        val maxTop = PAGE_H - h
        val step = max(2f, min(8f, h / 2f))
        var best: Box? = null
        var bestScore = Float.MAX_VALUE
        val intervals = ArrayList<FloatArray>()
        var y = 0f
        while (true) {
            intervals.clear()
            for (o in obstacles) if (o.top < y + h && o.bottom > y) intervals.add(floatArrayOf(o.left, o.right))
            intervals.sortBy { it[0] }
            var cursor = 0f
            var bestX = Float.NaN
            var bestDx = Float.MAX_VALUE
            for (iv in intervals) {
                val l = iv[0]
                val r = iv[1]
                if (l > cursor) {
                    val hi = l - w
                    if (hi >= cursor) {
                        val x = near.left.coerceIn(cursor, hi)
                        val dx = abs(x - near.left)
                        if (dx < bestDx - 1e-4f) {
                            bestDx = dx
                            bestX = x
                        }
                    }
                }
                if (r > cursor) cursor = r
            }
            if (PAGE_W > cursor) {
                val hi = PAGE_W - w
                if (hi >= cursor) {
                    val x = near.left.coerceIn(cursor, hi)
                    val dx = abs(x - near.left)
                    if (dx < bestDx - 1e-4f) {
                        bestDx = dx
                        bestX = x
                    }
                }
            }
            if (!bestX.isNaN()) {
                val c = Box(bestX, y, bestX + w, y + h)
                val score = boxGap(near, c)
                if (best == null || score < bestScore - 1e-4f) {
                    bestScore = score
                    best = c
                }
            }
            if (y >= maxTop) break
            y = min(maxTop, y + step)
        }
        return best
    }

    // ------------------------------------------------------------------- line

    /**
     * 新笔迹的行号：能并进已有的行就返回那一行的编号，否则返回 [fresh]。
     *
     * 分行规则（總設計「編號」）：按笔迹的上下重叠和书写时间分行。
     * - 同一行 = 同一面、USER 钢笔笔迹、竖直方向重叠超过较矮者的一半、且书写时间相距不超过 [LINE_WINDOW_MS]。
     *   多条候选时取时间最近的，其次重叠最大的，再其次最近写的。
     * - 圈（封闭的圈，且圈住了已有笔迹）是指向手势不是手写，返回 ""（不入行）。
     * - 非 USER、非钢笔（荧光笔等）、背面草稿返回 ""；已有行号的笔迹原样返回。
     * - 稳定行号由 app 入库（写进 [Stroke.line]）；[fresh] 由 app 从「用过的编号不重用」的计数器给出。
     */
    fun line(items: List<Item>, stroke: Stroke, fresh: String): String {
        if (stroke.line.isNotBlank()) return stroke.line
        if (stroke.side != Side.FRONT || !isHandwriting(stroke)) return ""
        if (isClosedLoop(stroke) && enclosesInk(stroke, items)) return ""
        val box = stroke.box
        val raw = HashMap<String, MutableList<Stroke>>()
        for (it in items) {
            if (it !is Stroke || it.id == stroke.id || it.seam != stroke.seam) continue
            if (it.side != Side.FRONT || !isHandwriting(it) || it.line.isBlank()) continue
            raw.getOrPut(it.line) { ArrayList() }.add(it)
        }
        var bestId: String? = null
        var bestGap = Long.MAX_VALUE
        var bestOverlap = -1f
        var bestTime = Long.MIN_VALUE
        for (id in raw.keys.sortedWith(ID_ORDER)) {
            val ss = raw.getValue(id)
            val lb = unionOf(ss.map { it.box })
            val ov = verticalOverlap(box, lb)
            if (ov <= 0f) continue
            var minT = Long.MAX_VALUE
            var maxT = Long.MIN_VALUE
            for (s in ss) {
                if (s.started > 0L) {
                    if (s.started < minT) minT = s.started
                    if (s.started > maxT) maxT = s.started
                }
            }
            val gap = timeGap(stroke.started, minT, maxT)
            if (gap > LINE_WINDOW_MS) continue
            val better = bestId == null ||
                gap < bestGap ||
                (gap == bestGap && ov > bestOverlap) ||
                (gap == bestGap && ov == bestOverlap && maxT > bestTime)
            if (better) {
                bestId = id
                bestGap = gap
                bestOverlap = ov
                bestTime = maxT
            }
        }
        return bestId ?: fresh
    }

    // ------------------------------------------------------------- helpers

    private fun isHandwriting(s: Stroke): Boolean =
        s.author == Author.USER && s.brush.tool == Tool.PEN

    private fun linesOf(items: List<Item>): LinkedHashMap<String, MutableList<Stroke>> {
        val raw = HashMap<String, MutableList<Stroke>>()
        for (it in items) {
            if (it !is Stroke || it.side != Side.FRONT || !isHandwriting(it) || it.line.isBlank()) continue
            raw.getOrPut(it.line) { ArrayList() }.add(it)
        }
        val out = LinkedHashMap<String, MutableList<Stroke>>()
        for (id in raw.keys.sortedWith(ID_ORDER)) out[id] = raw.getValue(id)
        return out
    }

    private fun splitGroups(strokes: List<Stroke>): List<Box> {
        val sorted = strokes.sortedWith(compareBy({ it.box.left }, { it.box.top }, { it.id }))
        val heights = sorted.map { it.box.height }.sorted()
        val unit = heights[heights.size / 2]
        val gap = max(GROUP_GAP_MIN, unit * GROUP_GAP_RATIO)
        val out = ArrayList<Box>()
        var cur: Box? = null
        for (s in sorted) {
            val b = s.box
            val c = cur
            if (c == null) {
                cur = b
            } else if (b.left - c.right > gap) {
                out.add(c)
                cur = b
            } else {
                cur = c.union(b)
            }
        }
        if (cur != null) out.add(cur)
        return out
    }

    private fun enclosesInk(loop: Stroke, items: List<Item>): Boolean {
        val lb = loop.box
        for (it in items) {
            if (it !is Stroke || it.id == loop.id || it.seam != loop.seam) continue
            if (it.side != loop.side || !isHandwriting(it)) continue
            val b = it.box
            if (lb.width >= b.width && lb.height >= b.height && lb.contains(b.cx, b.cy)) return true
        }
        return false
    }

    private fun unionOf(boxes: List<Box>): Box {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        for (x in boxes) {
            l = min(l, x.left)
            t = min(t, x.top)
            r = max(r, x.right)
            b = max(b, x.bottom)
        }
        return Box(l, t, r, b)
    }

    /** 竖直重叠量；不到较矮者的一半算不重叠（返回 0）。 */
    private fun verticalOverlap(a: Box, b: Box): Float {
        val ov = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (ov <= 0f) return 0f
        val small = min(a.height, b.height)
        if (small <= 0f) return ov
        return if (ov >= 0.5f * small) ov else 0f
    }

    private fun timeGap(t: Long, minT: Long, maxT: Long): Long {
        if (t <= 0L || minT > maxT) return 0L
        return when {
            t < minT -> minT - t
            t > maxT -> t - maxT
            else -> 0L
        }
    }

    private fun groupBase(id: String, lineIds: Set<String>): String? {
        val dot = id.lastIndexOf('.')
        if (dot <= 0 || dot >= id.length - 1) return null
        val base = id.substring(0, dot)
        if (base !in lineIds) return null
        for (k in dot + 1 until id.length) if (!id[k].isDigit()) return null
        return base
    }

    /** 有正面积重叠（只是贴边不算）。 */
    private fun overlaps(a: Box, b: Box): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    private fun inPage(b: Box): Boolean =
        b.left >= 0f && b.top >= 0f && b.right <= PAGE_W && b.bottom <= PAGE_H

    private fun isFree(b: Box, obstacles: List<Box>): Boolean {
        for (o in obstacles) if (overlaps(b, o)) return false
        return true
    }

    private fun boxGap(a: Box, b: Box): Float {
        val dx = max(0f, max(a.left - b.right, b.left - a.right))
        val dy = max(0f, max(a.top - b.bottom, b.top - a.bottom))
        return sqrt(dx * dx + dy * dy)
    }

    private fun pointBoxDistance(x: Float, y: Float, b: Box): Float {
        val dx = max(0f, max(b.left - x, x - b.right))
        val dy = max(0f, max(b.top - y, y - b.bottom))
        return sqrt(dx * dx + dy * dy)
    }

    private fun dist(a: Pt, b: Pt): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    private fun pathLength(pts: List<Pt>): Float {
        var s = 0f
        for (i in 1 until pts.size) s += dist(pts[i - 1], pts[i])
        return s
    }

    private fun turnDeg(a: Pt, b: Pt, c: Pt): Float {
        val ux = b.x - a.x
        val uy = b.y - a.y
        val vx = c.x - b.x
        val vy = c.y - b.y
        val lu = sqrt(ux * ux + uy * uy)
        val lv = sqrt(vx * vx + vy * vy)
        if (lu <= 1e-6f || lv <= 1e-6f) return 0f
        val cos = ((ux * vx + uy * vy) / (lu * lv)).coerceIn(-1f, 1f)
        return acos(cos) * 180f / 3.1415927f
    }

    private fun isClosedLoop(s: Stroke): Boolean {
        val pts = s.points
        if (pts.size < 4) return false
        val b = s.box
        if (b.width < LOOP_MIN_SIZE || b.height < LOOP_MIN_SIZE) return false
        val closeTol = max(LOOP_CLOSE_MIN, LOOP_CLOSE_RATIO * min(b.width, b.height))
        if (dist(pts.first(), pts.last()) > closeTol) return false
        return abs(polygonArea(pts)) >= LOOP_MIN_AREA
    }

    private fun arrowTips(strokes: List<Stroke>): List<Pt> {
        val tips = ArrayList<Pt>()
        // (a) 多笔箭头：箭杆端点附近有两支短笔（箭头两翼）。
        for (s in strokes) {
            if (pathLength(s.points) < ARROW_SHAFT_MIN) continue
            val ends = arrayOf(s.points.first(), s.points.last())
            for (e in ends) {
                var barbs = 0
                for (t in strokes) {
                    if (t === s) continue
                    val tp = t.points
                    if (dist(tp.first(), e) <= ARROW_HEAD_JOIN || dist(tp.last(), e) <= ARROW_HEAD_JOIN) {
                        if (pathLength(tp) <= ARROW_BARB_MAX) barbs++
                    }
                }
                if (barbs >= 2) tips.add(e)
            }
        }
        // (b) 单笔箭头：靠近一端有急转折，折点就是箭尖。
        for (s in strokes) {
            val pts = s.points
            val n = pts.size
            if (n < 3) continue
            val cum = FloatArray(n)
            for (i in 1 until n) cum[i] = cum[i - 1] + dist(pts[i - 1], pts[i])
            val total = cum[n - 1]
            if (total < ARROW_SHAFT_MIN) continue
            for (i in 1 until n - 1) {
                val before = cum[i]
                val after = total - cum[i]
                val nearEnd = after <= ARROW_LEG_MAX && before >= ARROW_SHAFT_MIN
                val nearStart = before <= ARROW_LEG_MAX && after >= ARROW_SHAFT_MIN
                if (!nearEnd && !nearStart) continue
                if (min(before, after) < 3f) continue
                if (turnDeg(pts[i - 1], pts[i], pts[i + 1]) < ARROW_TURN_DEG) continue
                tips.add(pts[i])
            }
        }
        return tips
    }

    private fun polygonArea(points: List<Pt>): Float {
        if (points.size < 3) return 0f
        var s = 0f
        var j = points.size - 1
        for (i in points.indices) {
            s += points[j].x * points[i].y - points[i].x * points[j].y
            j = i
        }
        return abs(s) / 2f
    }

    /** 笔迹多边形与轴对齐外框的相交面积（Sutherland–Hodgman 裁剪后求面积）。 */
    private fun intersectionArea(points: List<Pt>, box: Box): Float {
        if (points.size < 3) return 0f
        var poly: List<FloatArray> = ArrayList<FloatArray>(points.size).also { list ->
            for (p in points) list.add(floatArrayOf(p.x, p.y))
        }
        poly = clip(poly, 0, box.left, true)
        poly = clip(poly, 0, box.right, false)
        poly = clip(poly, 1, box.top, true)
        poly = clip(poly, 1, box.bottom, false)
        if (poly.size < 3) return 0f
        var s = 0f
        var j = poly.size - 1
        for (i in poly.indices) {
            s += poly[j][0] * poly[i][1] - poly[i][0] * poly[j][1]
            j = i
        }
        return abs(s) / 2f
    }

    private fun clip(poly: List<FloatArray>, axis: Int, bound: Float, keepGreater: Boolean): ArrayList<FloatArray> {
        val out = ArrayList<FloatArray>(poly.size + 2)
        if (poly.isEmpty()) return out
        var prev = poly[poly.size - 1]
        var prevIn = if (keepGreater) prev[axis] >= bound else prev[axis] <= bound
        for (cur in poly) {
            val curIn = if (keepGreater) cur[axis] >= bound else cur[axis] <= bound
            if (curIn != prevIn) {
                val denom = cur[axis] - prev[axis]
                val t = if (abs(denom) < 1e-9f) 0f else (bound - prev[axis]) / denom
                val p = floatArrayOf(prev[0] + (cur[0] - prev[0]) * t, prev[1] + (cur[1] - prev[1]) * t)
                p[axis] = bound
                out.add(p)
            }
            if (curIn) out.add(cur)
            prev = cur
            prevIn = curIn
        }
        return out
    }

    private val ID_ORDER = Comparator<String> { a, b -> compareNatural(a, b) }

    /** 自然序：L2 在 L10 前，L2 在 L2.1 前。 */
    private fun compareNatural(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i
                while (i < a.length && a[i].isDigit()) i++
                val sj = j
                while (j < b.length && b[j].isDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                if (ca != cb) return ca.compareTo(cb)
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
