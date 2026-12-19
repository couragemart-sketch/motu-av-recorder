package com.example.motuavrecorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class DualStemRecorder(
    private val sampleRate: Int = 48000,
    private val channelCount: Int = 2
) {
    private val recording = AtomicBoolean(false)
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(vocalWav: File, bassWav: File) {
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
            val interleaved = ShortArray(bufferSize / 2)

            recorder.startRecording()
            try {
                while (recording.get()) {
                    val read = recorder.read(interleaved, 0, interleaved.size)
                    if (read > 0) {
                        val frames = read / channelCount
                        val vocal = ShortArray(frames)
                        val bass = ShortArray(frames)
                        for (f in 0 until frames) {
                            vocal[f] = interleaved[f * channelCount]
                            bass[f] = interleaved[f * channelCount + 1]
                        }
                        vocalWriter.writePcm16(vocal)
                        bassWriter.writePcm16(bass)
                    }
                }
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                recorder.release()
                vocalWriter.close()
                bassWriter.close()
            }
        }.apply { start() }
    }

    fun stop() {
        recording.set(false)
        thread?.join(2000)
        thread = null
    }
}
