package com.vladimir.messenger.ui.components.pet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.vladimir.messenger.data.pet.cat.CatClip
import com.vladimir.messenger.data.pet.cat.CatView
import java.lang.ref.SoftReference
import org.json.JSONObject

class CatPart(
    val bitmap: Bitmap,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val px: Float,
    val py: Float,
)

class CatAnchor(val x: Float, val y: Float)

class CatAssets(
    val parts: Map<String, CatPart>,
    val anchors: Map<CatView, CatAnchor>,
    val clips: Map<String, CatClip>,
    val fps: Int,
) {
    companion object {
        private var cache = SoftReference<CatAssets>(null)

        /** Читает assets/pet_cat. Вызывать с Dispatchers.IO. */
        @Synchronized
        fun load(context: Context): CatAssets {
            cache.get()?.let { return it }
            val assets = context.applicationContext.assets
            fun text(name: String) = assets.open("pet_cat/$name").bufferedReader().use { it.readText() }

            val rig = JSONObject(text("rig.json"))
            val parts = rig.getJSONObject("parts").let { json ->
                json.keys().asSequence().associateWith { id ->
                    val p = json.getJSONObject(id)
                    fun f(key: String) = p.getDouble(key).toFloat()
                    val bitmap = assets.open("pet_cat/$id.webp").use { BitmapFactory.decodeStream(it) }
                    CatPart(checkNotNull(bitmap) { "pet_cat/$id.webp" }, f("x"), f("y"), f("w"), f("h"), f("px"), f("py"))
                }
            }
            val views = rig.getJSONObject("views")
            val anchors = CatView.entries.associateWith { view ->
                val a = views.getJSONObject(view.name.lowercase())
                CatAnchor(a.getDouble("anchorX").toFloat(), a.getDouble("anchorY").toFloat())
            }

            val animations = JSONObject(text("animations.json"))
            val clipsJson = animations.getJSONObject("clips")
            val clips = clipsJson.keys().asSequence().associateWith { id ->
                val c = clipsJson.getJSONObject(id)
                val tracksJson = c.getJSONObject("tracks")
                val tracks = tracksJson.keys().asSequence().associateWith { key ->
                    val array = tracksJson.getJSONArray(key)
                    FloatArray(array.length()) { array.getDouble(it).toFloat() }
                }
                val knocks = c.optJSONArray("knocks")
                CatClip(
                    view = CatView.valueOf(c.getString("view").uppercase()),
                    durationSec = c.getDouble("duration").toFloat(),
                    loop = c.getBoolean("loop"),
                    knocks = List(knocks?.length() ?: 0) { knocks!!.getDouble(it).toFloat() },
                    tracks = tracks,
                )
            }
            return CatAssets(parts, anchors, clips, animations.getInt("fps")).also { cache = SoftReference(it) }
        }
    }
}
