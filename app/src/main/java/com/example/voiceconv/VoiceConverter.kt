package com.example.voiceconv

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Voice -> target voice, fully on device.
 *
 *  16 kHz mono PCM  ->  ContentVec (feats, 50 fps)  -> x2 upsample (100 fps)
 *                   ->  pitch (YIN, 100 fps)
 *                   ->  RVC generator -> 40 kHz audio
 */
class VoiceConverter(context: Context) : AutoCloseable {

    companion object {
        const val IN_RATE = 16000
        const val OUT_RATE = 40000      // matches sample_rate in your config.json
        const val FEAT_DIM = 768        // v2 model
        const val HOP = 160             // 10 ms at 16 kHz = 100 frames per second
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    private val contentvec: OrtSession =
        env.createSession(copyAsset(context, "contentvec.onnx").absolutePath, opts)
    private val synth: OrtSession =
        env.createSession(copyAsset(context, "voice.onnx").absolutePath, opts)

    /** Copy a model from assets to internal storage once, so ORT can memory-map it. */
    private fun copyAsset(context: Context, name: String): File {
        val f = File(context.filesDir, name)
        if (!f.exists() || f.length() == 0L) {
            context.assets.open(name).use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        }
        return f
    }

    /** @param pitchShift semitones: 0 if your voice is close to the target, +12 / -12 for male<->female */
    fun convert(pcm: FloatArray, pitchShift: Int = 0): FloatArray {
        // 1) ContentVec
        val feats: Array<FloatArray>   // [T][768]
        OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), longArrayOf(1, pcm.size.toLong())).use { t ->
            contentvec.run(mapOf("audio" to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                feats = (r[0].value as Array<Array<FloatArray>>)[0]
            }
        }
        val frames = feats.size * 2                      // nearest-neighbour x2, like RVC does
        val phone = FloatArray(frames * FEAT_DIM)
        for (i in 0 until frames) System.arraycopy(feats[i / 2], 0, phone, i * FEAT_DIM, FEAT_DIM)

        // 2) pitch
        val f0 = PitchYin.extract(pcm, IN_RATE, HOP)
        val pitchf = FloatArray(frames)
        val factor = 2.0.pow(pitchShift / 12.0).toFloat()
        for (i in 0 until frames) pitchf[i] = (if (i < f0.size) f0[i] else 0f) * factor
        val pitch = LongArray(frames) { coarse(pitchf[it]) }

        // 3) generator
        val inputs = HashMap<String, OnnxTensor>()
        try {
            inputs["phone"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(phone), longArrayOf(1, frames.toLong(), FEAT_DIM.toLong()))
            inputs["phone_lengths"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(frames.toLong())), longArrayOf(1))
            inputs["pitch"] = OnnxTensor.createTensor(env, LongBuffer.wrap(pitch), longArrayOf(1, frames.toLong()))
            inputs["pitchf"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(pitchf), longArrayOf(1, frames.toLong()))
            inputs["ds"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1))
            synth.run(inputs).use { r ->
                @Suppress("UNCHECKED_CAST")
                return (r[0].value as Array<Array<FloatArray>>)[0][0]
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    /** RVC's coarse pitch bucket (1..255). 1 = unvoiced. */
    private fun coarse(f0: Float): Long {
        val melMin = 1127.0 * ln(1.0 + 50.0 / 700.0)
        val melMax = 1127.0 * ln(1.0 + 1100.0 / 700.0)
        var mel = 1127.0 * ln(1.0 + f0 / 700.0)
        if (mel > 0) mel = (mel - melMin) * 254.0 / (melMax - melMin) + 1.0
        if (mel <= 1) mel = 1.0
        if (mel > 255) mel = 255.0
        return mel.roundToLong()
    }

    override fun close() {
        contentvec.close(); synth.close(); opts.close()
    }
}
