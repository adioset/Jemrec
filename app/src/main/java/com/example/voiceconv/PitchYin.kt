package com.example.voiceconv

import kotlin.math.sqrt

/**
 * Simple YIN pitch tracker, 100 frames/s. Returns Hz per frame, 0 = unvoiced.
 * This is the weakest part of the pipeline: swap it for an RMVPE/FCPE ONNX model
 * when you want better quality (see README).
 */
object PitchYin {
    private const val F_MIN = 50f
    private const val F_MAX = 1100f
    private const val THRESHOLD = 0.15f
    private const val WINDOW = 512

    fun extract(x: FloatArray, sr: Int, hop: Int): FloatArray {
        val tauMin = (sr / F_MAX).toInt()
        val tauMax = (sr / F_MIN).toInt()
        val need = WINDOW + tauMax
        val n = x.size / hop + 1
        val out = FloatArray(n)
        val d = FloatArray(tauMax + 1)
        val cm = FloatArray(tauMax + 1)

        for (f in 0 until n) {
            val start = f * hop - need / 2
            // gather frame with zero padding at the edges
            val fr = FloatArray(need) { i ->
                val p = start + i
                if (p in x.indices) x[p] else 0f
            }
            var e = 0f
            for (i in 0 until WINDOW) e += fr[i] * fr[i]
            if (sqrt(e / WINDOW) < 0.005f) continue          // silence

            for (tau in 1..tauMax) {
                var s = 0f
                for (j in 0 until WINDOW) {
                    val diff = fr[j] - fr[j + tau]
                    s += diff * diff
                }
                d[tau] = s
            }
            cm[0] = 1f
            var run = 0f
            for (tau in 1..tauMax) {
                run += d[tau]
                cm[tau] = if (run > 0f) d[tau] * tau / run else 1f
            }
            var best = -1
            var tau = tauMin
            while (tau < tauMax) {
                if (cm[tau] < THRESHOLD) {
                    while (tau + 1 < tauMax && cm[tau + 1] < cm[tau]) tau++
                    best = tau
                    break
                }
                tau++
            }
            if (best > 0) {
                // parabolic interpolation for a finer period
                val a = cm[best - 1]; val b = cm[best]; val c = cm[best + 1]
                val denom = a - 2 * b + c
                val shift = if (denom != 0f) 0.5f * (a - c) / denom else 0f
                out[f] = sr / (best + shift)
            }
        }
        return out
    }
}
