package com.example.voiceconv

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.AudioAttributes
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var button: Button
    private var converter: VoiceConverter? = null

    @Volatile private var recording = false
    private var pcm = FloatArray(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        status = TextView(this).apply { text = "Loading models..."; textSize = 16f; gravity = Gravity.CENTER }
        button = Button(this).apply { text = "Record"; isEnabled = false; setOnClickListener { toggle() } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            addView(status)
            addView(button)
        })

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }

        thread {
            try {
                converter = VoiceConverter(applicationContext)
                runOnUiThread { status.text = "Ready. Tap Record, speak, tap Stop."; button.isEnabled = true }
            } catch (e: Throwable) {
                runOnUiThread { status.text = "Model load failed: ${e.message}" }
            }
        }
    }

    private fun toggle() {
        if (!recording) startRecording() else recording = false
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Microphone permission needed"; return
        }
        recording = true
        button.text = "Stop"
        status.text = "Recording..."
        thread {
            val minBuf = AudioRecord.getMinBufferSize(VoiceConverter.IN_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, VoiceConverter.IN_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000))
            val chunk = ShortArray(4096)
            val all = ArrayList<Float>()
            rec.startRecording()
            while (recording) {
                val n = rec.read(chunk, 0, chunk.size)
                for (i in 0 until n) all.add(chunk[i] / 32768f)
            }
            rec.stop(); rec.release()
            pcm = all.toFloatArray()
            runOnUiThread { button.isEnabled = false; button.text = "Record"; status.text = "Converting..." }
            convertAndPlay()
        }
    }

    private fun convertAndPlay() {
        try {
            if (pcm.size < VoiceConverter.IN_RATE / 2) {
                runOnUiThread { status.text = "Too short, try again"; button.isEnabled = true }
                return
            }
            val t0 = System.currentTimeMillis()
            val out = converter!!.convert(pcm, pitchShift = 0)
            val ms = System.currentTimeMillis() - t0
            runOnUiThread { status.text = "Done in ${ms} ms. Playing..." }
            play(out)
            runOnUiThread { status.text = "Ready. Tap Record again."; button.isEnabled = true }
        } catch (e: Throwable) {
            runOnUiThread { status.text = "Error: ${e.message}"; button.isEnabled = true }
        }
    }

    private fun play(samples: FloatArray) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(VoiceConverter.OUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(samples.size * 4)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
        track.play()
        Thread.sleep(samples.size * 1000L / VoiceConverter.OUT_RATE + 300)
        track.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        converter?.close()
    }
}
