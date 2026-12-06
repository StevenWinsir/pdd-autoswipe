package com.pddhelper.autoswipe.vision

import com.pddhelper.autoswipe.automation.popup.Bounds
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * "×"图标的截图模板比对（第 12 轮，交接书 2.12："先不引入 OpenCV，用简单的灰度模板比对在候选区域内做"）。纯函数，JVM 可测。
 *
 * 做法：在缩小后的灰度图上，只在候选区域（弹窗卡片右上角 / 卡片正下方 / 屏幕右上角）里滑窗，
 * 用若干尺寸、两种笔画粗细的"两条对角线"二值模板算归一化互相关（NCC）。二值模板的互相关只需累加"笔画上"的像素，
 * 窗口的和与平方和用积分图 O(1) 取得，所以整次比对是几千万次加法以内（真机几十毫秒）。
 *
 * 判定（全部满足才算）：
 * - 整个"×"的 |NCC| ≥ [MIN_SCORE]，且**两条对角线各自**的 NCC ≥ [MIN_DIAGONAL]、符号一致（排除单条斜线、"/"）；
 * - 窗口有足够对比度（标准差 ≥ [MIN_STD]，排除纯色区域）；
 * - 左右两侧相邻的同尺寸窗口都"安静"（标准差 < 窗口的 [QUIET_RATIO]），排除一行文字里形似"×"的字（如"义""文"）。
 * 取分数最高的一个。没有可信的命中返回 null（不确定就不点）。
 */
object CloseIconTemplate {
    const val MIN_SCORE = 0.55
    const val MIN_DIAGONAL = 0.35
    const val MIN_STD = 8.0
    const val QUIET_RATIO = 0.55

    /** "×"字形占屏宽的百分比范围（字形本身，不含外圈）。 */
    private val SIZE_PCT = listOf(2.2, 2.8, 3.5, 4.4, 5.5, 7.0)

