package com.taller.stopmotion

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import kotlin.math.sin

/** Paletas que ella puede elegir. */
data class Paleta(val nombre: String, val cielo: Int, val suelo: Int, val madera: Int, val acento: Int)

val PALETAS = listOf(
    Paleta("Ciruela", 0xFF2A1638.toInt(), 0xFF4A2450.toInt(), 0xFF8A5A36.toInt(), 0xFFF0A23C.toInt()),
    Paleta("Bosque", 0xFF10241C.toInt(), 0xFF2C4A33.toInt(), 0xFF7A5230.toInt(), 0xFFE9C46A.toInt()),
    Paleta("Medianoche", 0xFF0E1330.toInt(), 0xFF29305C.toInt(), 0xFF5E4A6E.toInt(), 0xFFB8C4FF.toInt()),
    Paleta("Frambuesa", 0xFF3A0F22.toInt(), 0xFF7A2645.toInt(), 0xFF9C5B5B.toInt(), 0xFFFFC2D1.toInt())
)

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Ficha de madera tallada con veta y sombra. */
class Madera(private val color: Int, private val borde: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas) {
        val r = RectF(bounds).apply { inset(4f, 4f) }
        val radio = r.height() * 0.38f
        p.style = Paint.Style.FILL
        p.color = 0x99000000.toInt()
        c.drawRoundRect(RectF(r).apply { offset(0f, 4f) }, radio, radio, p)
        p.color = color
        c.drawRoundRect(r, radio, radio, p)
        // vetas
        c.save()
        c.clipPath(Path().apply { addRoundRect(r, radio, radio, Path.Direction.CW) })
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f
        p.color = 0x33000000
        var y = r.top + 8f
        var i = 0
        while (y < r.bottom) {
            val veta = Path().apply {
                moveTo(r.left, y)
                cubicTo(r.width() * 0.3f, y - 9f - i % 3 * 3, r.width() * 0.6f, y + 10f, r.right, y - 3f)
            }
            c.drawPath(veta, p)
            y += 17f
            i++
        }
        c.restore()
        p.strokeWidth = 4f
        p.color = borde
        c.drawRoundRect(r, radio, radio, p)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Se aplasta al tocarlo. */
fun aplastar(v: View) {
    v.setOnTouchListener { vista, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> vista.animate().scaleX(0.92f).scaleY(0.86f).setDuration(70).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                vista.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }
        false
    }
}

fun Context.ficha(texto: String, paleta: Paleta, accion: () -> Unit) = Button(this).apply {
    text = texto
    isAllCaps = false
    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    textSize = 15f
    setTextColor(0xFFFFF1D6.toInt())
    background = Madera(paleta.madera, paleta.acento)
    stateListAnimator = null
    minWidth = 0
    minimumWidth = 0
    setPadding(dp(16), dp(10), dp(16), dp(10))
    setOnClickListener { accion() }
    aplastar(this)
}

/** Disparador redondo, como el dial de una cámara antigua. */
class Disparador(context: Context, private val paleta: Paleta) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
        contentDescription = "Tomar foto"
        aplastar(this)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 4f
        p.color = paleta.acento
        for (i in 0 until 20) {
            val a = i * Math.PI / 10
            c.drawCircle(cx + (r * 0.9f * kotlin.math.cos(a)).toFloat(), cy + (r * 0.9f * sin(a)).toFloat(), r * 0.1f, p)
        }
        c.drawCircle(cx, cy, r * 0.88f, p)
        p.color = paleta.madera
        c.drawCircle(cx, cy, r * 0.72f, p)
        p.color = 0xFFFFF1D6.toInt()
        c.drawCircle(cx, cy, r * 0.48f, p)
    }
}

/** Telón de teatro en miniatura con velas que parpadean. */
class Escenario(context: Context, private val paleta: Paleta) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        p.shader = LinearGradient(0f, 0f, 0f, h, paleta.cielo, paleta.suelo, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        // estrellas de papel colgando
        for (i in 0 until 9) {
            val x = w * (0.08f + i * 0.105f)
            val y = h * (0.07f + (i * 37 % 11) / 90f)
            p.color = 0x55FFFFFF
            p.strokeWidth = 2f
            c.drawLine(x, 0f, x, y, p)
            p.color = paleta.acento
            c.save()
            c.rotate(45f, x, y)
            c.drawRect(x - 7, y - 7, x + 7, y + 7, p)
            c.restore()
        }
        // telones
        p.color = 0xB0000000.toInt()
        for (lado in listOf(0f, w)) {
            val s = if (lado == 0f) 1 else -1
            val telon = Path().apply {
                moveTo(lado, 0f)
                lineTo(lado + s * w * 0.18f, 0f)
                quadTo(lado + s * w * 0.02f, h * 0.35f, lado + s * w * 0.09f, h)
                lineTo(lado, h)
                close()
            }
            c.drawPath(telon, p)
        }
        // velas
        val t = System.currentTimeMillis() / 160.0
        for ((i, fx) in listOf(0.14f, 0.23f, 0.79f, 0.87f).withIndex()) {
            val x = w * fx
            val base = h * 0.97f
            val alto = h * (0.05f + (i % 2) * 0.025f)
            val vaiven = (sin(t + i * 2) * 3).toFloat()
            p.color = 0xFFEADFC4.toInt()
            c.drawRoundRect(x - 14, base - alto, x + 14, base, 6f, 6f, p)
            p.color = 0x33FFB347
            c.drawCircle(x, base - alto - 20, 46f + vaiven, p)
            p.color = 0xFFFFB347.toInt()
            c.drawOval(x - 8 + vaiven, base - alto - 36, x + 8 + vaiven, base - alto - 2, p)
        }
        postInvalidateDelayed(90)
    }
}
