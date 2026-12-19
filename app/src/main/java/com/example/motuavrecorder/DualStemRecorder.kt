package com.example.motuavrecorder

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class DualStemRecorder(
    private val context: Context,
    private val sampleRate: Int = 48000,
    private val onLevels: (vocalLevel: Int, bassLevel: Int, modeLabel: String) -> Unit = { _, _, _ -> }
) {
    private val recording = AtomicBoolean(false)
    private var thread: Thread? = null

    private fun findUsbInputDevice(): AudioDeviceInfo? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return devices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    @SuppressLint("MissingPermission")
    fun start(vocalWav: File, bassWav: File, mixRefWav: File) {
        if (recording.get()) return

        val usbDevice = findUsbInputDevice()
        val reportedChannels = usbDevice?.channelCounts?.maxOrNull() ?: 2
        val activeChannels = if (reportedChannels >= 2) 2 else 1
        val channelMask = if (activeChannels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO

        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(minBuf, sampleRate / 10 * activeChannels * 2)

        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.UNPROCESSED)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && usbDevice != null) {
            recorder.preferredDevice = usbDevice
        }

        val modeText = if (usbDevice != null) {
            "USB: ${usbDevice.productName} (${activeChannels}ch)"
        } else {
            "Built-in mic fallback (1ch)"
        }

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
                        val frames = read / activeChannels
                        val vocal = ShortArray(frames)
                        val bass = ShortArray(frames)
                        val stereoMix = ShortArray(frames * 2)

                        var vocalSumSq = 0.0
                        var bassSumSq = 0.0

                        for (f in 0 until frames) {
                            val v = interleaved[f * activeChannels]
                            val b = if (activeChannels > 1) interleaved[f * activeChannels + 1] else 0.toShort()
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
                        onLevels(vocalRms, bassRms, modeText)
                    }
                }
            } finally {
                try { recorder.stop() } catch (_: Exception) {}
                recorder.release()
                vocalWriter.close()
                bassWriter.close()
                mixWriter.close()
                onLevels(0, 0, modeText)
            }
        }.apply { start() }
    }

    fun stop() {
        recording.set(false)
        thread?.join(2000)
        thread = null
    }
}
