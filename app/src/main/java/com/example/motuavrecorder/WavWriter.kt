package com.example.motuavrecorder

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavWriter(
    private val file: File,
    private val sampleRate: Int = 48000,
    private val channels: Int = 1,
    private val bitsPerSample: Int = 16
) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytesWritten = 0L

    init {
        raf.setLength(0)
        raf.write(ByteArray(44)) // Placeholder WAV header
    }

    fun writePcm16(samples: ShortArray, count: Int = samples.size) {
        val buf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) buf.putShort(samples[i])
        val bytes = buf.array()
        raf.write(bytes)
        dataBytesWritten += bytes.size
    }

    fun close() {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val totalDataLen = dataBytesWritten
        val chunkSize = 36 + totalDataLen

        raf.seek(0)
        raf.writeBytes("RIFF")
        raf.writeIntLE(chunkSize.toInt())
        raf.writeBytes("WAVE")
        raf.writeBytes("fmt ")
        raf.writeIntLE(16)
        raf.writeShortLE(1) // PCM
        raf.writeShortLE(channels)
        raf.writeIntLE(sampleRate)
        raf.writeIntLE(byteRate)
        raf.writeShortLE(blockAlign)
        raf.writeShortLE(bitsPerSample)
        raf.writeBytes("data")
        raf.writeIntLE(totalDataLen.toInt())
        raf.close()
    }

    private fun RandomAccessFile.writeIntLE(v: Int) {
        write(byteArrayOf(
            (v and 0xff).toByte(),
            ((v shr 8) and 0xff).toByte(),
            ((v shr 16) and 0xff).toByte(),
            ((v shr 24) and 0xff).toByte()
        ))
    }

    private fun RandomAccessFile.writeShortLE(v: Int) {
        write(byteArrayOf(
            (v and 0xff).toByte(),
            ((v shr 8) and 0xff).toByte()
        ))
    }
}
