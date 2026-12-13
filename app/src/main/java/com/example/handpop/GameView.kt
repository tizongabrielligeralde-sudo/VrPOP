package com.example.handpop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class GameView(context: Context) : View(context), SensorEventListener {

    private class Orb(val wx: Float, val wy: Float, val wz: Float) { var life = 1f }
    private class Pop(val wx: Float, val wy: Float, val wz: Float) { var age = 0f }

    // kind: 0 = joint, 1 = bone, 2 = orb, 3 = pop ring
    private class Item(
        val kind: Int,
        val x1: Float, val y1: Float, val z1: Float,
        val x2: Float, val y2: Float, val z2: Float,
        val size: Float, val color: Int, val depth: Float
    )

    private companion object {
        const val ORB_R = 0.08f
        const val NEAR = 0.1f
        const val FLOOR_Z = -1.4f
        const val STAR_N = 90
        const val FLOOR_N = 22
        const val IPD = 0.04f // eye separation in meters (lower = more comfortable)
        val TIPS = intArrayOf(4, 8, 12, 16, 20)
        val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4,
            0, 5, 5, 6, 6, 7, 7, 8,
            5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16,
            13, 17, 17, 18, 18, 19, 19, 20,
            0, 17
        )
        val BONE_COLOR = Color.argb(235, 110, 200, 255)
        val TIP_COLOR = Color.rgb(255, 220, 80)
    }

    /** Latest hands from the tracker (name kept so MainActivity needs no change). */
    @Volatile
    var tips: List<HandPose> = emptyList()

    @Volatile private var rot = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    @Volatile private var hasHead = false

    private val orbs = ArrayList<Orb>()
    private val pops = ArrayList<Pop>()
    private var score = 0
    private var lives = 5
    private var spawnTimer = 0.5f
    private var lastNanos = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val tmp = FloatArray(3)
    private val starV = FloatArray(STAR_N * 3)
    private val floorV = FloatArray(FLOOR_N * 6)

    private val starW = FloatArray(STAR_N * 3).also { a ->
        val rnd = Random(7)
        var i = 0
        while (i < STAR_N) {
            val x = rnd.nextFloat() * 2f - 1f
            val y = rnd.nextFloat() * 2f - 1f
            val z = rnd.nextFloat() * 2f - 1f
            val l = sqrt(x * x + y * y + z * z)
            if (l in 0.1f..1f) {
                a[i * 3] = x / l * 6f
                a[i * 3 + 1] = y / l * 6f
                a[i * 3 + 2] = z / l * 6f
                i++
            }
        }
    }

    private val floorW = FloatArray(FLOOR_N * 6).also { a ->
        var k = 0
        for (i in -5..5) {
            a[k++] = i.toFloat(); a[k++] = -5f; a[k++] = FLOOR_Z
            a[k++] = i.toFloat(); a[k++] = 5f; a[k++] = FLOOR_Z
            a[k++] = -5f; a[k++] = i.toFloat(); a[k++] = FLOOR_Z
            a[k++] = 5f; a[k++] = i.toFloat(); a[k++] = FLOOR_Z
        }
    }

    // ---------- head tracking ----------

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val s = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s != null) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
    }

    override fun onDetachedFromWindow() {
        sm.unregisterListener(this)
        super.onDetachedFromWindow()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val r = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, e.values)
        val out = FloatArray(9)
        when (display?.rotation ?: Surface.ROTATION_90) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, out)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, out)
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, out)
            else -> r.copyInto(out)
        }
        rot = out
        hasHead = true
    }

    // world <-> view (view: x right, y up, z forward from your eyes)
    private fun worldToView(r: FloatArray, x: Float, y: Float, z: Float, o: FloatArray) {
        o[0] = r[0] * x + r[3] * y + r[6] * z
        o[1] = r[1] * x + r[4] * y + r[7] * z
        o[2] = -(r[2] * x + r[5] * y + r[8] * z)
    }

    private fun viewToWorld(r: FloatArray, x: Float, y: Float, z: Float, o: FloatArray) {
        val dz = -z
        o[0] = r[0] * x + r[1] * y + r[2] * dz
        o[1] = r[3] * x + r[4] * y + r[5] * dz
        o[2] = r[6] * x + r[7] * y + r[8] * dz
    }

    // ---------- game logic ----------

    private fun spawn(r: FloatArray) {
        val yaw = (Random.nextFloat() * 2f - 1f) * 0.38f
        val pitch = (Random.nextFloat() * 2f - 1f) * 0.26f
        val d = 0.4f + Random.nextFloat() * 0.3f
        viewToWorld(
            r,
            d * cos(pitch) * sin(yaw),
            d * sin(pitch),
            d * cos(pitch) * cos(yaw),
            tmp
        )
        orbs.add(Orb(tmp[0], tmp[1], tmp[2]))
    }

    private fun touched(hs: List<HandPose>, v: FloatArray): Boolean {
        val reach = ORB_R + 0.035f
        for (h in hs) {
            for (t in TIPS) {
                val dx = h.p[t * 3] - v[0]
                val dy = h.p[t * 3 + 1] - v[1]
                val dz = (h.p[t * 3 + 2] - v[2]) * 0.5f
                if (dx * dx + dy * dy + dz * dz < reach * reach) return true
            }
        }
        return false
    }

    private fun update(dt: Float, r: FloatArray) {
        for (p in pops) p.age += dt
        pops.removeAll { it.age > 0.5f }
        if (lives <= 0) return

        spawnTimer -= dt
        if (spawnTimer <= 0f && orbs.size < 6) {
            spawn(r)
            spawnTimer = 1.4f - (score * 0.02f).coerceAtMost(0.7f)
        }

        val lifeSpan = 5f - (score * 0.04f).coerceAtMost(2f)
        val hs = tips
        val iter = orbs.iterator()
        while (iter.hasNext()) {
            val o = iter.next()
            o.life -= dt / lifeSpan
            worldToView(r, o.wx, o.wy, o.wz, tmp)
            if (touched(hs, tmp)) {
                score++
                pops.add(Pop(o.wx, o.wy, o.wz))
                iter.remove()
            } else if (o.life <= 0f) {
                lives--
                iter.remove()
            }
        }
    }

    // ---------- scene ----------

    private fun buildItems(r: FloatArray): List<Item> {
        val items = ArrayList<Item>()
        val v = FloatArray(3)

        for (o in orbs) {
            worldToView(r, o.wx, o.wy, o.wz, v)
            val t = 1f - o.life.coerceIn(0f, 1f)
            val col = Color.rgb((90 + 165 * t).toInt(), (220 - 120 * t).toInt(), (255 - 195 * t).toInt())
            items.add(Item(2, v[0], v[1], v[2], 0f, 0f, 0f, ORB_R * (0.55f + 0.45f * o.life), col, v[2]))
        }
        for (p in pops) {
            worldToView(r, p.wx, p.wy, p.wz, v)
            val k = p.age / 0.5f
            val alpha = ((1f - k) * 255f).toInt().coerceIn(0, 255)
            items.add(Item(3, v[0], v[1], v[2], 0f, 0f, 0f, ORB_R * (1f + 2.5f * k), Color.argb(alpha, 255, 255, 255), v[2]))
        }
        for (h in tips) {
            var i = 0
            while (i < BONES.size) {
                val a = BONES[i]
                val b = BONES[i + 1]
                items.add(
                    Item(
                        1,
                        h.p[a * 3], h.p[a * 3 + 1], h.p[a * 3 + 2],
                        h.p[b * 3], h.p[b * 3 + 1], h.p[b * 3 + 2],
                        0.010f, BONE_COLOR, (h.p[a * 3 + 2] + h.p[b * 3 + 2]) * 0.5f
                    )
                )
                i += 2
            }
            for (j in 0 until 21) {
                val tip = j in TIPS
                items.add(
                    Item(
                        0, h.p[j * 3], h.p[j * 3 + 1], h.p[j * 3 + 2], 0f, 0f, 0f,
                        if (tip) 0.012f else 0.008f,
                        if (tip) TIP_COLOR else Color.WHITE,
                        h.p[j * 3 + 2]
                    )
                )
            }
        }
        items.sortByDescending { it.depth }
        return items
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceAtMost(0.05f)
        lastNanos = now

        val r = rot
        update(dt, r)

        for (i in 0 until STAR_N) {
            worldToView(r, starW[i * 3], starW[i * 3 + 1], starW[i * 3 + 2], tmp)
            starV[i * 3] = tmp[0]; starV[i * 3 + 1] = tmp[1]; starV[i * 3 + 2] = tmp[2]
        }
        if (hasHead) {
            for (s in 0 until FLOOR_N * 2) {
                worldToView(r, floorW[s * 3], floorW[s * 3 + 1], floorW[s * 3 + 2], tmp)
                floorV[s * 3] = tmp[0]; floorV[s * 3 + 1] = tmp[1]; floorV[s * 3 + 2] = tmp[2]
            }
        }
        val items = buildItems(r)

        canvas.drawColor(Color.rgb(6, 8, 20))
        val half = width / 2f
        for (eye in 0..1) {
            canvas.save()
            canvas.clipRect(eye * half, 0f, (eye + 1) * half, height.toFloat())
            canvas.translate(eye * half, 0f)
            drawEye(canvas, half, height.toFloat(), if (eye == 0) -IPD / 2f else IPD / 2f, items)
            canvas.restore()
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawRect(half - 2f, 0f, half + 2f, height.toFloat(), paint)

        postInvalidateOnAnimation()
    }

    private fun drawEye(c: Canvas, w: Float, h: Float, eyeOff: Float, items: List<Item>) {
        val f = w * 0.55f
        val cx = w / 2f
        val cy = h / 2f

        // stars
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(170, 200, 215, 255)
        for (i in 0 until STAR_N) {
            val z = starV[i * 3 + 2]
            if (z > 0.3f) c.drawCircle(cx + f * (starV[i * 3] - eyeOff) / z, cy - f * starV[i * 3 + 1] / z, 2.2f, paint)
        }

        // floor grid
        if (hasHead) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = Color.argb(110, 70, 110, 230)
            for (s in 0 until FLOOR_N) {
                var ax = floorV[s * 6]; var ay = floorV[s * 6 + 1]; var az = floorV[s * 6 + 2]
                var bx = floorV[s * 6 + 3]; var by = floorV[s * 6 + 4]; var bz = floorV[s * 6 + 5]
                if (az < NEAR && bz < NEAR) continue
                if (az < NEAR) {
                    val t = (NEAR - az) / (bz - az)
                    ax += t * (bx - ax); ay += t * (by - ay); az = NEAR
                } else if (bz < NEAR) {
                    val t = (NEAR - bz) / (az - bz)
                    bx += t * (ax - bx); by += t * (ay - by); bz = NEAR
                }
                c.drawLine(
                    cx + f * (ax - eyeOff) / az, cy - f * ay / az,
                    cx + f * (bx - eyeOff) / bz, cy - f * by / bz, paint
                )
            }
        }

        // orbs, hand, pops (far to near)
        for (m in items) {
            when (m.kind) {
                1 -> {
                    if (m.z1 < NEAR || m.z2 < NEAR) continue
                    paint.style = Paint.Style.STROKE
                    paint.color = m.color
                    paint.strokeWidth = (m.size * f / m.depth).coerceAtLeast(2f)
                    c.drawLine(
                        cx + f * (m.x1 - eyeOff) / m.z1, cy - f * m.y1 / m.z1,
                        cx + f * (m.x2 - eyeOff) / m.z2, cy - f * m.y2 / m.z2, paint
                    )
                }
                else -> {
                    if (m.z1 < NEAR) continue
                    val sx = cx + f * (m.x1 - eyeOff) / m.z1
                    val sy = cy - f * m.y1 / m.z1
                    val rad = (m.size * f / m.z1).coerceAtLeast(2f)
                    when (m.kind) {
                        0 -> {
                            paint.style = Paint.Style.FILL
                            paint.color = m.color
                            c.drawCircle(sx, sy, rad, paint)
                        }
                        2 -> {
                            paint.style = Paint.Style.FILL
                            paint.color = Color.argb(70, Color.red(m.color), Color.green(m.color), Color.blue(m.color))
                            c.drawCircle(sx, sy, rad * 1.5f, paint)
                            paint.color = m.color
                            c.drawCircle(sx, sy, rad, paint)
                        }
                        3 -> {
                            paint.style = Paint.Style.STROKE
                            paint.strokeWidth = 4f
                            paint.color = m.color
                            c.drawCircle(sx, sy, rad, paint)
                        }
                    }
                }
            }
        }

        // HUD (locked to your head)
        val hz = 1.2f
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = h * 0.06f
        val hx = cx + f * (0f - eyeOff) / hz
        val hy = cy - f * 0.30f / hz
        c.drawText("Score $score", hx, hy, paint)
        paint.textSize = h * 0.045f
        c.drawText("Lives $lives", hx, hy + h * 0.07f, paint)

        if (lives <= 0) {
            paint.textSize = h * 0.09f
            c.drawText("Game over", hx, cy, paint)
            paint.textSize = h * 0.05f
            c.drawText("Score $score - tap to restart", hx, cy + h * 0.09f, paint)
        } else if (tips.isEmpty() && score == 0) {
            paint.textSize = h * 0.05f
            c.drawText("Raise a hand in front of the camera", hx, cy + f * 0.25f / hz, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN && lives <= 0) {
            score = 0
            lives = 5
            orbs.clear()
            pops.clear()
            spawnTimer = 0.5f
        }
        return true
    }
}
