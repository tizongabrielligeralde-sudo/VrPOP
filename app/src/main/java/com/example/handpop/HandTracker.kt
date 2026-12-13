package com.example.handpop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlin.math.sqrt

/** 21 landmarks as x,y,z triples in meters: x right, y up, z forward (away from you). */
class HandPose(val p: FloatArray)

class HandTracker(
    context: Context,
    private val onHands: (List<HandPose>) -> Unit
) {
    private companion object {
        const val F = 0.96f      // assumed camera focal length (image-height units)
        const val PALM_M = 0.09f // wrist to middle-knuckle length in meters
    }

    private val landmarker: HandLandmarker
    private val prevPts = arrayOfNulls<FloatArray>(2)
    private val prevDepth = floatArrayOf(-1f, -1f)

    init {
        val base = BaseOptions.builder()
            .setModelAssetPath("hand_landmarker.task")
            .build()

        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setResultListener { result, input ->
                val aspect = input.width.toFloat() / input.height.toFloat()
                val hands = ArrayList<HandPose>()

                result.landmarks().forEachIndexed { idx, lm ->
                    if (idx >= 2 || lm.size < 21) return@forEachIndexed

                    val dx = (lm[9].x() - lm[0].x()) * aspect
                    val dy = lm[9].y() - lm[0].y()
                    val dz = (lm[9].z() - lm[0].z()) * aspect
                    val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.02f)

                    val rawDepth = (F * PALM_M / d).coerceIn(0.15f, 1.0f)
                    val old = prevDepth[idx]
                    val depth = if (old < 0f) rawDepth else old + 0.35f * (rawDepth - old)
                    prevDepth[idx] = depth

                    val k = depth / F
                    val pts = FloatArray(63)
                    for (i in 0 until 21) {
                        pts[i * 3] = (lm[i].x() - 0.5f) * aspect * k
                        pts[i * 3 + 1] = (0.5f - lm[i].y()) * k
                        pts[i * 3 + 2] = depth + lm[i].z() * aspect * k
                    }
                    val prev = prevPts[idx]
                    if (prev != null) {
                        for (j in 0 until 63) pts[j] = prev[j] + 0.55f * (pts[j] - prev[j])
                    }
                    prevPts[idx] = pts
                    hands.add(HandPose(pts.copyOf()))
                }
                for (i in result.landmarks().size until 2) {
                    prevPts[i] = null
                    prevDepth[i] = -1f
                }
                onHands(hands)
            }
            .setErrorListener { e -> Log.e("HandTracker", "MediaPipe error", e) }
            .build()

        landmarker = HandLandmarker.createFromOptions(context, options)
    }

    fun detect(image: ImageProxy) {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        val rotation = image.imageInfo.rotationDegrees.toFloat()
        image.use { bitmap.copyPixelsFromBuffer(it.planes[0].buffer) }

        val matrix = Matrix().apply { postRotate(rotation) }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)

        landmarker.detectAsync(BitmapImageBuilder(upright).build(), SystemClock.uptimeMillis())
    }

    fun close() = landmarker.close()
}
