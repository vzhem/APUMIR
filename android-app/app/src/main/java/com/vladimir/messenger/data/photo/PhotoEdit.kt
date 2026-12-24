package com.vladimir.messenger.data.photo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Правка фото перед отправкой в чат: обрезка, поворот, отражение, выпрямление
 * и свет с контрастом (владелец 2026-12-24: «после фото чтобы до отправки можно
 * было обрезать повернуть и другие функции редактирования»).
 *
 * Это отдельный, небольшой движок — не [com.vladimir.messenger.data.story.StoryCrop]:
 * тот живёт в пропорции кадра истории 9:16, а фото в чате должно уходить таким,
 * каким его сняли, и обрезаться как угодно. Здесь всё считается в долях снимка,
 * поэтому предпросмотр в редакторе и готовый кадр совпадают.
 */
object PhotoEdit {

    /** Прямоугольник обрезки в долях снимка: 0..1 по обеим сторонам. */
    data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /** Весь снимок целиком — обрезки нет. */
    val FULL = Crop(0f, 0f, 1f, 1f)

    /** Меньше этой доли кадра обрезку не даём: иначе остаётся точка. */
    const val MIN_CROP = 0.12f

    /** Предел выпрямления в градусах. */
    const val STRAIGHTEN_LIMIT = 45f

    /** Готовые пропорции обрезки: «как сняли» плюс привычные. */
    val ASPECTS = listOf("original", "1:1", "4:3", "3:4", "16:9")

    data class State(
        /** Поворот на четверть по часовой стрелке, 0..3. */
        val quarter: Int = 0,
        /** Выпрямление в градусах, -45..45. */
        val straighten: Float = 0f,
        /** Зеркало по горизонтали. */
        val flipH: Boolean = false,
        /** Свет, -100..100. */
        val brightness: Int = 0,
        /** Контраст, -100..100. */
        val contrast: Int = 0,
        /** Насыщенность, -100..100. */
        val saturation: Int = 0,
        /** Обрезка в долях повёрнутого снимка. */
        val crop: Crop = FULL,
    ) {
        /** Есть ли что сбрасывать. */
        val isEdited: Boolean
            get() = quarter != 0 || straighten != 0f || flipH ||
                brightness != 0 || contrast != 0 || saturation != 0 || crop != FULL

        /** Нужна ли цветокоррекция. */
        val hasColorCorrection: Boolean
            get() = brightness != 0 || contrast != 0 || saturation != 0
    }

    // ── Правки ──────────────────────────────────────────────────────────────

    fun rotateQuarter(state: State): State = state.copy(
        quarter = (state.quarter + 1) % 4,
        crop = FULL,
    )

    fun toggleFlip(state: State): State = state.copy(flipH = !state.flipH)

    fun withStraighten(state: State, degrees: Float): State =
        state.copy(straighten = degrees.coerceIn(-STRAIGHTEN_LIMIT, STRAIGHTEN_LIMIT))

    /** Тянем уголок рамки: 0 — левый верхний, дальше по часовой стрелке. */
    fun withCorner(state: State, corner: Int, dx: Float, dy: Float): State {
        val crop = state.crop
        var left = crop.left
        var top = crop.top
        var right = crop.right
        var bottom = crop.bottom
        when (corner) {
            0 -> { left += dx; top += dy }
            1 -> { right += dx; top += dy }
            2 -> { right += dx; bottom += dy }
            else -> { left += dx; bottom += dy }
        }
        return state.copy(crop = normalize(left, top, right, bottom))
    }

    /** Рамку двигают целиком. */
    fun moveCrop(state: State, dx: Float, dy: Float): State {
        val crop = state.crop
        val width = crop.width
        val height = crop.height
        val left = (crop.left + dx).coerceIn(0f, 1f - width)
        val top = (crop.top + dy).coerceIn(0f, 1f - height)
        return state.copy(crop = Crop(left, top, left + width, top + height))
    }

    /**
     * Готовая пропорция обрезки: рамка остаётся прежнего центра и самого
     * крупного размера, который влезает в снимок.
     */
    fun withAspect(state: State, aspect: String, imageWidth: Int, imageHeight: Int): State {
        val target = aspectValue(aspect, imageWidth, imageHeight, state.quarter) ?: return state.copy(crop = FULL)
        val imageAspect = turnedAspect(imageWidth, imageHeight, state.quarter)
        // Доли снимка: ширина рамки в долях и высота в долях связаны пропорцией.
        var width = 1f
        var height = width * imageAspect / target
        if (height > 1f) {
            height = 1f
            width = height * target / imageAspect
        }
        val centerX = (state.crop.left + state.crop.right) / 2f
        val centerY = (state.crop.top + state.crop.bottom) / 2f
        val left = (centerX - width / 2f).coerceIn(0f, 1f - width)
        val top = (centerY - height / 2f).coerceIn(0f, 1f - height)
        return state.copy(crop = Crop(left, top, left + width, top + height))
    }

