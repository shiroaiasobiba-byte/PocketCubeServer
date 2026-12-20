package jp.shiroai.pocketcube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * 起動アニメーション（約2.2秒）。
 * 小さなブロック8個が下の段から1個ずつ落ちてきて大きなキューブに組み上がり、
 * 名前と読み込みの線が出て、下に「made by しろのAIあそびば」が出る。
 */
class SplashView(context: Context, private val onDone: () -> Unit) : View(context) {

    private val totalMs = 2200L
    private val dropMs = 360f
    private val staggerMs = 110f
    private var startAt = 0L
    private var finished = false

    private val top = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.ACCENT }
    private val left = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5FA864.toInt() }
    private val right = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3D7743.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.BG; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.TEXT; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT2; textAlign = Paint.Align.CENTER }
    private val creditPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.TEXT3; textAlign = Paint.Align.CENTER }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.ACCENT; strokeCap = Paint.Cap.ROUND }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.LINE; strokeCap = Paint.Cap.ROUND }

    private val drop = OvershootInterpolator(0.9f)
    private val ease = DecelerateInterpolator()

    /** 落ちてくる順: 下の段の奥→手前、次に上の段の奥→手前 */
    private val order = listOf(
        intArrayOf(0, 0, 0), intArrayOf(1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(1, 1, 0),
        intArrayOf(0, 0, 1), intArrayOf(1, 0, 1), intArrayOf(0, 1, 1), intArrayOf(1, 1, 1),
    )

    init { setBackgroundColor(C.BG) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAt = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    private fun phase(t: Float, from: Float, len: Float) = ((t - from) / len).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        val t = (System.currentTimeMillis() - startAt).toFloat()
        val w = width.toFloat()
        val h = height.toFloat()
        val s = minOf(w, h) * 0.13f          // 小ブロック1個の一辺
        val cx = w / 2f
        val cy = h * 0.40f
        edge.strokeWidth = s * 0.05f
        val cos30 = cos(Math.PI / 6).toFloat()
        val sin30 = sin(Math.PI / 6).toFloat()
        fun px(x: Float, y: Float) = cx + (x - y) * cos30 * s
        fun py(x: Float, y: Float, z: Float) = cy + (x + y - 2f) * sin30 * s - (z - 1f) * s

        // 奥から手前の順に描く（x+y+z が小さいほど奥）
        val drawOrder = order.withIndex().sortedBy { (_, b) -> b[0] + b[1] + b[2] }
        for ((i, b) in drawOrder) {
            val p = phase(t, i * staggerMs, dropMs)
            if (p <= 0f) continue
            val fall = (1f - drop.getInterpolation(p)) * s * 4f
            val x = b[0].toFloat(); val y = b[1].toFloat(); val z = b[2].toFloat()
            val alpha = (minOf(1f, p * 3f) * 255).toInt()
            top.alpha = alpha; left.alpha = alpha; right.alpha = alpha
            fun face(pts: List<Triple<Float, Float, Float>>, paint: Paint) {
                val path = Path()
                pts.forEachIndexed { k, (a, bb, c) ->
                    val X = px(a, bb); val Y = py(a, bb, c) - fall
                    if (k == 0) path.moveTo(X, Y) else path.lineTo(X, Y)
                }
                path.close()
                canvas.drawPath(path, paint)
                canvas.drawPath(path, edge)
            }
            face(listOf(Triple(x, y, z + 1), Triple(x + 1, y, z + 1), Triple(x + 1, y + 1, z + 1), Triple(x, y + 1, z + 1)), top)
            face(listOf(Triple(x, y + 1, z), Triple(x + 1, y + 1, z), Triple(x + 1, y + 1, z + 1), Triple(x, y + 1, z + 1)), left)
            face(listOf(Triple(x + 1, y, z), Triple(x + 1, y + 1, z), Triple(x + 1, y + 1, z + 1), Triple(x + 1, y, z + 1)), right)
        }

        val textY = cy + s * 2.6f
        // 名前
        val pt = ease.getInterpolation(phase(t, 1050f, 380f))
        titlePaint.textSize = s * 0.62f
        titlePaint.alpha = (pt * 255).toInt()
        canvas.drawText("PocketCube Server", cx, textY + (1 - pt) * s * 0.4f, titlePaint)
        // 読み込みの線
        val pl = phase(t, 1300f, 700f)
        if (pl > 0f) {
            val lw = s * 2.4f
            val ly = textY + s * 0.75f
            trackPaint.strokeWidth = s * 0.06f; linePaint.strokeWidth = s * 0.06f
            canvas.drawLine(cx - lw / 2, ly, cx + lw / 2, ly, trackPaint)
            canvas.drawLine(cx - lw / 2, ly, cx - lw / 2 + lw * ease.getInterpolation(pl), ly, linePaint)
            subPaint.textSize = s * 0.26f
            subPaint.alpha = (phase(t, 1300f, 300f) * 255).toInt()
            canvas.drawText("サーバーを準備しています", cx, ly + s * 0.55f, subPaint)
        }
        // クレジット
        creditPaint.textSize = s * 0.24f
        creditPaint.alpha = (ease.getInterpolation(phase(t, 1500f, 400f)) * 255).toInt()
        canvas.drawText("made by しろのAIあそびば", cx, h - s * 0.9f, creditPaint)

        if (t < totalMs) {
            postInvalidateOnAnimation()
        } else if (!finished) {
            finished = true
            post { onDone() }
        }
    }
}
