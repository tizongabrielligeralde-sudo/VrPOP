package com.example.handpop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.random.Random

class GameView(context: Context) : View(context) {

    private class Target(val x: Float, val y: Float, val z: Float, val r: Float) {
        var life = 1f
    }

    @Volatile
    var tips: List<PointF> = emptyList()

    private val targets = mutableListOf<Target>()
    private var score = 0
    private var lives = 5
    private var spawnTimer = 0f
    private var lastNanos = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcRect = RectF()

    private val disparity = 0.012f

    private fun update(dt: Float) {
        if (lives <= 0) return

        spawnTimer -= dt
        if (spawnTimer <= 0f) {
            val speedUp = (score * 0.02f).coerceAtMost(0.6f)
            spawnTimer = 1.1f - speedUp
            targets += Target(
                x = Random.nextFloat() * 0.7f + 0.15f,
                y = Random.nextFloat() * 0.6f + 0.2f,
                z = Random.nextFloat() * 0.6f + 0.4f,
                r = 0.07f
            )
        }

        val half = width / 2f
        val aspect = if (height > 0) half / height else 1f
        val fingers = tips

        val it = targets.iterator()
        while (it.hasNext()) {
            val t = it.next()
            t.life -= dt / (3.5f - (score * 0.03f).coerceAtMost(1.5f))

            val hit = fingers.any { f ->
                hypot((f.x - t.x) * aspect, f.y - t.y) < t.r + 0.04f
            }
            if (hit) {
                score++
                it.remove()
            } else if (t.life <= 0f) {
                lives--
                it.remove()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceAtMost(0.05f)
        lastNanos = now
        update(dt)

        canvas.drawColor(Color.rgb(8, 10, 24))
        val half = width / 2f
        for (eye in 0..1) {
            canvas.save()
            canvas.clipRect(eye * half, 0f, (eye + 1) * half, height.toFloat())
            canvas.translate(eye * half, 0f)
            drawEye(canvas, half, height.toFloat(), if (eye == 0) 1f else -1f)
            canvas.restore()
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawRect(half - 2f, 0f, half + 2f, height.toFloat(), paint)

        postInvalidateOnAnimation()
    }

    private fun drawEye(c: Canvas, w: Float, h: Float, sign: Float) {
        for (t in targets) {
            val cx = (t.x + sign * disparity * t.z) * w
            val cy = t.y * h
            val radius = t.r * h * (0.6f + 0.6f * t.z)

            paint.style = Paint.Style.FILL
            paint.color = Color.argb(70, 80, 200, 255)
            c.drawCircle(cx, cy, radius * 1.5f, paint)
            paint.color = Color.rgb(90, 220, 255)
            c.drawCircle(cx, cy, radius, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = h * 0.012f
            paint.color = Color.rgb(255, 200, 60)
            arcRect.set(cx - radius * 1.25f, cy - radius * 1.25f, cx + radius * 1.25f, cy + radius * 1.25f)
            c.drawArc(arcRect, -90f, 360f * t.life.coerceIn(0f, 1f), false, paint)
        }

        paint.style = Paint.Style.FILL
        for (f in tips) {
            paint.color = Color.argb(120, 255, 255, 255)
            c.drawCircle((f.x + sign * disparity * 0.8f) * w, f.y * h, h * 0.045f, paint)
            paint.color = Color.WHITE
            c.drawCircle((f.x + sign * disparity * 0.8f) * w, f.y * h, h * 0.018f, paint)
        }

        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = h * 0.07f
        c.drawText("Score $score", w / 2f + sign * disparity * w * 0.5f, h * 0.12f, paint)
        paint.textSize = h * 0.05f
        c.drawText("♥".repeat(lives.coerceAtLeast(0)), w / 2f + sign * disparity * w * 0.5f, h * 0.19f, paint)

        if (lives <= 0) {
            paint.textSize = h * 0.09f
            c.drawText("Game over", w / 2f, h * 0.45f, paint)
            paint.textSize = h * 0.05f
            c.drawText("Score $score — tap to restart", w / 2f, h * 0.55f, paint)
        } else if (tips.isEmpty() && score == 0 && targets.isEmpty()) {
            paint.textSize = h * 0.05f
            c.drawText("Raise a hand in front of the camera", w / 2f, h * 0.55f, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN && lives <= 0) {
            score = 0
            lives = 5
            targets.clear()
            spawnTimer = 0.5f
        }
        return true
    }
}
