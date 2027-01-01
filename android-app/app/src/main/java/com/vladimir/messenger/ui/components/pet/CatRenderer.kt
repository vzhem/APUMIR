package com.vladimir.messenger.ui.components.pet

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.vladimir.messenger.data.pet.cat.CatView
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Размер квадратного «мира» кота в пикселях rig.json. */
const val CAT_WORLD = 784f

/** Рисует кота; повторяет drawCat() из веб-эталона. Объекты Paint переиспользуются. */
class CatRenderer(private val assets: CatAssets) {
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val shadow = RadialGradient(
        0f, 0f, 1f, 0x61281405, 0x00281405, Shader.TileMode.CLAMP,
    )
    private val heart = Path().apply {
        moveTo(0f, 20f)
        cubicTo(-55f, -20f, -28f, -62f, 0f, -32f)
        cubicTo(28f, -62f, 55f, -20f, 0f, 20f)
        close()
    }

    fun draw(canvas: Canvas, view: CatView, pose: Map<String, Float>, mirrored: Boolean) {
        val anchor = assets.anchors.getValue(view)
        fun n(key: String, def: Float = 0f) = pose[key] ?: def

        // тень на полу
        val lift = max(0f, -n("y"))
        val radius = when (view) { CatView.FRONT -> 150f; CatView.SIDE -> 220f; CatView.SLEEP -> 300f } *
            n("s", 1f) * (1f - min(0.5f, lift / 300f))
        canvas.save()
        canvas.translate(anchor.x + n("x"), anchor.y - 4f + max(0f, n("y")))
        canvas.scale(radius, radius * 0.13f)
        fxPaint.shader = shadow
        fxPaint.alpha = 255
        canvas.drawCircle(0f, 0f, 1f, fxPaint)
        fxPaint.shader = null
        canvas.restore()

        canvas.save()
        canvas.translate(anchor.x + n("x"), anchor.y + n("y"))
        canvas.rotate(n("rootRot"))
        canvas.scale(n("s", 1f) * n("sx", 1f) * (if (mirrored) -1f else 1f), n("s", 1f) * n("sy", 1f))
        canvas.translate(-anchor.x, -anchor.y)
        when (view) {
            CatView.FRONT -> drawFront(canvas, ::n)
            CatView.SIDE -> joint(canvas, "s_body", n("rot")) {
                simple(canvas, "s_tail", n("tail"))
                simple(canvas, "s_hindFar", n("hf"), 0f, n("hfY"))
                simple(canvas, "s_foreFar", n("ff"), 0f, n("ffY"))
                simple(canvas, "s_hindNear", n("hn"), 0f, n("hnY"))
                simple(canvas, "s_foreNear", n("fn"), 0f, n("fnY"))
                sprite(canvas, "s_body")
                simple(canvas, "s_head", n("headRot"), 0f, n("headY"))
            }
            CatView.SLEEP -> sprite(canvas, "sleep")
        }
        canvas.restore()
        drawProps(canvas, anchor, pose, mirrored)
    }

    private fun drawFront(canvas: Canvas, n: (String, Float) -> Float) {
        fun v(key: String) = n(key, 0f)
        simple(canvas, "f_tail", v("tail"))
        simple(canvas, "f_legL", v("legL"), 0f, v("legLY"))
        simple(canvas, "f_legR", v("legR"), 0f, v("legRY"))
        joint(canvas, "f_torso", v("torso")) {
            sprite(canvas, "f_torso")
            joint(canvas, "f_head", v("headRot"), v("headX"), v("headY")) {
                sprite(canvas, "f_head")
                if (v("eyes") == 1f) sprite(canvas, "f_blink")
                if (v("eyes") == 2f) sprite(canvas, "f_happy")
                if (v("mouth") > 0.05f) {
                    val m = assets.parts.getValue("f_mouth")
                    rect.set(m.x, m.y, m.x + m.w, m.y + m.h * min(1f, v("mouth")))
                    canvas.drawBitmap(m.bitmap, null, rect, bitmapPaint)
                }
            }
            joint(canvas, "f_armL", v("armL"), 0f, v("armLY")) {
                sprite(canvas, "f_armL")
                simple(canvas, "f_foreL", v("foreL"))
            }
            if (v("hideArmR") == 0f) {
                joint(canvas, "f_armR", -v("armR"), 0f, v("armRY")) {
                    sprite(canvas, "f_armR")
                    simple(canvas, "f_foreR", -v("foreR"))
                }
            }
        }
    }