    private fun aspectValue(aspect: String, imageWidth: Int, imageHeight: Int, quarter: Int): Float? = when (aspect) {
        "1:1" -> 1f
        "4:3" -> 4f / 3f
        "3:4" -> 3f / 4f
        "16:9" -> 16f / 9f
        else -> turnedAspect(imageWidth, imageHeight, quarter)
    }

    /** Пропорция снимка после поворота на четверть. */
    fun turnedAspect(imageWidth: Int, imageHeight: Int, quarter: Int): Float {
        if (imageWidth <= 0 || imageHeight <= 0) return 1f
        return if (quarter % 2 == 0) imageWidth.toFloat() / imageHeight else imageHeight.toFloat() / imageWidth
    }

    private fun normalize(left: Float, top: Float, right: Float, bottom: Float): Crop {
        val l = left.coerceIn(0f, 1f - MIN_CROP)
        val t = top.coerceIn(0f, 1f - MIN_CROP)
        val r = right.coerceIn(l + MIN_CROP, 1f)
        val b = bottom.coerceIn(t + MIN_CROP, 1f)
        return Crop(l, t, r, b)
    }

    // ── Сборка кадра ────────────────────────────────────────────────────────

    /**
     * Снимок, повёрнутый на четверть и отражённый: база для всего остального.
     *
     * Исходник никогда не освобождается здесь: он ещё живёт в предпросмотре
     * редактора, и освобождать его — дело того, кто его создал.
     */
    fun oriented(source: Bitmap, state: State): Bitmap {
        if (state.quarter == 0 && !state.flipH) return source
        val matrix = Matrix().apply {
            postRotate(state.quarter * 90f)
            if (state.flipH) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Во сколько раз увеличить кадр при выпрямлении, чтобы в углах не появилось
     * пустоты: повёрнутый прямоугольник должен накрыть исходный целиком.
     */
    fun straightenScale(width: Float, height: Float, degrees: Float): Float {
        if (abs(degrees) < 0.01f) return 1f
        val radians = Math.toRadians(degrees.toDouble())
        val c = abs(cos(radians)).toFloat()
        val s = abs(sin(radians)).toFloat()
        val turnedWidth = width * c + height * s
        val turnedHeight = width * s + height * c
        return max(turnedWidth / width, turnedHeight / height)
    }

    /**
     * Готовый кадр: обрезка, выпрямление и цветокоррекция одним проходом.
     *
     * Ровно этот кадр человек видит в предпросмотре редактора, поэтому «что
     * видел — то и отправил». Исходный снимок не трогается.
     */
    fun render(source: Bitmap, state: State, paint: Paint): Bitmap {
        val base = oriented(source, state)
        val crop = state.crop
        val left = (crop.left * base.width).toInt().coerceIn(0, base.width - 1)
        val top = (crop.top * base.height).toInt().coerceIn(0, base.height - 1)
        val width = (crop.width * base.width).toInt().coerceIn(1, base.width - left)
        val height = (crop.height * base.height).toInt().coerceIn(1, base.height - top)
        val cropped = Bitmap.createBitmap(base, left, top, width, height)
        val frame = if (abs(state.straighten) < 0.01f) cropped else straightened(cropped, state.straighten)
        if (frame !== cropped && cropped !== base) cropped.recycle()
        if (base !== source && base !== cropped && base !== frame) base.recycle()
        return colored(frame, state, paint)
    }

    /** Поворот на градусы с увеличением так, чтобы в углах не было пустоты. */
    private fun straightened(bitmap: Bitmap, degrees: Float): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        val scale = straightenScale(width.toFloat(), height.toFloat(), degrees)
        val matrix = Matrix().apply {
            postRotate(-degrees)
            postScale(scale, scale)
        }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, width, height, matrix, false)
        if (turned.width <= width && turned.height <= height) return turned
        val x = ((turned.width - width) / 2).coerceAtLeast(0)
        val y = ((turned.height - height) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(
            turned,
            x,
            y,
            width.coerceAtMost(turned.width - x),
            height.coerceAtMost(turned.height - y),
        ).also { if (it !== turned) turned.recycle() }
    }

    private fun colored(bitmap: Bitmap, state: State, paint: Paint): Bitmap {
        if (!state.hasColorCorrection) return bitmap
        val result = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(result).drawBitmap(bitmap, 0f, 0f, paint)
        if (bitmap !== result) bitmap.recycle()
        return result
    }
}
