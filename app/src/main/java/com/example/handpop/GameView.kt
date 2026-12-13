package com.example.handpop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class GameView(context: Context) : View(context), SensorEventListener {

    private class Orb(val wx: Float, val wy: Float, val wz: Float) { var life = 1f }
    private class Pop(val wx: Float, val wy: Float, val wz: Float) { var age = 0f }
    private class Dummy(val wx: Float, val wy: Float, val wz: Float) {
        var hp = 3
        var life = 1f
        var hit = 0f
        var cool = 0f
    }
    private class Bit(
        var x: Float, var y: Float, var z: Float,
        var vx: Float, var vy: Float, var vz: Float,
        val color: Int
    ) { var life = 1f }

    // kind: 0 = dot, 1 = thick line, 2 = orb, 3 = ring, 4 = particle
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
        const val BLADE = 0.5f
        const val MENU_N = 12
        val DEFAULT_R = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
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

    @Volatile
    var tips: List<HandPose> = emptyList()

    // ---------- settings (saved) ----------
    private val prefs = context.getSharedPreferences("handpop_settings", Context.MODE_PRIVATE)
    private var mode = prefs.getInt("mode", 0)               // 0 orbs, 1 sword
    private var ipd = prefs.getFloat("ipd", 0.04f)           // eye separation (m)
    private var zoom = prefs.getFloat("zoom", 0.55f)         // lens zoom
    private var distort = prefs.getFloat("distort", 0.12f)   // lens correction
    private var vshift = prefs.getFloat("vshift", 0f)        // vertical shift
    private var gyroOn = prefs.getBoolean("gyroOn", true)
    private var gyroSens = prefs.getFloat("gyroSens", 1f)
    private var gyroFlip = prefs.getBoolean("gyroFlip", false)

    private var settingsOpen = false
    private var sel = 0

    // title menu
    private var menuOpen = true
    private var menuSel = 0
    private var fromMenu = false

    @Volatile private var swordHeld = false

    private fun save() {
        prefs.edit()
            .putInt("mode", mode).putFloat("ipd", ipd).putFloat("zoom", zoom)
            .putFloat("distort", distort).putFloat("vshift", vshift)
            .putBoolean("gyroOn", gyroOn).putFloat("gyroSens", gyroSens)
            .putBoolean("gyroFlip", gyroFlip).apply()
    }

    private fun step(v: Float, s: Float, lo: Float, hi: Float): Float {
        val n = v + s
        return if (n > hi + 0.0001f) lo else (n * 1000f).roundToInt() / 1000f
    }

    private fun settingLine(i: Int): String = when (i) {
        0 -> "Game: " + if (mode == 0) "Orbs" else "Sword"
        1 -> "Eye separation: ${(ipd * 1000f).roundToInt()} mm"
        2 -> "Lens zoom: ${(zoom * 100f).roundToInt()}"
        3 -> "Lens correction: ${(distort * 100f).roundToInt()}"
        4 -> "Vertical shift: ${(vshift * 100f).roundToInt()}"
        5 -> "Gyroscope: " + if (gyroOn) "On" else "Off"
        6 -> "Gyro speed: ${(gyroSens * 100f).roundToInt()}%"
        7 -> "Turn direction: " + if (gyroFlip) "Flipped" else "Normal"
        8 -> "Recenter view"
        9 -> "Reset defaults"
        10 -> "Main menu"
        else -> "Close"
    }

    private fun activate(i: Int) {
        when (i) {
            0 -> { mode = 1 - mode; swordHeld = false; resetGame() }
            1 -> ipd = step(ipd, 0.005f, 0f, 0.08f)
            2 -> zoom = step(zoom, 0.05f, 0.35f, 0.85f)
            3 -> distort = step(distort, 0.05f, 0f, 0.4f)
            4 -> vshift = step(vshift, 0.025f, -0.15f, 0.15f)
            5 -> gyroOn = !gyroOn
            6 -> gyroSens = step(gyroSens, 0.1f, 0.5f, 2f)
            7 -> gyroFlip = !gyroFlip
            8 -> needRecenter = true
            9 -> {
                ipd = 0.04f; zoom = 0.55f; distort = 0.12f; vshift = 0f
                gyroOn = true; gyroSens = 1f; gyroFlip = false
                needRecenter = true
            }
            10 -> {
                settingsOpen = false
                fromMenu = false
                menuOpen = true
                menuSel = 0
            }
            else -> {
                settingsOpen = false
                if (fromMenu) {
                    fromMenu = false
                    menuOpen = true
                    menuSel = 0
                }
            }
        }
        save()
    }

    // ---------- game state ----------
    private val orbs = ArrayList<Orb>()
    private val pops = ArrayList<Pop>()
    private val dummies = ArrayList<Dummy>()
    private val bits = ArrayList<Bit>()
    private var score = 0
    private var lives = 5
    private var spawnTimer = 0.6f
    private var lastNanos = 0L

    private fun resetGame() {
        score = 0
        lives = 5
        orbs.clear(); pops.clear(); dummies.clear(); bits.clear()
        spawnTimer = 0.6f
    }

    // ---------- drawing helpers ----------
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val tmp = FloatArray(3)
    private val tmp3 = FloatArray(3)
    private val pt = FloatArray(2)
    private val dv = FloatArray(18)
    private val starV = FloatArray(STAR_N * 3)
    private val floorV = FloatArray(FLOOR_N * 6)
    private var pf = 1f
    private var pcx = 1f
    private var pcy = 1f
    private var peye = 0f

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

    /** Projects a view-space point into the current eye. Result in pt. Applies lens correction. */
    private fun proj(x: Float, y: Float, z: Float) {
        var px = pf * (x - peye) / z
        var py = pf * y / z
        if (distort > 0f) {
            val rx = px / pcx
            val ry = py / pcx
            val k = 1f + distort * (rx * rx + ry * ry)
            px *= k
            py *= k
        }
        pt[0] = pcx + px
        pt[1] = pcy - py
    }

    // ---------- head tracking ----------
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Volatile private var sensorR: FloatArray? = null
    @Volatile private var hasHead = false
    @Volatile private var needRecenter = true
    private var yaw0 = 0f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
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
        sensorR = out
        hasHead = true
    }

    private fun wrapPi(a: Float): Float {
        val pi = PI.toFloat()
        val twoPi = 2f * pi
        var x = a
        while (x > pi) x -= twoPi
        while (x < -pi) x += twoPi
        return x
    }

    private val headOut = FloatArray(9)

    /** Head orientation after gyro settings (on/off, speed, flip, recenter). */
    private fun headMatrix(): FloatArray {
        val s = sensorR
        if (!gyroOn || s == null) return DEFAULT_R

        val fx = -s[2]; val fy = -s[5]; val fz = -s[8]
        val yaw = atan2(fx, fy)
        val pitch = asin(fz.coerceIn(-1f, 1f))
        if (needRecenter) { yaw0 = yaw; needRecenter = false }

        var rx = fy; var ry = -fx
        val rl = sqrt(rx * rx + ry * ry)
        if (rl < 0.001f) return DEFAULT_R
        rx /= rl; ry /= rl
        val ux = ry * fz
        val uy = -rx * fz
        val uz = rx * fy - ry * fx
        val dx = s[0]; val dy = s[3]; val dz = s[6]
        val roll = atan2(dx * ux + dy * uy + dz * uz, dx * rx + dy * ry)

        val flip = if (gyroFlip) -1f else 1f
        val y2 = wrapPi(yaw - yaw0) * gyroSens * flip
        val p2 = (pitch * gyroSens).coerceIn(-1.45f, 1.45f)

        val f2x = cos(p2) * sin(y2)
        val f2y = cos(p2) * cos(y2)
        val f2z = sin(p2)

        var r2x = f2y; var r2y = -f2x
        val r2l = sqrt(r2x * r2x + r2y * r2y).coerceAtLeast(0.0001f)
        r2x /= r2l; r2y /= r2l
        val u2x = r2y * f2z
        val u2y = -r2x * f2z
        val u2z = r2x * f2y - r2y * f2x

        val cr = cos(roll); val sr = sin(roll)
        val rtx = cr * r2x + sr * u2x
        val rty = cr * r2y + sr * u2y
        val rtz = sr * u2z
        val upx = -sr * r2x + cr * u2x
        val upy = -sr * r2y + cr * u2y
        val upz = cr * u2z

        headOut[0] = rtx; headOut[3] = rty; headOut[6] = rtz
        headOut[1] = upx; headOut[4] = upy; headOut[7] = upz
        headOut[2] = -f2x; headOut[5] = -f2y; headOut[8] = -f2z
        return headOut
    }

    // world: x east, y north, z up.  view: x right, y up, z forward.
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

    // ---------- shared game logic ----------
    private fun spawnBits(wx: Float, wy: Float, wz: Float, n: Int, speed: Float, base: Int) {
        for (i in 0 until n) {
            val a = Random.nextFloat() * 6.2832f
            val e = Random.nextFloat() * 2f - 0.6f
            val sp = speed * (0.4f + Random.nextFloat())
            val c = if (Random.nextInt(3) == 0) Color.rgb(120, 85, 50) else base
            bits.add(Bit(wx, wy, wz, cos(a) * sp, sin(a) * sp, e * sp, c))
        }
    }

    private fun updateBits(dt: Float) {
        val it = bits.iterator()
        while (it.hasNext()) {
            val b = it.next()
            b.x += b.vx * dt; b.y += b.vy * dt; b.z += b.vz * dt
            b.vz -= 3f * dt
            b.life -= dt / 0.9f
            if (b.life <= 0f) it.remove()
        }
    }

    private fun update(dt: Float, r: FloatArray) {
        for (p in pops) p.age += dt
        pops.removeAll { it.age > 0.5f }
        updateBits(dt)
        for (d in dummies) {
            d.hit = (d.hit - dt * 3f).coerceAtLeast(0f)
            d.cool = (d.cool - dt).coerceAtLeast(0f)
        }
        if (lives <= 0) return
        if (mode == 0) updateOrbs(dt, r) else updateDummies(dt, r)
    }

    // ---------- orbs mode ----------
    private fun spawnOrb(r: FloatArray) {
        val yaw = (Random.nextFloat() * 2f - 1f) * 0.38f
        val pitch = (Random.nextFloat() * 2f - 1f) * 0.26f
        val d = 0.4f + Random.nextFloat() * 0.3f
        viewToWorld(r, d * cos(pitch) * sin(yaw), d * sin(pitch), d * cos(pitch) * cos(yaw), tmp)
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

    private fun updateOrbs(dt: Float, r: FloatArray) {
        spawnTimer -= dt
        if (spawnTimer <= 0f && orbs.size < 6) {
            spawnOrb(r)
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

    // ---------- sword mode ----------
    private val sTip = Array(2) { FloatArray(3) }
    private val sBase = Array(2) { FloatArray(3) }
    private val sDir = Array(2) { FloatArray(3) }
    private val sVel = Array(2) { FloatArray(3) }
    private val sOn = BooleanArray(2)
    private var lastHands: List<HandPose>? = null
    private var lastHandsT = 0L

    private fun updateSwords(hs: List<HandPose>) {
        if (hs === lastHands) return
        val now = System.nanoTime()
        val dtH = ((now - lastHandsT) / 1e9f).coerceIn(0.01f, 0.2f)
        lastHands = hs
        lastHandsT = now
        for (i in 0..1) {
            if (i >= hs.size) { sOn[i] = false; continue }
            val p = hs[i].p
            if (!swordHeld) { sOn[i] = false; continue }
            var dx = p[27] - p[0]
            var dy = p[28] - p[1]
            var dz = p[29] - p[2]
            val l = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.0001f)
            dx /= l; dy /= l; dz /= l
            val tx = p[27] + dx * BLADE
            val ty = p[28] + dy * BLADE
            val tz = p[29] + dz * BLADE
            val tip = sTip[i]
            if (!sOn[i]) {
                tip[0] = tx; tip[1] = ty; tip[2] = tz
                sVel[i][0] = 0f; sVel[i][1] = 0f; sVel[i][2] = 0f
                sOn[i] = true
            } else {
                val a = 0.6f
                val nx = tip[0] + a * (tx - tip[0])
                val ny = tip[1] + a * (ty - tip[1])
                val nz = tip[2] + a * (tz - tip[2])
                val v = sVel[i]
                v[0] = v[0] * 0.4f + 0.6f * (nx - tip[0]) / dtH
                v[1] = v[1] * 0.4f + 0.6f * (ny - tip[1]) / dtH
                v[2] = v[2] * 0.4f + 0.6f * (nz - tip[2]) / dtH
                tip[0] = nx; tip[1] = ny; tip[2] = nz
            }
            sBase[i][0] = p[27]; sBase[i][1] = p[28]; sBase[i][2] = p[29]
            sDir[i][0] = dx; sDir[i][1] = dy; sDir[i][2] = dz
        }
    }

    private fun swordSpeed(i: Int): Float {
        val v = sVel[i]
        return sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    }

    private fun putView(out: FloatArray, i: Int, r: FloatArray, x: Float, y: Float, z: Float) {
        worldToView(r, x, y, z, tmp3)
        out[i * 3] = tmp3[0]; out[i * 3 + 1] = tmp3[1]; out[i * 3 + 2] = tmp3[2]
    }

    /** out: 0 pelvis, 1 neck, 2 head, 3 left arm, 4 right arm, 5 floor (view space) */
    private fun dummyPoints(d: Dummy, r: FloatArray, out: FloatArray) {
        val len = sqrt(d.wx * d.wx + d.wy * d.wy).coerceAtLeast(0.01f)
        val ux = d.wx / len
        val uy = d.wy / len
        val qx = -uy
        val qy = ux
        val sway = d.hit * 0.05f
        val nx = d.wx + ux * sway
        val ny = d.wy + uy * sway
        putView(out, 0, r, d.wx, d.wy, d.wz)
        putView(out, 1, r, nx, ny, d.wz + 0.22f)
        putView(out, 2, r, nx, ny, d.wz + 0.275f)
        putView(out, 3, r, nx - qx * 0.10f, ny - qy * 0.10f, d.wz + 0.20f)
        putView(out, 4, r, nx + qx * 0.10f, ny + qy * 0.10f, d.wz + 0.20f)
        putView(out, 5, r, d.wx, d.wy, FLOOR_Z)
    }

    private fun distSeg(
        px: Float, py: Float, pz: Float,
        a: FloatArray, ia: Int, b: FloatArray, ib: Int
    ): Float {
        val ax = a[ia * 3]; val ay = a[ia * 3 + 1]; val az = a[ia * 3 + 2]
        val abx = b[ib * 3] - ax; val aby = b[ib * 3 + 1] - ay; val abz = b[ib * 3 + 2] - az
        val ab2 = abx * abx + aby * aby + abz * abz
        var t = if (ab2 < 1e-8f) 0f else ((px - ax) * abx + (py - ay) * aby + (pz - az) * abz) / ab2
        t = t.coerceIn(0f, 1f)
        val dx = ax + abx * t - px
        val dy = ay + aby * t - py
        val dz = az + abz * t - pz
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun spawnDummy(r: FloatArray) {
        viewToWorld(r, 0f, 0f, 1f, tmp)
        val heading = atan2(tmp[0], tmp[1])
        for (attempt in 0 until 6) {
            val a = heading + (Random.nextFloat() * 2f - 1f) * 0.5f
            val dist = 0.55f + Random.nextFloat() * 0.3f
            val x = dist * sin(a)
            val y = dist * cos(a)
            val clear = dummies.none {
                val dx = it.wx - x
                val dy = it.wy - y
                dx * dx + dy * dy < 0.18f * 0.18f
            }
            if (clear) {
                dummies.add(Dummy(x, y, -0.42f + Random.nextFloat() * 0.25f))
                return
            }
        }
    }

    private fun updateDummies(dt: Float, r: FloatArray) {
        spawnTimer -= dt
        if (spawnTimer <= 0f && dummies.size < 3) {
            spawnDummy(r)
            spawnTimer = 2.2f - (score * 0.03f).coerceAtMost(1f)
        }

        val lifeSpan = 9f - (score * 0.05f).coerceAtMost(4f)
        val it = dummies.iterator()
        while (it.hasNext()) {
            val d = it.next()
            d.life -= dt / lifeSpan
            if (d.life <= 0f) {
                lives--
                spawnBits(d.wx, d.wy, d.wz + 0.15f, 8, 0.5f, Color.rgb(150, 150, 150))
                it.remove()
            }
        }

        swordHits(r)
    }

    private fun swordHits(r: FloatArray) {
        val it = dummies.iterator()
        while (it.hasNext()) {
            val d = it.next()
            if (d.cool > 0f) continue
            dummyPoints(d, r, dv)
            var killed = false
            for (i in 0..1) {
                if (!sOn[i]) continue
                val v = sVel[i]
                val dir = sDir[i]
                val speed = swordSpeed(i)
                val along = v[0] * dir[0] + v[1] * dir[1] + v[2] * dir[2]
                val stab = along > 0.9f && along > 0.7f * speed
                if (!stab && speed < 1.1f) continue

                var hit = false
                var hx = 0f; var hy = 0f; var hz = 0f
                for (k in 0..6) {
                    val t = BLADE * k / 6f
                    val sx = sBase[i][0] + dir[0] * t
                    val sy = sBase[i][1] + dir[1] * t
                    val sz = sBase[i][2] + dir[2] * t
                    if (distSeg(sx, sy, sz, dv, 0, dv, 1) < 0.055f ||
                        distSeg(sx, sy, sz, dv, 3, dv, 4) < 0.035f ||
                        distSeg(sx, sy, sz, dv, 2, dv, 2) < 0.06f
                    ) {
                        hit = true; hx = sx; hy = sy; hz = sz
                        break
                    }
                }
                if (!hit) continue

                val dmg = if (stab) 2 else 1
                d.hp -= dmg
                d.hit = 1f
                d.cool = 0.25f
                viewToWorld(r, hx, hy, hz, tmp)
                spawnBits(tmp[0], tmp[1], tmp[2], 6, 0.9f, Color.rgb(230, 200, 120))
                if (d.hp <= 0) {
                    score += dmg + 5
                    spawnBits(d.wx, d.wy, d.wz + 0.12f, 28, 1.6f, Color.rgb(230, 200, 120))
                    killed = true
                } else {
                    score += dmg
                }
                break
            }
            if (killed) it.remove()
        }
    }

    // ---------- scene ----------
    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun lineItem(a: FloatArray, ia: Int, b: FloatArray, ib: Int, size: Float, color: Int): Item =
        Item(
            1,
            a[ia * 3], a[ia * 3 + 1], a[ia * 3 + 2],
            b[ib * 3], b[ib * 3 + 1], b[ib * 3 + 2],
            size, color, (a[ia * 3 + 2] + b[ib * 3 + 2]) * 0.5f
        )

    private fun buildItems(r: FloatArray): List<Item> {
        val items = ArrayList<Item>()
        val v = FloatArray(3)

        // orbs and pops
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

        // dummies
        val wood = Color.rgb(110, 75, 45)
        for (d in dummies) {
            dummyPoints(d, r, dv)
            val flash = d.hit.coerceIn(0f, 1f)
            val burlap = blend(Color.rgb(196, 160, 104), Color.WHITE, flash)
            val light = blend(Color.rgb(215, 185, 130), Color.WHITE, flash)
            items.add(lineItem(dv, 5, dv, 0, 0.012f, wood))
            items.add(lineItem(dv, 0, dv, 1, 0.05f, burlap))
            items.add(lineItem(dv, 3, dv, 4, 0.024f, burlap))
            items.add(Item(0, dv[6], dv[7], dv[8], 0f, 0f, 0f, 0.055f, light, dv[8]))
            val mx = (dv[0] + dv[3]) * 0.5f
            val my = (dv[1] + dv[4]) * 0.5f
            val mz = (dv[2] + dv[5]) * 0.5f
            items.add(Item(0, mx, my, mz - 0.01f, 0f, 0f, 0f, 0.022f, Color.rgb(200, 50, 50), mz - 0.01f))
            val life = d.life.coerceIn(0f, 1f)
            val bar = blend(Color.rgb(230, 70, 60), Color.rgb(90, 220, 110), life)
            val bx = dv[6]; val by = dv[7] + 0.09f; val bz = dv[8]
            items.add(Item(1, bx - 0.06f, by, bz, bx - 0.06f + 0.12f * life, by, bz, 0.008f, bar, bz))
        }

        // particles
        for (b in bits) {
            worldToView(r, b.x, b.y, b.z, v)
            val a = (b.life.coerceIn(0f, 1f) * 255f).toInt()
            items.add(Item(4, v[0], v[1], v[2], 0f, 0f, 0f, 0.008f,
                Color.argb(a, Color.red(b.color), Color.green(b.color), Color.blue(b.color)), v[2]))
        }

        // hands
        for (h in tips) {
            var i = 0
            while (i < BONES.size) {
                val a = BONES[i]
                val b = BONES[i + 1]
                items.add(Item(1,
                    h.p[a * 3], h.p[a * 3 + 1], h.p[a * 3 + 2],
                    h.p[b * 3], h.p[b * 3 + 1], h.p[b * 3 + 2],
                    0.010f, BONE_COLOR, (h.p[a * 3 + 2] + h.p[b * 3 + 2]) * 0.5f))
                i += 2
            }
            for (j in 0 until 21) {
                val tip = j in TIPS
                items.add(Item(0, h.p[j * 3], h.p[j * 3 + 1], h.p[j * 3 + 2], 0f, 0f, 0f,
                    if (tip) 0.012f else 0.008f,
                    if (tip) TIP_COLOR else Color.WHITE, h.p[j * 3 + 2]))
            }
        }

        // swords
        if (mode == 1) {
            for (i in 0..1) {
                if (!sOn[i]) continue
                val d = sDir[i]
                val b = sBase[i]
                val t = sTip[i]
                val fast = swordSpeed(i) > 1.1f
                val bladeColor = if (fast) Color.rgb(150, 245, 255) else Color.rgb(215, 220, 230)
                items.add(Item(1, b[0] - d[0] * 0.06f, b[1] - d[1] * 0.06f, b[2] - d[2] * 0.06f,
                    b[0], b[1], b[2], 0.016f, Color.rgb(95, 60, 35), b[2]))
                items.add(Item(1, b[0], b[1], b[2], t[0], t[1], t[2], 0.013f, bladeColor, (b[2] + t[2]) * 0.5f))
                items.add(Item(0, b[0], b[1], b[2], 0f, 0f, 0f, 0.022f, Color.rgb(240, 190, 60), b[2] - 0.002f))
                items.add(Item(0, t[0], t[1], t[2], 0f, 0f, 0f, 0.01f, Color.WHITE, t[2]))
            }
        }

        items.sortByDescending { it.depth }
        return items
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceAtMost(0.05f)
        lastNanos = now

        val r = headMatrix()
        val hs = tips
        if (mode == 1) updateSwords(hs)
        if (!settingsOpen && !menuOpen) update(dt, r)

        for (i in 0 until STAR_N) {
            worldToView(r, starW[i * 3], starW[i * 3 + 1], starW[i * 3 + 2], tmp)
            starV[i * 3] = tmp[0]; starV[i * 3 + 1] = tmp[1]; starV[i * 3 + 2] = tmp[2]
        }
        for (s in 0 until FLOOR_N * 2) {
            worldToView(r, floorW[s * 3], floorW[s * 3 + 1], floorW[s * 3 + 2], tmp)
            floorV[s * 3] = tmp[0]; floorV[s * 3 + 1] = tmp[1]; floorV[s * 3 + 2] = tmp[2]
        }
        val items = buildItems(r)

        canvas.drawColor(Color.rgb(6, 8, 20))
        val half = width / 2f
        for (eye in 0..1) {
            canvas.save()
            canvas.clipRect(eye * half, 0f, (eye + 1) * half, height.toFloat())
            canvas.translate(eye * half, 0f)
            drawEye(canvas, half, height.toFloat(), if (eye == 0) -ipd / 2f else ipd / 2f, items)
            canvas.restore()
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawRect(half - 2f, 0f, half + 2f, height.toFloat(), paint)

        postInvalidateOnAnimation()
    }

    private fun drawEye(c: Canvas, w: Float, h: Float, eyeOff: Float, items: List<Item>) {
        pf = w * zoom
        pcx = w / 2f
        pcy = h / 2f - vshift * h
        peye = eyeOff

        // stars
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(170, 200, 215, 255)
        for (i in 0 until STAR_N) {
            val z = starV[i * 3 + 2]
            if (z > 0.3f) {
                proj(starV[i * 3], starV[i * 3 + 1], z)
                c.drawCircle(pt[0], pt[1], 2.2f, paint)
            }
        }

        // floor grid
        if (hasHead && gyroOn) {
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
                var px = 0f
                var py = 0f
                for (q in 0..8) {
                    val t = q / 8f
                    proj(ax + (bx - ax) * t, ay + (by - ay) * t, az + (bz - az) * t)
                    if (q > 0) c.drawLine(px, py, pt[0], pt[1], paint)
                    px = pt[0]; py = pt[1]
                }
            }
        }

        // scene objects, far to near
        for (m in items) {
            when (m.kind) {
                1 -> {
                    if (m.z1 < NEAR || m.z2 < NEAR) continue
                    proj(m.x1, m.y1, m.z1)
                    val x1 = pt[0]; val y1 = pt[1]
                    proj(m.x2, m.y2, m.z2)
                    paint.style = Paint.Style.STROKE
                    paint.color = m.color
                    paint.strokeWidth = (m.size * pf / m.depth).coerceAtLeast(2f)
                    c.drawLine(x1, y1, pt[0], pt[1], paint)
                }
                else -> {
                    if (m.z1 < NEAR) continue
                    proj(m.x1, m.y1, m.z1)
                    val sx = pt[0]
                    val sy = pt[1]
                    val rad = (m.size * pf / m.z1).coerceAtLeast(2f)
                    when (m.kind) {
                        0, 4 -> {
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
        proj(0f, 0.30f, hz)
        paint.textSize = h * 0.06f
        c.drawText("Score $score", pt[0], pt[1], paint)
        paint.textSize = h * 0.045f
        c.drawText("Lives $lives", pt[0], pt[1] + h * 0.07f, paint)

        if (menuOpen) {
            drawMenu(c, w, h, hz)
        } else if (settingsOpen) {
            drawSettings(c, w, h, hz)
        } else if (lives <= 0) {
            proj(0f, 0f, hz)
            paint.color = Color.WHITE
            paint.textSize = h * 0.09f
            c.drawText("Game over", pt[0], pt[1], paint)
            paint.textSize = h * 0.05f
            c.drawText("Score $score - press a button to restart", pt[0], pt[1] + h * 0.09f, paint)
            paint.textSize = h * 0.035f
            c.drawText("Hold a button for settings / main menu", pt[0], pt[1] + h * 0.15f, paint)
        } else if (tips.isEmpty() && score == 0) {
            proj(0f, -0.25f, hz)
            paint.textSize = h * 0.05f
            c.drawText("Raise a hand in front of the camera", pt[0], pt[1], paint)
            paint.textSize = h * 0.035f
            c.drawText("Hold a button for settings", pt[0], pt[1] + h * 0.06f, paint)
        }

        if (mode == 1 && !swordHeld && !settingsOpen && !menuOpen && lives > 0) {
            proj(0f, -0.34f, hz)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(255, 220, 80)
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = h * 0.04f
            c.drawText("Press a button (or tap) to grab the sword", pt[0], pt[1], paint)
        }
    }

    private fun drawMenu(c: Canvas, w: Float, h: Float, hz: Float) {
        proj(0f, 0f, hz)
        val hx = pt[0]
        val hy = pt[1]
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(205, 8, 10, 30)
        c.drawRect(hx - w * 0.36f, hy - h * 0.32f, hx + w * 0.36f, hy + h * 0.32f, paint)

        paint.textAlign = Paint.Align.CENTER
        paint.color = Color.rgb(110, 200, 255)
        paint.textSize = h * 0.075f
        c.drawText("HANDPOP VR", hx, hy - h * 0.20f, paint)

        val names = arrayOf("Play: Orb Pop", "Play: Sword Training", "Settings")
        paint.textSize = h * 0.05f
        for (i in 0..2) {
            val y = hy - h * 0.04f + i * h * 0.09f
            if (i == menuSel) {
                paint.color = Color.rgb(255, 220, 80)
                c.drawText("> " + names[i] + " <", hx, y, paint)
            } else {
                paint.color = Color.WHITE
                c.drawText(names[i], hx, y, paint)
            }
        }

        paint.textSize = h * 0.03f
        paint.color = Color.rgb(170, 180, 210)
        c.drawText("hold a button = next    press = select", hx, hy + h * 0.28f, paint)
    }

    private fun drawSettings(c: Canvas, w: Float, h: Float, hz: Float) {
        proj(0f, 0f, hz)
        val hx = pt[0]
        val hy = pt[1]
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(200, 8, 10, 30)
        c.drawRect(hx - w * 0.42f, hy - h * 0.40f, hx + w * 0.42f, hy + h * 0.40f, paint)

        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = h * 0.05f
        c.drawText("SETTINGS", hx, hy - h * 0.34f, paint)
        paint.textSize = h * 0.03f
        paint.color = Color.rgb(170, 180, 210)
        c.drawText("hold = next item   press = change", hx, hy - h * 0.29f, paint)

        paint.textSize = h * 0.042f
        for (i in 0 until MENU_N) {
            val y = hy - h * 0.21f + i * h * 0.05f
            if (i == sel) {
                paint.color = Color.rgb(255, 220, 80)
                c.drawText("> " + settingLine(i) + " <", hx, y, paint)
            } else {
                paint.color = Color.WHITE
                c.drawText(settingLine(i), hx, y, paint)
            }
        }
    }

    // ---------- buttons and touch ----------
    // quick press = select / change / grab-drop sword / restart
    // hold ~1 second = next item in whichever menu is open, or open settings in-game
    private var longFired = false
    private val longPressRun = Runnable {
        longFired = true
        if (menuOpen) {
            menuSel = (menuSel + 1) % 3
        } else if (!settingsOpen) {
            settingsOpen = true
            sel = 0
        } else {
            sel = (sel + 1) % MENU_N
        }
    }

    private fun tapAction() {
        if (menuOpen) {
            when (menuSel) {
                0 -> { mode = 0; save(); swordHeld = false; resetGame(); menuOpen = false }
                1 -> { mode = 1; save(); swordHeld = false; resetGame(); menuOpen = false }
                else -> { menuOpen = false; settingsOpen = true; fromMenu = true; sel = 0 }
            }
        } else if (settingsOpen) {
            activate(sel)
        } else if (lives <= 0) {
            resetGame()
        } else if (mode == 1) {
            swordHeld = !swordHeld
        }
    }

    private fun isPadButton(keyCode: Int): Boolean =
        KeyEvent.isGamepadButton(keyCode) ||
            keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isPadButton(keyCode)) {
            if (event.repeatCount == 0) {
                longFired = false
                removeCallbacks(longPressRun)
                postDelayed(longPressRun, 650)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isPadButton(keyCode)) {
            removeCallbacks(longPressRun)
            if (!longFired) tapAction()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longFired = false
                removeCallbacks(longPressRun)
                postDelayed(longPressRun, 650)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRun)
                if (!longFired) tapAction()
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPressRun)
        }
        return true
    }
}