    private fun drawProps(canvas: Canvas, anchor: CatAnchor, pose: Map<String, Float>, mirrored: Boolean) {
        fun n(key: String, def: Float = 0f) = pose[key] ?: def
        if (n("ballOn") > 0f) {
            val ball = assets.parts.getValue("ball")
            val size = 150f
            canvas.save()
            canvas.translate(if (mirrored) CAT_WORLD - n("ballX") else n("ballX"), anchor.y - size / 2)
            canvas.rotate(n("ballRot") * (if (mirrored) -1f else 1f))
            rect.set(-size / 2, -size / 2, size / 2, -size / 2 + size * ball.h / ball.w)
            canvas.drawBitmap(ball.bitmap, null, rect, bitmapPaint)
            canvas.restore()
        }
        if (n("pawOn") > 0.01f) {
            val paw = assets.parts.getValue("paw")
            canvas.save()
            canvas.translate(n("pawX"), n("pawY"))
            canvas.rotate(n("pawRot"))
            canvas.scale(n("pawS", 1f), n("pawS", 1f))
            rect.set(paw.x - paw.px, paw.y - paw.py, paw.x - paw.px + paw.w, paw.y - paw.py + paw.h)
            bitmapPaint.alpha = (min(1f, n("pawOn")) * 255).toInt()
            canvas.drawBitmap(paw.bitmap, null, rect, bitmapPaint)
            bitmapPaint.alpha = 255
            canvas.restore()
        }
        val ripple = n("ripple")
        if (ripple > 0f) {
            fxPaint.style = Paint.Style.STROKE
            fxPaint.strokeWidth = 7f * (1f - ripple) + 1f
            fxPaint.color = 0xFFFFFFFF.toInt()
            fxPaint.alpha = (230 * (1f - ripple)).toInt().coerceIn(0, 255)
            // тёмный ореол, чтобы круги были видны и на светлых экранах
            fxPaint.setShadowLayer(6f, 0f, 0f, 0x66000000)
            for (k in floatArrayOf(1f, 0.6f)) {
                canvas.drawCircle(n("pawX"), n("pawY"), (60f + 170f * ripple) * k, fxPaint)
            }
            fxPaint.clearShadowLayer()
            fxPaint.style = Paint.Style.FILL
        }
        val hearts = n("hearts")
        if (hearts > 0f) {
            for ((dx, delay, scale) in HEARTS) {
                val q = (hearts - delay) / (1f - delay)
                if (q <= 0f || q >= 1f) continue
                canvas.save()
                canvas.translate(anchor.x + dx, 300f - q * 180f)
                canvas.scale(scale, scale)
                fxPaint.color = 0xFFFF5C7A.toInt()
                fxPaint.alpha = (sin(q * PI.toFloat()) * 255).toInt().coerceIn(0, 255)
                canvas.drawPath(heart, fxPaint)
                canvas.restore()
            }
        }
        val zzz = n("zzz")
        if (zzz > 0f) {
            fxPaint.color = 0xFF7F9BEF.toInt()
            fxPaint.isFakeBoldText = true
            for (i in 0..2) {
                val q = (zzz + i / 3f) % 1f
                fxPaint.alpha = (sin(q * PI.toFloat()) * 255).toInt().coerceIn(0, 255)
                fxPaint.textSize = 26f + q * 34f
                val x = (if (mirrored) 520f else 250f) + sin(q * 6f) * 14f - q * 60f
                canvas.drawText("z", x, 330f - q * 170f, fxPaint)
            }
        }
    }

    private fun sprite(canvas: Canvas, id: String) {
        val p = assets.parts.getValue(id)
        rect.set(p.x, p.y, p.x + p.w, p.y + p.h)
        canvas.drawBitmap(p.bitmap, null, rect, bitmapPaint)
    }

    /** Поворот вокруг пивота части (плюс сдвиг) вместе со всеми дочерними частями. */
    private inline fun joint(canvas: Canvas, id: String, deg: Float, dx: Float = 0f, dy: Float = 0f, draw: () -> Unit) {
        val p = assets.parts.getValue(id)
        canvas.save()
        canvas.translate(p.px + dx, p.py + dy)
        canvas.rotate(deg)
        canvas.translate(-p.px, -p.py)
        draw()
        canvas.restore()
    }

    private fun simple(canvas: Canvas, id: String, deg: Float, dx: Float = 0f, dy: Float = 0f) =
        joint(canvas, id, deg, dx, dy) { sprite(canvas, id) }

    private companion object {
        val HEARTS = listOf(Triple(-170f, 0f, 1f), Triple(175f, 0.18f, 0.75f), Triple(130f, 0.4f, 0.55f))
    }
}
