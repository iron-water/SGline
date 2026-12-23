package sgline.scene

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A-edit：擦除、套索、移動/複製與逆編輯。
 *
 * 全部是純函數，不改動輸入；座標都是頁面 pt（[PAGE_W]×[PAGE_H]）。
 * 這裡只算出 [Edit] 或選取結果；套用、落盤（PageLog）與撤銷歷史棧由 app 與總控負責。
 *
 * 擦除半徑固定為 [ERASER_RADIUS]；墨跡邊緣（[Stroke.brush] 寬度的一半）碰到橡皮
 * 圓盤即算命中（與 v1 的 eraserSize = 16 一致）。
 */
object Editing {

    /** 橡皮半徑（pt，頁面座標）；掃過的膠囊 = 路徑線段外擴此半徑。 */
    const val ERASER_RADIUS = 8f

    /** [Edit.action]：擦除（整筆或局部）。 */
    const val ACTION_ERASE = "erase"

    /** [Edit.action]：平移既有內容。 */
    const val ACTION_MOVE = "move"

    /** [Edit.action]：複製出帶新編號的內容。 */
    const val ACTION_COPY = "copy"

    /** [Edit.action]：[inverse] 產生的還原交易。 */
    const val ACTION_UNDO = "undo"

    /** 頁面邊界容差：平移的浮點加減不該讓貼邊內容被誤拒。 */
    private const val PAGE_EPS = 0.01f

    /** 沿筆畫參數 t 的擦除區間窄於此值時只算切點，不切分。 */
    private const val MIN_CUT = 1e-4

    private const val EPS = 1e-9
    private const val REACH_EPS = 1e-6

    /** [items] is the current side including collapsed strips. An edit never touches another anchor. */
    fun toggleSeam(items: List<Item>, seam: Float): Edit {
        val strip = items.filter { it.seam == seam }
        val fold = strip.any { !it.folded }
        return Edit(put = strip.map {
            when (it) {
                is Stroke -> it.copy(folded = fold)
                is Obj -> it.copy(folded = fold)
            }
        }, action = "fold")
    }

    // ---------------------------------------------------------------- erase

    /**
     * 沿橡皮軌跡 [path] 擦除。
     *
     * - `partial = false`（整筆擦）：被軌跡碰到（距離 ≤ [ERASER_RADIUS] + 筆寬一半）
     *   的 [Stroke] 整個移除；[Obj] 的框被橡皮圓盤碰到也整個移除。
     * - `partial = true`（局部擦）：只切 [Stroke]；被擦掉的段落由 [fresh] 產生新編號
     *   的 [Stroke] 保留（筆刷、作者、面、問答、行號、開始時間原樣沿用）；少於 2 點的
     *   碎屑直接丟掉，整筆被蓋掉就只移除不補。[Obj] 不能被切開，局部擦不動它。
     *
     * 沒有碰到任何東西時回傳空的 [Edit]（不呼叫 [fresh]）。
     */
    fun erase(items: List<Item>, path: List<Pt>, partial: Boolean, fresh: () -> String): Edit {
        if (items.isEmpty() || path.isEmpty()) return Edit(action = ACTION_ERASE)
        val eraser = EraserPath(path)
        val remove = ArrayList<String>()
        val put = ArrayList<Item>()
        for (item in items) {
            when (item) {
                is Stroke -> {
                    val reach = ERASER_RADIUS + item.brush.width / 2f
                    if (!eraser.nearPoints(item.points, reach.toDouble())) continue
                    if (partial) {
                        splitPartial(item, eraser, reach.toDouble(), fresh, remove, put)
                    } else if (strokeHit(item.points, eraser, reach.toDouble())) {
                        remove.add(item.id)
                    }
                }
                is Obj -> {
                    if (!partial && eraser.hitsBox(item.box, ERASER_RADIUS.toDouble())) remove.add(item.id)
                }
            }
        }
        return Edit(put = put, remove = remove, action = ACTION_ERASE)
    }

    private fun strokeHit(points: List<Pt>, eraser: EraserPath, reach: Double): Boolean {
        if (points.size == 1) return eraser.pointHit(points[0], reach)
        for (i in 0 until points.size - 1) {
            if (rawCuts(points[i], points[i + 1], eraser, reach) != null) return true
        }
        return false
    }

