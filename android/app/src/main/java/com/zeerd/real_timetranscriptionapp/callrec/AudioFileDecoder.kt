package com.zeerd.real_timetranscriptionapp.callrec

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteOrder

/**
 * 流式把 mp3/m4a 解码成 16kHz 单声道 float PCM 并逐块回调。
 *
 * 通话录音实际是 48kHz/32kbps 单声道 mp3；一条几十分钟的录音如果整段读进
 * FloatArray，会占到几百 MB，手机上必然 OOM。因此这里边解码边下混、边重采样，
 * 内存占用只跟单个解码缓冲区有关。
 *
 * sherpa-onnx 的 Silero VAD 与 SenseVoice/Whisper 都要求 16kHz 单声道。
 */
class AudioFileDecoder(
    private val targetSampleRate: Int = 16000
) {
    companion object {
        private const val TAG = "AudioFileDecoder"
    }

    /**
     * @param onSamples 每次回调一段 16kHz 单声道、归一化到 [-1,1] 的采样
     * @return 是否成功解码出音频
     */
    fun decode(file: File, onSamples: (FloatArray) -> Unit): Boolean {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var produced = false
        try {
            extractor = MediaExtractor()
            extractor.setDataSource(file.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: run {
                Log.w(TAG, "没有音频轨道: ${file.name}")
                return false
            }
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            extractor.selectTrack(trackIndex)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val resampler = StreamingResampler(sampleRate, targetSampleRate, channels)
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false

            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex >= 0 -> {
                        if (info.size > 0) {
                            val buffer = codec.getOutputBuffer(outIndex)!!
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val pcm = FloatArray(shorts.remaining())
                            var i = 0
                            while (shorts.hasRemaining()) {
                                pcm[i++] = shorts.get() / 32768f
                            }
                            val chunk = resampler.feed(pcm, channels)
                            if (chunk.isNotEmpty()) {
                                produced = true
                                onSamples(chunk)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        sampleRate = newFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = newFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        resampler.updateFormat(sampleRate, channels)
                    }
                    else -> {
                        // INFO_TRY_AGAIN_LATER：继续取
                    }
                }
            }

            val tail = resampler.flush()
            if (tail.isNotEmpty()) {
                produced = true
                onSamples(tail)
            }
            return produced
        } catch (e: Exception) {
            Log.e(TAG, "解码失败 ${file.name}: ${e.message}", e)
            return false
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    /**
     * 增量线性插值重采样 + 声道下混。
     * 对通话语音足够，且不需要引入 soxr/speex 之类的 native 依赖。
     */
    private class StreamingResampler(
        private var sourceRate: Int,
        private val targetRate: Int,
        private var channels: Int
    ) {
        // 上一块末尾保留的源采样，用于跨块插值
        private var pending = FloatArray(0)
        // 相对于 pending 起始位置的读取位置
        private var pos = 0.0
        private var ratio = sourceRate.toDouble() / targetRate

        fun updateFormat(newRate: Int, newChannels: Int) {
            if (newRate != sourceRate) {
                sourceRate = newRate
                ratio = sourceRate.toDouble() / targetRate
            }
            channels = newChannels
        }

        fun feed(pcm: FloatArray, inputChannels: Int): FloatArray {
            val mono = downmix(pcm, inputChannels)
            if (mono.isEmpty()) return FloatArray(0)
            val src = if (pending.isEmpty()) mono else FloatArray(pending.size + mono.size).also {
                System.arraycopy(pending, 0, it, 0, pending.size)
                System.arraycopy(mono, 0, it, pending.size, mono.size)
            }

            val out = ArrayList<Float>((src.size / ratio).toInt() + 2)
            while (pos + 1.0 < src.size) {
                val i0 = pos.toInt()
                val frac = (pos - i0).toFloat()
                out.add(src[i0] * (1 - frac) + src[i0 + 1] * frac)
                pos += ratio
            }

            // 保留剩余源数据，避免跨块丢样本
            val keepFrom = pos.toInt().coerceAtMost(src.size)
            pending = src.copyOfRange(keepFrom, src.size)
            pos -= keepFrom
            return out.toFloatArray()
        }

        fun flush(): FloatArray = FloatArray(0)

        private fun downmix(samples: FloatArray, ch: Int): FloatArray {
            if (ch <= 1) return samples
            val frames = samples.size / ch
            val mono = FloatArray(frames)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until ch) sum += samples[i * ch + c]
                mono[i] = sum / ch
            }
            return mono
        }
    }
}