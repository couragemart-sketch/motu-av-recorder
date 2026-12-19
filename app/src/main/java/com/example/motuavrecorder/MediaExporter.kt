package com.example.motuavrecorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer

object MediaExporter {

    fun encodeWavToCompressedAudio(wavFile: File, outMp3File: File, outM4aFile: File): File {
        val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals("audio/mpeg", ignoreCase = true) }
        }
        if (codecInfo != null) {
            return if (encodeWavWithMime(wavFile, outMp3File, "audio/mpeg", 192_000)) outMp3File else encodeWavToAac(wavFile, outM4aFile)
        }
        return encodeWavToAac(wavFile, outM4aFile)
    }

    private fun encodeWavToAac(wavFile: File, outM4aFile: File): File {
        return if (encodeWavWithMime(wavFile, outM4aFile, MediaFormat.MIMETYPE_AUDIO_AAC, 192_000)) {
            outM4aFile
        } else {
            wavFile
        }
    }

    private fun encodeWavWithMime(
        wavFile: File,
        outFile: File,
        mimeType: String,
        bitrate: Int
    ): Boolean {
        if (!wavFile.exists() || wavFile.length() <= 44) return false
        return try {
            val sampleRate = 48000
            val channels = 2
            val format = MediaFormat.createAudioFormat(mimeType, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                if (mimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }
            }

            val encoder = MediaCodec.createEncoderByType(mimeType)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val muxerFormat = if (mimeType == MediaFormat.MIMETYPE_AUDIO_AAC) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            } else {
                null
            }

            val muxer = muxerFormat?.let { MediaMuxer(outFile.absolutePath, it) }
            val fos = if (muxer == null) outFile.outputStream().buffered() else null
            var trackIndex = -1
            var muxerStarted = false

            FileInputStream(wavFile).use { fis ->
                fis.skip(44)
                val pcmBuf = ByteArray(16384)
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var totalSamples = 0L

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = encoder.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = encoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val read = fis.read(pcmBuf, 0, minOf(pcmBuf.size, inBuf.remaining()))
                            if (read <= 0) {
                                encoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.put(pcmBuf, 0, read)
                                val ptsUs = (totalSamples * 1_000_000L) / (sampleRate * channels * 2)
                                encoder.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                                totalSamples += read
                            }
                        }
                    }

                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && muxer != null -> {
                            trackIndex = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = encoder.getOutputBuffer(outIdx)!!
                            if (bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                if (muxer != null && muxerStarted && trackIndex >= 0) {
                                    muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                                } else if (fos != null) {
                                    val bytes = ByteArray(bufferInfo.size)
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.get(bytes)
                                    fos.write(bytes)
                                }
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            fos?.flush()
            fos?.close()
            if (muxer != null) {
                if (muxerStarted) muxer.stop()
                muxer.release()
            }
            encoder.stop()
            encoder.release()
            outFile.exists() && outFile.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    fun muxVideoWithAudio(videoFile: File, audioFile: File, outputMp4: File): Boolean {
        if (!videoFile.exists() || !audioFile.exists()) return false
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var videoTrackIn = -1
            var videoTrackOut = -1
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    videoTrackIn = i
                    videoTrackOut = muxer.addTrack(fmt)
                    break
                }
            }

            var audioTrackIn = -1
            var audioTrackOut = -1
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIn = i
                    audioTrackOut = muxer.addTrack(fmt)
                    break
                }
            }

            if (videoTrackIn < 0 || audioTrackIn < 0) return false
            muxer.start()

            val buf = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            videoExtractor.selectTrack(videoTrackIn)
            while (true) {
                info.offset = 0
                info.size = videoExtractor.readSampleData(buf, 0)
                if (info.size < 0) break
                info.presentationTimeUs = videoExtractor.sampleTime
                @Suppress("DEPRECATION")
                info.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(videoTrackOut, buf, info)
                videoExtractor.advance()
            }

            audioExtractor.selectTrack(audioTrackIn)
            while (true) {
                info.offset = 0
                info.size = audioExtractor.readSampleData(buf, 0)
                if (info.size < 0) break
                info.presentationTimeUs = audioExtractor.sampleTime
                @Suppress("DEPRECATION")
                info.flags = audioExtractor.sampleFlags
                muxer.writeSampleData(audioTrackOut, buf, info)
                audioExtractor.advance()
            }

            muxer.stop()
            outputMp4.exists() && outputMp4.length() > 0
        } catch (_: Exception) {
            false
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            videoExtractor.release()
            audioExtractor.release()
        }
    }
}