    private fun splitPartial(stroke: Stroke, eraser: EraserPath, reach: Double, fresh: () -> String,
                             remove: MutableList<String>, put: MutableList<Item>) {
        val pts = stroke.points
        if (pts.size == 1) {
            if (eraser.pointHit(pts[0], reach)) remove.add(stroke.id)
            return
        }
        val cuts = arrayOfNulls<List<DoubleArray>>(pts.size - 1)
        var any = false
        for (i in 0 until pts.size - 1) {
            val raw = rawCuts(pts[i], pts[i + 1], eraser, reach) ?: continue
            val merged = mergeCuts(raw) ?: continue
            cuts[i] = merged
            any = true
        }
        if (!any) return
        val pieces = splitPieces(pts, cuts)
        remove.add(stroke.id)
        for (piece in pieces) {
            put.add(stroke.copy(id = fresh(), points = piece))
        }
    }

    /** 筆畫段 a→b 被整條橡皮路徑擦到的參數區間；完全沒相交回傳 null。 */
    private fun rawCuts(a: Pt, b: Pt, eraser: EraserPath, reach: Double): List<DoubleArray>? {
        val loX = min(a.x, b.x).toDouble() - reach
        val hiX = max(a.x, b.x).toDouble() + reach
        val loY = min(a.y, b.y).toDouble() - reach
        val hiY = max(a.y, b.y).toDouble() + reach
        var out: ArrayList<DoubleArray>? = null
        for (seg in eraser.segments) {
            if (seg.maxX < loX || seg.minX > hiX || seg.maxY < loY || seg.minY > hiY) continue
            val iv = seg.interval(a, b, reach) ?: continue
            if (out == null) out = ArrayList(2)
            out.add(iv)
        }
        return out
    }

    /** 合併同一筆畫段上的多段擦除區間（不同橡皮線段可能各擦到一處），丟掉只有切點的。 */
    private fun mergeCuts(raw: List<DoubleArray>): List<DoubleArray>? {
        if (raw.isEmpty()) return null
        val sorted = raw.sortedBy { it[0] }
        val merged = ArrayList<DoubleArray>(sorted.size)
        var lo = sorted[0][0]
        var hi = sorted[0][1]
        for (i in 1 until sorted.size) {
            val iv = sorted[i]
            if (iv[0] <= hi + EPS) {
                if (iv[1] > hi) hi = iv[1]
            } else {
                merged.add(doubleArrayOf(lo, hi))
                lo = iv[0]
                hi = iv[1]
            }
        }
        merged.add(doubleArrayOf(lo, hi))
        val kept = ArrayList<DoubleArray>(merged.size)
        for (iv in merged) if (iv[1] - iv[0] > MIN_CUT) kept.add(iv)
        return if (kept.isEmpty()) null else kept
    }