    data class Hit(
        /** 屏幕像素中心点。 */
        val x: Double,
        val y: Double,
        /** 屏幕像素边长。 */
        val size: Double,
        val score: Double,
        /** 命中的是第几个候选区域（调用方按区域优先级排序）。 */
        val region: Int,
    ) {
        val box: Bounds get() = Bounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt() + 1, (y + size / 2).toInt() + 1)
    }

    /** 模板：两条对角线各自的像素偏移（窗口内的 y*size+x）。 */
    private class Template(val size: Int, val d1: IntArray, val d2: IntArray) {
        val on: Int get() = d1.size + d2.size
    }

    private val cache = HashMap<Long, Template>()

    @Synchronized
    private fun template(size: Int, thick: Int): Template = cache.getOrPut(size.toLong() * 1000 + thick) {
        val margin = (size * 0.12).roundToInt()
        val a = HashSet<Int>()
        val b = HashSet<Int>()
        val n = size - 2 * margin
        for (k in 0 until n) {
            for (t in -(thick / 2)..(thick - 1 - thick / 2)) {
                val x1 = margin + k + t
                val y = margin + k
                if (x1 in 0 until size) a += y * size + x1
                val x2 = size - 1 - margin - k + t
                if (x2 in 0 until size) b += y * size + x2
            }
        }
        // 交叉点两条线都算，会让中心权重偏大；从第二条里去掉重合的像素
        b.removeAll(a)
        Template(size, a.toIntArray(), b.toIntArray())
    }

    /**
     * @param regions 候选区域（屏幕像素），按优先级排列。
     * @param screenW 屏幕宽（像素），用来换算模板尺寸。
     */
    fun find(img: GrayImage, regions: List<Bounds>, screenW: Int): Hit? {
        if (regions.isEmpty() || screenW <= 0) return null
        val integ = Integral(img)
        var best: Hit? = null
        val sizes = SIZE_PCT.map { (screenW * it / 100.0 / img.scale).roundToInt() }.filter { it >= 7 }.distinct()
        for ((ri, r) in regions.withIndex()) {
            val x0 = (r.left / img.scale).toInt().coerceIn(0, img.width - 1)
            val y0 = (r.top / img.scale).toInt().coerceIn(0, img.height - 1)
            val x1 = (r.right / img.scale).toInt().coerceIn(0, img.width)
            val y1 = (r.bottom / img.scale).toInt().coerceIn(0, img.height)
            for (size in sizes) {
                if (x1 - x0 < size || y1 - y0 < size) continue
                val step = if (size >= 18) 2 else 1
                val thicks = listOf(maxOf(1, (size * 0.09).roundToInt()), maxOf(2, (size * 0.16).roundToInt())).distinct()
                for (thick in thicks) {
                    val t = template(size, thick)
                    var y = y0
                    while (y + size <= y1) {
                        var x = x0
                        while (x + size <= x1) {
                            val s = score(img, integ, t, x, y)
                            if (s != null && s > (best?.score ?: 0.0)) {
                                if (quietSides(integ, x, y, size, img.width)) {
                                    val c = img.scale
                                    best = Hit((x + size / 2.0) * c, (y + size / 2.0) * c, size * c, s, ri)
                                }
                            }
                            x += step
                        }
                        y += step
                    }
                }
            }
            // 高优先级区域里已有可信命中就不看后面的区域
            if (best != null) return best
        }
        return best
    }

    /** NCC 分数；不满足对比度/对角线条件时为 null。 */
    private fun score(img: GrayImage, integ: Integral, t: Template, x: Int, y: Int): Double? {
        val size = t.size
        val n = (size * size).toDouble()
        val sum = integ.sum(x, y, size, size)
        val sq = integ.sq(x, y, size, size)
        val varSum = sq - sum * sum / n
        if (varSum <= 0) return null
        if (sqrt(varSum / n) < MIN_STD) return null
        val w = img.width
        val px = img.pixels
        var s1 = 0.0
        for (o in t.d1) s1 += px[(y + o / size) * w + x + o % size]
        var s2 = 0.0
        for (o in t.d2) s2 += px[(y + o / size) * w + x + o % size]
        val all = ncc(s1 + s2, t.on, sum, n, varSum)
        if (abs(all) < MIN_SCORE) return null
        val a = ncc(s1, t.d1.size, sum, n, varSum)
        val b = ncc(s2, t.d2.size, sum, n, varSum)
        if (abs(a) < MIN_DIAGONAL || abs(b) < MIN_DIAGONAL || (a > 0) != (b > 0) || (a > 0) != (all > 0)) return null
        return abs(all)
    }

    /** 二值模板（on 像素 = 1）与窗口的 NCC：Σ(T−mT)(I−mI) / √(Σ(T−mT)² · Σ(I−mI)²)。 */
    private fun ncc(onSum: Double, on: Int, sum: Double, n: Double, varSum: Double): Double {
        val mT = on / n
        val cross = onSum - mT * sum
        val varT = on * (1 - mT)
        return if (varT <= 0) 0.0 else cross / sqrt(varT * varSum)
    }

    /**
     * 左右两侧隔一个窗口的同尺寸窗口都安静（出图的一侧算安静）。隔开一格是为了跳过"圆圈里的×"的外圈
     * （圈的直径约是字形的 2 倍）；文字的字间距远小于一个字宽，隔一格仍是别的字，照样不安静。
     */
    private fun quietSides(integ: Integral, x: Int, y: Int, size: Int, w: Int): Boolean {
        val own = integ.std(x, y, size, size)
        val limit = own * QUIET_RATIO
        val left = if (x - 2 * size >= 0) integ.std(x - 2 * size, y, size, size) else 0.0
        val right = if (x + 3 * size <= w) integ.std(x + 2 * size, y, size, size) else 0.0
        return left < limit && right < limit
    }

    /** 积分图（和与平方和）。 */
    private class Integral(img: GrayImage) {
        private val w = img.width + 1
        private val s = DoubleArray(w * (img.height + 1))
        private val q = DoubleArray(w * (img.height + 1))

        init {
            for (y in 0 until img.height) {
                var rs = 0.0
                var rq = 0.0
                for (x in 0 until img.width) {
                    val v = img[x, y].toDouble()
                    rs += v
                    rq += v * v
                    s[(y + 1) * w + x + 1] = s[y * w + x + 1] + rs
                    q[(y + 1) * w + x + 1] = q[y * w + x + 1] + rq
                }
            }
        }

        private fun rect(a: DoubleArray, x: Int, y: Int, cw: Int, ch: Int): Double =
            a[(y + ch) * w + x + cw] - a[y * w + x + cw] - a[(y + ch) * w + x] + a[y * w + x]

        fun sum(x: Int, y: Int, cw: Int, ch: Int) = rect(s, x, y, cw, ch)
        fun sq(x: Int, y: Int, cw: Int, ch: Int) = rect(q, x, y, cw, ch)
        fun std(x: Int, y: Int, cw: Int, ch: Int): Double {
            val n = (cw * ch).toDouble()
            val m = sum(x, y, cw, ch) / n
            return sqrt((sq(x, y, cw, ch) / n - m * m).coerceAtLeast(0.0))
        }
    }

    /**
     * 候选区域（屏幕像素，按优先级）：有弹窗卡片时 = 卡片右上角、卡片正下方（与节点版 `closeIcon` 的位置条件一致）；
     * 没有弹窗时 = 屏幕右上 30%。有弹窗时**不**看屏幕右上角：那里多半是被遮罩盖住的页面图标。
     */
    fun regions(card: Bounds?, screenW: Int, screenH: Int): List<Bounds> {
        if (screenW <= 0 || screenH <= 0) return emptyList()
        if (card == null) return listOf(Bounds((screenW * 0.70).toInt(), 0, screenW, (screenH * 0.30).toInt()))
        val m = (screenW * 0.12).toInt()
        val topRight = Bounds(
            (card.right - card.width * 0.30).toInt().coerceAtLeast(0), (card.top - m).coerceAtLeast(0),
            (card.right + m).coerceAtMost(screenW), (card.top + card.height * 0.30).toInt().coerceAtMost(screenH),
        )
        val below = Bounds(
            (card.centerX - m).toInt().coerceAtLeast(0), card.bottom.coerceAtMost(screenH),
            (card.centerX + m).toInt().coerceAtMost(screenW), (card.bottom + screenH * 0.15).toInt().coerceAtMost(screenH),
        )
        return listOf(topRight, below).filter { it.width > 0 && it.height > 0 }
    }
}
