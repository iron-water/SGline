package sgline.app.notes

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import sgline.scene.Pt
import sgline.scene.Stroke

/**
 * 筆形相似度：手寫搜尋沒有識別模型時，用形狀特徵比較兩組筆跡（[Notes.search] 的手寫部分）。
 *
 * 只看形狀，不看位置、大小、筆順與筆畫數：
 * 1. 每條筆畫按弧長均勻重採樣（[RESAMPLE] 點），單點筆畫重複該點。
 * 2. 整組筆跡的外框映射到單位方框（寬或高為 0 時壓到中線 0.5），
 *    因此縮放、平移與非等比書寫都會被吸收。
 * 3. 兩組特徵：
 *    - 方向直方圖：相鄰採樣點的方向（不分正反，4 格：0°、45°、90°、135° 為中心），按段長加權。
 *    - 佔用網格：4×4 格，按落入的採樣點數加權。
 * 4. 相似度 = 兩個直方圖交集（Σ min）的平均，範圍 0..1。
 *
 * 橫線與直線、`x` 與 `+` 這類佔位相近但方向不同的形狀會被分開；
 * 同一形狀寫大寫小、寫歪、筆畫順序不同都仍然高分。
 * 這是離線的形狀比對，不是文字辨識：結果只說「像不像」，不說「是什麼字」。
 */
internal object InkShape {

    /** 相似度門檻：兩組筆跡的 [similarity] 達到它才算筆形命中。 */
    const val THRESHOLD = 0.62f

    /** 每條筆畫重採樣的點數。 */
    private const val RESAMPLE = 12

    /** 方向直方圖格數（0..π 以 45° 為一格，角度四捨五入到最近的格）。 */
    private const val DIR_BINS = 4

    /** 佔用網格的邊長（4×4）。 */
    private const val GRID = 4

    private const val EPS = 1e-4f

    /** 已重採樣的筆跡組；建一次可與多個查詢比較。 */
    class Shape internal constructor(internal val strokes: List<FloatArray>)

    /** 把筆跡重採樣成 [Shape]；沒有任何點時回傳 null。 */
    fun shape(strokes: List<Stroke>): Shape? {
        val out = ArrayList<FloatArray>(strokes.size)
        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            out.add(resample(stroke.points))
        }
        return if (out.isEmpty()) null else Shape(out)
    }

    /** 把多組已採樣的筆跡合成一組（用於候選行的連續符號組窗口）。 */
    fun merge(parts: List<Shape>): Shape? {
        val out = ArrayList<FloatArray>()
        for (part in parts) out.addAll(part.strokes)
        return if (out.isEmpty()) null else Shape(out)
    }

    /** 便捷入口：兩組原始筆跡直接比較。 */
    fun similarity(query: List<Stroke>, candidate: List<Stroke>): Float {
        val a = shape(query) ?: return 0f
        val b = shape(candidate) ?: return 0f
        return similarity(a, b)
    }

    /** 比較兩組已採樣的筆跡，回傳 0..1。 */
    fun similarity(a: Shape, b: Shape): Float {
        val fa = features(a) ?: return 0f
        val fb = features(b) ?: return 0f
        val dir = if (!fa.directed && !fb.directed) 1f else overlap(fa.directions, fb.directions)
        return 0.5f * dir + 0.5f * overlap(fa.grid, fb.grid)
    }

    private class Features(val directions: FloatArray, val grid: FloatArray, val directed: Boolean)

    private fun features(shape: Shape): Features? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var count = 0
        for (stroke in shape.strokes) {
            var i = 0
            while (i < stroke.size) {
                val x = stroke[i]
                val y = stroke[i + 1]
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                count++
                i += 2
            }
        }
        if (count == 0) return null
        val width = maxX - minX
        val height = maxY - minY
        val sx = if (width > EPS) 1f / width else 0f
        val sy = if (height > EPS) 1f / height else 0f

        val directions = FloatArray(DIR_BINS)
        val grid = FloatArray(GRID * GRID)
        var totalLength = 0f

        for (stroke in shape.strokes) {
            val n = stroke.size / 2
            var previousX = if (sx > 0f) (stroke[0] - minX) * sx else 0.5f
            var previousY = if (sy > 0f) (stroke[1] - minY) * sy else 0.5f
            grid[cell(previousY) * GRID + cell(previousX)] += 1f
            for (i in 1 until n) {
                val x = if (sx > 0f) (stroke[i * 2] - minX) * sx else 0.5f
                val y = if (sy > 0f) (stroke[i * 2 + 1] - minY) * sy else 0.5f
                grid[cell(y) * GRID + cell(x)] += 1f
                val dx = x - previousX
                val dy = y - previousY
                val length = hypot(dx, dy)
                if (length > EPS) {
                    var angle = atan2(dy, dx)
                    if (angle < 0f) angle += PI.toFloat()
                    val bin = ((angle / (PI.toFloat() / DIR_BINS)).roundToInt()) % DIR_BINS
                    directions[bin] += length
                    totalLength += length
                }
                previousX = x
                previousY = y
            }
        }
        if (totalLength > 0f) {
            for (i in directions.indices) directions[i] /= totalLength
        }
        var total = 0f
        for (v in grid) total += v
        if (total > 0f) {
            for (i in grid.indices) grid[i] /= total
        }
        return Features(directions, grid, totalLength > 0f)
    }

    private fun cell(value: Float): Int = (value * GRID).toInt().coerceIn(0, GRID - 1)

    private fun overlap(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += minOf(a[i], b[i])
        return sum
    }

    private fun resample(points: List<Pt>): FloatArray {
        val out = FloatArray(RESAMPLE * 2)
        if (points.size == 1) {
            repeat(RESAMPLE) { k ->
                out[k * 2] = points[0].x
                out[k * 2 + 1] = points[0].y
            }
            return out
        }
        val cumulative = FloatArray(points.size)
        for (i in 1 until points.size) {
            cumulative[i] = cumulative[i - 1] + hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        val total = cumulative[points.size - 1]
        if (total <= EPS) {
            repeat(RESAMPLE) { k ->
                out[k * 2] = points[0].x
                out[k * 2 + 1] = points[0].y
            }
            return out
        }
        var j = 0
        for (k in 0 until RESAMPLE) {
            val target = total * k / (RESAMPLE - 1)
            while (j < points.size - 2 && cumulative[j + 1] < target) j++
            val span = cumulative[j + 1] - cumulative[j]
            val t = if (span <= EPS) 0f else ((target - cumulative[j]) / span).coerceIn(0f, 1f)
            out[k * 2] = points[j].x + (points[j + 1].x - points[j].x) * t
            out[k * 2 + 1] = points[j].y + (points[j + 1].y - points[j].y) * t
        }
        return out
    }
}
