package cz.marek.audioforge

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.sin

/** Obrázek Proudu: vlny, které se slévají do jedné. Stejný na Domů i na widgetech. */
object FlowArt {
    val COLORS = intArrayOf(0xFF4F46E5.toInt(), 0xFF0EA5E9.toInt(), 0xFF14B8A6.toInt())

    val bitmap: Bitmap by lazy { Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888).also { draw(Canvas(it), 320f, 320f, 0f) } }

    fun draw(c: Canvas, w: Float, h: Float, t: Float, lines: Boolean = true) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, w, h, COLORS, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        if (!lines) return
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = -1
        for (i in 0 until 5) {
            val k = i - 2
            val path = Path()
            for (s in 0..48) {
                val x = s / 48f
                val open = (1 - x) * (1 - x)              // vlevo rozevřené, vpravo jedna vlna
                val y = .5f + k * .13f * open + .13f * sin((x * 1.6f * PI + t + k * .55f * open).toFloat()) * (.55f + .45f * x)
                if (s == 0) path.moveTo(-w * .03f, y * h) else path.lineTo(x * w * 1.06f - w * .03f, y * h)
            }
            p.strokeWidth = h * (if (k == 0) .05f else .026f)
            p.alpha = if (k == 0) 255 else if (k * k == 1) 170 else 105
            c.drawPath(path, p)
        }
    }
}
