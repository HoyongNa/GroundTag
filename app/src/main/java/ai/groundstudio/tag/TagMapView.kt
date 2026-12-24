package ai.groundstudio.tag

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Pure Native Android GroundBus-Style 2D Mercator Street/Bus-Stop Map View (VWorld Korea + Global OSM)
 * - Zero WebView bloat, instant render, displays exact last-seen item pin & user blue dot!
 */
class TagMapView(context: Context) : View(context) {

    private var itemLat = 37.5665
    private var itemLon = 126.9780
    private var itemLabel = "내 우산"
    private var hasMyLoc = false
    private var myLat = 0.0
    private var myLon = 0.0
    private var zoom = 16.5

    private val tileCache = ConcurrentHashMap<String, Bitmap>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val tilePool = Executors.newFixedThreadPool(3)

    private val bgPaint = Paint().apply { color = Color.parseColor("#EEF3F8") }
    private val gridPaint = Paint().apply { color = Color.parseColor("#140F172A"); strokeWidth = 2f }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        strokeWidth = 6f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    private val pinHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#38EA580C") }
    private val pinFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#EA580C") }
    private val pinStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val myHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#352563EB") }
    private val myFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2563EB") }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E60F172A") }
    private val labelTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun setLocations(lat: Double, lon: Double, label: String, userLat: Double, userLon: Double) {
        if (lat != 0.0 || lon != 0.0) {
            itemLat = lat
            itemLon = lon
        }
        itemLabel = label
        hasMyLoc = (userLat != 0.0 || userLon != 0.0)
        myLat = userLat
        myLon = userLon
        invalidate()
    }

    fun zoomBy(delta: Double) {
        zoom = (zoom + delta).coerceIn(11.0, 18.0)
        invalidate()
    }

    private fun project(lat: Double, lon: Double, z: Double): Pair<Double, Double> {
        val scale = 256.0 * 2.0.pow(z)
        val x = ((lon + 180.0) / 360.0) * scale
        val rad = lat.coerceIn(-85.05, 85.05) * PI / 180.0
        val y = ((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0) * scale
        return Pair(x, y)
    }

    private fun isKoreaTile(z: Int, tx: Int, ty: Int): Boolean {
        val n = 1 shl z
        val lon = ((tx + 0.5) / n) * 360.0 - 180.0
        val lat = atan(sinh(PI * (1.0 - (2.0 * (ty + 0.5)) / n))) * 180.0 / PI
        return lat in 33.0..38.9 && lon in 124.5..131.2
    }

    private fun requestTile(z: Int, tx: Int, ty: Int): Bitmap? {
        val inKr = z >= 9 && isKoreaTile(z, tx, ty)
        val key = "${if (inKr) "kr" else "gl"}_${z}_${tx}_$ty"
        tileCache[key]?.let { return it }
        if (!inFlight.add(key)) return null
        tilePool.execute {
            try {
                val urlStr = if (inKr) {
                    "https://xdworld.vworld.kr/2d/Base/service/$z/$tx/$ty.png"
                } else {
                    "https://tile.openstreetmap.org/$z/$tx/$ty.png"
                }
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "GroundTag/1.0 Android")
                }
                if (conn.responseCode == 200) {
                    val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (bmp != null) {
                        if (tileCache.size > 48) tileCache.clear()
                        tileCache[key] = bmp
                        postInvalidate()
                    }
                }
                conn.disconnect()
            } catch (_: Throwable) {
            } finally {
                inFlight.remove(key)
            }
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 10f || h < 10f) return
        val halfW = w * 0.5f
        val halfH = h * 0.5f

        canvas.drawRect(0f, 0f, w, h, bgPaint)
        var gx = halfW % 64f
        while (gx < w) { canvas.drawLine(gx, 0f, gx, h, gridPaint); gx += 64f }
        var gy = halfH % 64f
        while (gy < h) { canvas.drawLine(0f, gy, w, gy, gridPaint); gy += 64f }

        val tileScale = (resources.displayMetrics.density / 1.4f).coerceIn(1.2f, 2.2f)
        val (cwx, cwy) = project(itemLat, itemLon, zoom)
        val tz = floor(zoom).toInt().coerceIn(5, 18)
        val tpx = (2.0.pow(zoom - tz) * 256.0 * tileScale).toFloat()
        val maxTile = (1 shl tz) - 1
        val zf = 2.0.pow(tz - zoom)
        val ctxIdx = (cwx * zf) / 256.0
        val ctyIdx = (cwy * zf) / 256.0
        val hx = ceil(halfW / tpx).toInt() + 1
        val hy = ceil(halfH / tpx).toInt() + 1

        val dstRect = RectF()
        for (ty in (floor(ctyIdx).toInt() - hy).coerceAtLeast(0)..(floor(ctyIdx).toInt() + hy).coerceAtMost(maxTile)) {
            for (txRaw in (floor(ctxIdx).toInt() - hx)..(floor(ctxIdx).toInt() + hx)) {
                val tx = ((txRaw % (maxTile + 1)) + (maxTile + 1)) % (maxTile + 1)
                val sx = halfW + ((txRaw - ctxIdx) * tpx).toFloat()
                val sy = halfH + ((ty - ctyIdx) * tpx).toFloat()
                val bmp = requestTile(tz, tx, ty)
                if (bmp != null) {
                    dstRect.set(sx, sy, sx + tpx + 1f, sy + tpx + 1f)
                    canvas.drawBitmap(bmp, null, dstRect, null)
                }
            }
        }

        fun toScreen(lat: Double, lon: Double): Pair<Float, Float> {
            val (wx, wy) = project(lat, lon, zoom)
            return Pair(
                halfW + ((wx - cwx) * tileScale).toFloat(),
                halfH + ((wy - cwy) * tileScale).toFloat()
            )
        }

        val (px, py) = toScreen(itemLat, itemLon)
        if (hasMyLoc) {
            val (ux, uy) = toScreen(myLat, myLon)
            canvas.drawLine(ux, uy, px, py, linePaint)
            canvas.drawCircle(ux, uy, 36f, myHalo)
            canvas.drawCircle(ux, uy, 17f, pinStroke)
            canvas.drawCircle(ux, uy, 13f, myFill)
        }

        // Giant Item Pin + Name Pill
        canvas.drawCircle(px, py, 44f, pinHalo)
        canvas.drawCircle(px, py, 20f, pinFill)
        canvas.drawCircle(px, py, 20f, pinStroke)

        val tw = labelTxt.measureText(itemLabel) + 38f
        val pill = RectF(px - tw / 2f, py - 92f, px + tw / 2f, py - 36f)
        canvas.drawRoundRect(pill, 18f, 18f, labelBg)
        canvas.drawText(itemLabel, px, py - 52f, labelTxt)
    }
}