    /** 依每段擦除區間把筆畫切成留下來的段落（每段至少 2 點）。 */
    private fun splitPieces(pts: List<Pt>, cuts: Array<List<DoubleArray>?>): List<List<Pt>> {
        val pieces = ArrayList<List<Pt>>()
        var current = ArrayList<Pt>()
        fun push(p: Pt) {
            val last = current.lastOrNull()
            if (last == null || last.x != p.x || last.y != p.y) current.add(p)
        }
        fun flush() {
            if (current.size >= 2) pieces.add(current)
            current = ArrayList()
        }
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val segCuts = cuts[i]
            if (segCuts.isNullOrEmpty()) {
                push(a)
                push(b)
                continue
            }
            var cursor = 0.0
            for (iv in segCuts) {
                val c0 = iv[0]
                val c1 = iv[1]
                if (c0 > cursor + EPS) {
                    push(lerp(a, b, cursor))
                    push(lerp(a, b, c0))
                }
                flush()
                if (c1 > cursor) cursor = c1
            }
            if (cursor < 1.0 - EPS) {
                push(lerp(a, b, cursor))
                push(b)
            }
        }
        flush()
        return pieces
    }

    private fun lerp(a: Pt, b: Pt, t: Double): Pt {
        if (t <= 1e-9) return a
        if (t >= 1.0 - 1e-9) return b
        return Pt(
            x = (a.x + (b.x - a.x) * t).toFloat(),
            y = (a.y + (b.y - a.y) * t).toFloat(),
            pressure = (a.pressure + (b.pressure - a.pressure) * t).toFloat(),
            tilt = (a.tilt + (b.tilt - a.tilt) * t).toFloat(),
            ms = (a.ms + (b.ms - a.ms) * t).toInt()
        )
    }

    // ---------------------------------------------------------------- lasso

    /**
     * 套索選取：回傳 [path] 多邊形圈到的 items（保留輸入順序）。
     *
     * - [Stroke]：多於 3 點時要超過一半的點在多邊形內；3 點以下（點、短劃）任一點在內即可。
     * - [Obj]：框中心在多邊形內，或四個角有至少三個在內。
     * - 少於 3 點形成不了多邊形，一律不選。
     */
    fun lasso(items: List<Item>, path: List<Pt>): List<Item> {
        if (path.size < 3) return emptyList()
        return items.filter { item ->
            when (item) {
                is Stroke -> {
                    val inside = item.points.count { contains(path, it.x, it.y) }
                    if (item.points.size <= 3) inside > 0 else inside * 2 > item.points.size
                }
                is Obj -> insideBox(item.box, path)
            }
        }
    }

    private fun insideBox(box: Box, poly: List<Pt>): Boolean {
        if (contains(poly, box.cx, box.cy)) return true
        var corners = 0
        if (contains(poly, box.left, box.top)) corners++
        if (contains(poly, box.right, box.top)) corners++
        if (contains(poly, box.right, box.bottom)) corners++
        if (contains(poly, box.left, box.bottom)) corners++
        return corners >= 3
    }

    /** Even-odd 射線法；多邊形自動閉合（最後一點連回第一點）。 */
    private fun contains(poly: List<Pt>, x: Float, y: Float): Boolean {
        val px = x.toDouble()
        val py = y.toDouble()
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val xi = poly[i].x.toDouble()
            val yi = poly[i].y.toDouble()
            val xj = poly[j].x.toDouble()
            val yj = poly[j].y.toDouble()
            if ((yi > py) != (yj > py)) {
                val crossX = (xj - xi) * (py - yi) / (yj - yi) + xi
                if (px < crossX) inside = !inside
            }
            j = i
        }
        return inside
    }

    // ----------------------------------------------------------- move / copy

    /**
     * 平移 [items] 並回傳一個 [Edit]。
     *
     * - `fresh == null`：移動。put 是平移後的同編號版本，remove 是原編號。
     * - `fresh != null`：複製。原內容不動（remove 為空），put 是 [fresh] 逐個給新編號的
     *   平移副本。
     * - 任何一項平移後會超出有限 A4（[Stroke] 看點座標、[Obj] 看框，與 v1 相同），
     *   整筆交易拒絕，回傳空的 [Edit]（action 仍標明 move/copy），不呼叫 [fresh]。
     * - [Obj] 的 [Obj.seam] 跟著 dy 走。移動零位移（且非複製）是 no-op。
     */
    fun move(items: List<Item>, dx: Float, dy: Float, fresh: (() -> String)? = null): Edit =
        moveItems(items, dx, dy, fresh, insideLayer = false)

    /** Interactive selection stays in its original strip. Strip content can be taller than an A4 page. */
    fun moveInLayer(items: List<Item>, dx: Float, dy: Float, fresh: (() -> String)? = null): Edit =
        moveItems(items, dx, dy, fresh, insideLayer = true)

    private fun moveItems(items: List<Item>, dx: Float, dy: Float, fresh: (() -> String)?, insideLayer: Boolean): Edit {
        val action = if (fresh == null) ACTION_MOVE else ACTION_COPY
        if (items.isEmpty()) return Edit(action = action)
        if (fresh == null && dx == 0f && dy == 0f) return Edit(action = action)
        val translated = items.map { translate(it, dx, dy, insideLayer) }
        if (translated.any { !insidePage(it, insideLayer) }) return Edit(action = action)
        if (fresh == null) return Edit(put = translated, remove = items.map { it.id }, action = action)
        return Edit(put = translated.map { withId(it, fresh()) }, action = action)
    }

    private fun translate(item: Item, dx: Float, dy: Float, insideLayer: Boolean): Item = when (item) {
        is Stroke -> item.copy(points = item.points.map { it.copy(x = it.x + dx, y = it.y + dy) })
        is Obj -> item.copy(box = item.box.translate(dx, dy), seam = if (insideLayer) item.seam else item.seam?.plus(dy))
    }

    private fun withId(item: Item, id: String): Item = when (item) {
        is Stroke -> item.copy(id = id)
        is Obj -> item.copy(id = id)
    }

    private fun insidePage(item: Item, insideLayer: Boolean): Boolean = when (item) {
        is Stroke -> item.points.all {
            it.x >= -PAGE_EPS && it.x <= PAGE_W + PAGE_EPS &&
                it.y >= (item.seam ?: 0f) - PAGE_EPS && it.y.isFinite() && (item.seam != null || it.y <= PAGE_H + PAGE_EPS)
        }
        is Obj -> {
            val seam = item.seam.takeIf { insideLayer }
            item.box.left >= -PAGE_EPS && item.box.top >= (seam ?: 0f) - PAGE_EPS &&
                item.box.right <= PAGE_W + PAGE_EPS && item.box.bottom.isFinite() &&
                (seam != null || item.box.bottom <= PAGE_H + PAGE_EPS)
        }
    }

    // -------------------------------------------------------------- inverse

    /**
     * 算 [edit] 的還原交易。[page] 是 **edit 套用前** 的頁面（撤銷時的正確用法：在送出
     * 交易的當下就用當時的 page 算好 inverse 存進歷史，事後對目前頁面 Page.apply(inverse)）。
     *
     * 還原內容：edit 動到的每個編號（put 的 id ∪ remove 的 id），若在 [page] 裡有舊版本
     * 就放回（put），edit 放進去的版本移除（remove）。因此 `page.apply(edit).apply(inverse)`
     * 會把每個編號對應的 Item 還原成 [page] 的樣子（品項順序因 Page.apply 一律追加到
     * 尾端而不保證相同，頁面依 id 比對）。
     *
     * [Edit.answer] 無法用 [Edit] 表達移除（問答紀錄只增不減），所以 inverse 的 answer
     * 固定為 null，answers 不會被還原交易改動。
     */
    fun inverse(page: Page, edit: Edit): Edit {
        val affected = LinkedHashSet<String>()
        for (item in edit.put) affected.add(item.id)
        for (id in edit.remove) affected.add(id)
        if (affected.isEmpty()) return Edit(action = ACTION_UNDO)
        val put = page.items.filter { it.id in affected }
        val remove = edit.put.map { it.id }.distinct()
        return Edit(put = put, remove = remove, action = ACTION_UNDO)
    }

    // ------------------------------------------------------------ geometry

    /** 橡皮軌跡：線段清單與外框；只有一點時是一條退化線段。 */
    private class EraserPath(points: List<Pt>) {
        val segments: List<Seg>
        val minX: Double
        val maxX: Double
        val minY: Double
        val maxY: Double

        init {
            val list = ArrayList<Seg>(max(1, points.size - 1))
            if (points.size == 1) {
                val p = points[0]
                val x = p.x.toDouble()
                val y = p.y.toDouble()
                list.add(Seg(x, y, x, y))
            } else {
                for (i in 0 until points.size - 1) {
                    val a = points[i]
                    val b = points[i + 1]
                    list.add(Seg(a.x.toDouble(), a.y.toDouble(), b.x.toDouble(), b.y.toDouble()))
                }
            }
            segments = list
            var lx = list[0].minX
            var hx = list[0].maxX
            var ly = list[0].minY
            var hy = list[0].maxY
            for (i in 1 until list.size) {
                val seg = list[i]
                if (seg.minX < lx) lx = seg.minX
                if (seg.maxX > hx) hx = seg.maxX
                if (seg.minY < ly) ly = seg.minY
                if (seg.maxY > hy) hy = seg.maxY
            }
            minX = lx
            maxX = hx
            minY = ly
            maxY = hy
        }

        /** 外框預篩：點集合外擴 reach 和軌跡外框沒交集就一定碰不到。 */
        fun nearPoints(points: List<Pt>, reach: Double): Boolean {
            var l = points[0].x.toDouble()
            var r = l
            var t = points[0].y.toDouble()
            var b = t
            for (i in 1 until points.size) {
                val x = points[i].x.toDouble()
                val y = points[i].y.toDouble()
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
            return !(r + reach < minX || l - reach > maxX || b + reach < minY || t - reach > maxY)
        }

        fun pointHit(p: Pt, reach: Double): Boolean {
            val x = p.x.toDouble()
            val y = p.y.toDouble()
            if (x + reach < minX || x - reach > maxX || y + reach < minY || y - reach > maxY) return false
            for (seg in segments) {
                if (seg.distanceToPoint(x, y) <= reach + REACH_EPS) return true
            }
            return false
        }

        fun hitsBox(box: Box, reach: Double): Boolean {
            val l = box.left.toDouble()
            val t = box.top.toDouble()
            val r = box.right.toDouble()
            val b = box.bottom.toDouble()
            if (r + reach < minX || l - reach > maxX || b + reach < minY || t - reach > maxY) return false
            for (seg in segments) {
                if (seg.maxX < l - reach || seg.minX > r + reach || seg.maxY < t - reach || seg.minY > b + reach) continue
                if (seg.distanceToBox(box) <= reach + REACH_EPS) return true
            }
            return false
        }

        /** 一條橡皮線段。 */
        class Seg(val cx: Double, val cy: Double, val dx: Double, val dy: Double) {
            val minX = min(cx, dx)
            val maxX = max(cx, dx)
            val minY = min(cy, dy)
            val maxY = max(cy, dy)

            fun distanceToPoint(px: Double, py: Double): Double = pointSegmentDistance(px, py, cx, cy, dx, dy)

            /**
             * 筆畫段 a→b 上被本橡皮線段（圓角膠囊）覆蓋的參數 t 區間 [lo, hi] ⊆ [0,1]；
             * 沒碰到回傳 null。到線段的距離是凸函數，所以解集必為單一區間。
             */
            fun interval(a: Pt, b: Pt, reach: Double): DoubleArray? {
                val ax = a.x.toDouble()
                val ay = a.y.toDouble()
                val vx = b.x.toDouble() - ax
                val vy = b.y.toDouble() - ay
                val ux = dx - cx
                val uy = dy - cy
                val segLen2 = vx * vx + vy * vy
                val pathLen2 = ux * ux + uy * uy
                val r = reach + REACH_EPS
                if (segLen2 <= 1e-12) {
                    return if (pointSegmentDistance(ax, ay, cx, cy, dx, dy) <= r) doubleArrayOf(0.0, 1.0) else null
                }
                var lo = 1.0
                var hi = 0.0
                var any = false
                val atC = endpointInterval(ax, ay, vx, vy, segLen2, cx, cy, r)
                if (atC != null) {
                    lo = min(lo, atC[0])
                    hi = max(hi, atC[1])
                    any = true
                }
                val atD = endpointInterval(ax, ay, vx, vy, segLen2, dx, dy, r)
                if (atD != null) {
                    lo = min(lo, atD[0])
                    hi = max(hi, atD[1])
                    any = true
                }
                if (pathLen2 > 1e-12) {
                    val wx = ax - cx
                    val wy = ay - cy
                    // |cross(u, P(t)-C)| <= r·|u|：投影落在線段內部的垂距條件
                    val cross0 = ux * wy - uy * wx
                    val cross1 = ux * vy - uy * vx
                    val limit = r * sqrt(pathLen2)
                    val perp = linearInterval(cross0, cross1, -limit, limit)
                    if (perp != null) {
                        // 0 <= dot(P(t)-C, u) <= |u|²：最近點落在 CD 內部
                        val s0 = wx * ux + wy * uy
                        val s1 = vx * ux + vy * uy
                        val proj = linearInterval(s0, s1, 0.0, pathLen2)
                        if (proj != null) {
                            val lo2 = max(perp[0], proj[0])
                            val hi2 = min(perp[1], proj[1])
                            if (lo2 <= hi2) {
                                lo = min(lo, lo2)
                                hi = max(hi, hi2)
                                any = true
                            }
                        }
                    }
                }
                return if (any && lo <= hi) doubleArrayOf(lo, hi) else null
            }

            /** 本線段到矩形框的最短距離（相交為 0）。 */
            fun distanceToBox(box: Box): Double {
                val l = box.left.toDouble()
                val t = box.top.toDouble()
                val r = box.right.toDouble()
                val b = box.bottom.toDouble()
                if (boxContains(l, t, r, b, cx, cy) || boxContains(l, t, r, b, dx, dy)) return 0.0
                var best = segmentDistance(cx, cy, dx, dy, l, t, r, t)
                best = min(best, segmentDistance(cx, cy, dx, dy, r, t, r, b))
                best = min(best, segmentDistance(cx, cy, dx, dy, r, b, l, b))
                best = min(best, segmentDistance(cx, cy, dx, dy, l, b, l, t))
                return best
            }
        }
    }

    /** 以 (px,py) 為圓心、半徑 r 的圓與筆畫段 a→b 的交集參數區間。 */
    private fun endpointInterval(ax: Double, ay: Double, vx: Double, vy: Double, segLen2: Double,
                                 px: Double, py: Double, r: Double): DoubleArray? {
        val wx = ax - px
        val wy = ay - py
        val qb = wx * vx + wy * vy
        val qc = wx * wx + wy * wy - r * r
        val disc = qb * qb - segLen2 * qc
        if (disc < 0.0) return null
        val root = sqrt(disc)
        val t0 = (-qb - root) / segLen2
        val t1 = (-qb + root) / segLen2
        val lo = max(0.0, t0)
        val hi = min(1.0, t1)
        return if (lo <= hi) doubleArrayOf(lo, hi) else null
    }

    /** t ∈ [0,1] 中滿足 loBound <= a0 + a1·t <= hiBound 的區間。 */
    private fun linearInterval(a0: Double, a1: Double, loBound: Double, hiBound: Double): DoubleArray? {
        if (abs(a1) < 1e-12) {
            return if (a0 >= loBound - 1e-9 && a0 <= hiBound + 1e-9) doubleArrayOf(0.0, 1.0) else null
        }
        var t0 = (loBound - a0) / a1
        var t1 = (hiBound - a0) / a1
        if (t0 > t1) {
            val swap = t0
            t0 = t1
            t1 = swap
        }
        val lo = max(0.0, t0)
        val hi = min(1.0, t1)
        return if (lo <= hi) doubleArrayOf(lo, hi) else null
    }

    private fun boxContains(l: Double, t: Double, r: Double, b: Double, x: Double, y: Double): Boolean =
        x >= l && x <= r && y >= t && y <= b

    private fun pointSegmentDistance(px: Double, py: Double, cx: Double, cy: Double,
                                     dx: Double, dy: Double): Double {
        val ux = dx - cx
        val uy = dy - cy
        val len2 = ux * ux + uy * uy
        if (len2 <= 1e-18) return hypot(px - cx, py - cy)
        var t = ((px - cx) * ux + (py - cy) * uy) / len2
        if (t < 0.0) t = 0.0 else if (t > 1.0) t = 1.0
        val qx = cx + t * ux
        val qy = cy + t * uy
        return hypot(px - qx, py - qy)
    }

    private fun segmentDistance(ax: Double, ay: Double, bx: Double, by: Double,
                                cx: Double, cy: Double, dx: Double, dy: Double): Double {
        if (properCross(ax, ay, bx, by, cx, cy, dx, dy)) return 0.0
        return min(
            min(pointSegmentDistance(ax, ay, cx, cy, dx, dy), pointSegmentDistance(bx, by, cx, cy, dx, dy)),
            min(pointSegmentDistance(cx, cy, ax, ay, bx, by), pointSegmentDistance(dx, dy, ax, ay, bx, by))
        )
    }

    private fun properCross(ax: Double, ay: Double, bx: Double, by: Double,
                            cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        fun cross(ox: Double, oy: Double, px: Double, py: Double, qx: Double, qy: Double): Double =
            (px - ox) * (qy - oy) - (py - oy) * (qx - ox)
        val d1 = cross(ax, ay, bx, by, cx, cy)
        val d2 = cross(ax, ay, bx, by, dx, dy)
        val d3 = cross(cx, cy, dx, dy, ax, ay)
        val d4 = cross(cx, cy, dx, dy, bx, by)
        return ((d1 > 0.0 && d2 < 0.0) || (d1 < 0.0 && d2 > 0.0)) &&
            ((d3 > 0.0 && d4 < 0.0) || (d3 < 0.0 && d4 > 0.0))
    }
}
