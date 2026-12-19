package com.example.motuavrecorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class DualStemRecorder(
    private val sampleRate: Int = 48000,
    private val channelCount: Int = 2,
    private val onLevels: (vocalLevel: Int, bassLevel: Int) -> Unit = { _, _ -> }
) {
    private val recording = AtomicBoolean(false)
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(vocalWav: File, bassWav: File, mixRefWav: File) {
        if (recording.get()) return

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, sampleRate / 10 * channelCount * 2)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.UNPROCESSED,
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        recording.set(true)
        thread = Thread {
            val vocalWriter = WavWriter(vocalWav, sampleRate = sampleRate, channels = 1)
            val bassWriter = WavWriter(bassWav, sampleRate = sampleRate, channels = 1)
            val mixWriter = WavWriter(mixRefWav, sampleRate = sampleRate, channels = 2)
            val interleaved = ShortArray(bufferSize / 2)

            recorder.startRecording()
            try {
                while (recording.get()) {
                    val read = recorder.read(interleaved, 0, interleaved.size)
                    if (read > 0) {
                        val frames = read / channelCount
                        val vocal = ShortArray(frames)
                        val bass = ShortArray(frames)
                        val stereoMix = ShortArray(frames * 2)

                        var vocalSumSq = 0.0
                        var bassSumSq = 0.0

                        for (f in 0 until frames) {
                            val v = interleaved[f * channelCount]
                            val b = if (channelCount > 1) interleaved[f * channelCount + 1] else 0.toShort()
                            vocal[f] = v
                            bass[f] = b

                            stereoMix[f * 2] = v
                            stereoMix[f * 2 + 1] = b

                            vocalSumSq += (v.toDouble() * v.toDouble())
                            bassSumSq += (b.toDouble() * b.toDouble())
                        }

                        vocalWriter.writePcm16(vocal)
                        bassWriter.writePcm16(bass)
                        mixWriter.writePcm16(stereoMix)

                        val vocalRms = (sqrt(vocalSumSq / frames.coerceAtLeast(1)) / 32768.0 * 140.0).toInt().coerceIn(0, 100)
                        val bassRms = (sqrt(bassSumSq / frames.coerceAtLeast(1)) / 32768.0 * 140.0).toInt().coerceIn(0, 100)
                        onLevels(vocalRms, bassRms)
                    }
                }
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                recorder.release()
                vocalWriter.close()
                bassWriter.close()
                mixWriter.close()
                onLevels(0, 0)
            }
        }.apply { start() }
    }

    fun stop() {
        recording.set(false)
        thread?.join(2000)
        thread = null
    }
}
