package com.zeerd.real_timetranscriptionapp.callrec

import android.util.Log
import com.zeerd.real_timetranscriptionapp.SileroVadWrapper
import com.zeerd.real_timetranscriptionapp.WhisperWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * 文件级「VAD 切段 + 逐段 ASR」转写器。
 *
 * 与实时管线的区别：音频来自 mp3 解码而不是麦克风，因此可以跑得比实时快，
 * 但仍然按 512 采样一帧喂给 Silero VAD，保证切段逻辑与已有链路一致。
 */
class CallTranscriber(
    private val vad: SileroVadWrapper,
    private val asr: WhisperWrapper
) {
    companion object {
        private const val TAG = "CallTranscriber"
        private const val SAMPLE_RATE = 16000
        private const val FRAME_SIZE = 512                     // 32ms
        private const val SILENCE_FRAMES_TO_CUT = 19           // ~0.6s 静音切段
        private const val PRE_ROLL_FRAMES = 10                 // ~320ms 预卷，防止吞掉开头
        private const val MIN_SEGMENT_SAMPLES = (SAMPLE_RATE * 0.3).toInt()
        private const val MAX_SEGMENT_SAMPLES = SAMPLE_RATE * 20
        private const val SPEECH_THRESHOLD = 0.4f
    }

    data class Transcript(
        val text: String,
        val segments: List<String>,
        val decodedSamples: Long,
        val durationMs: Long,
        val speechMs: Long
    )

    /**
     * @param onProgress 0f~1f 的转写进度（按已处理音频时长估算）
     */
    suspend fun transcribe(
        file: File,
        durationMs: Long,
        onProgress: (Float) -> Unit = {},
        onPartialText: ((String) -> Unit)? = null
    ): Transcript = withContext(Dispatchers.Default) {
        val segments = ArrayList<String>()
        val leftover = ArrayList<Float>()
        val pending = ArrayList<Float>()          // 当前语音段
        val preRoll = ArrayDeque<FloatArray>()
        var inSpeech = false
        var silenceRun = 0
        var processedSamples = 0L
        var speechSamples = 0L
        var lastReported = -1

        vad.reset()

        fun flushSegment() {
            if (pending.size >= MIN_SEGMENT_SAMPLES) {
                val text = asr.transcribe(pending.toFloatArray()).trim()
                if (text.isNotEmpty() && !text.startsWith("Error:")) {
                    segments.add(text)
                    speechSamples += pending.size
                    // 流式：每识别完一段就把累计文本抛给 UI
                    onPartialText?.invoke(segments.joinToString("\n"))
                }
            }
            pending.clear()
            inSpeech = false
            silenceRun = 0
            preRoll.clear()
        }

        fun handleFrame(frame: FloatArray) {
            processedSamples += frame.size
            val prob = vad.isSpeech(frame)
            if (!inSpeech) {
                preRoll.addLast(frame)
                while (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
                if (prob > SPEECH_THRESHOLD) {
                    inSpeech = true
                    preRoll.forEach { f -> f.forEach { pending.add(it) } }
                    preRoll.clear()
                    silenceRun = 0
                }
            } else {
                pending.addAll(frame.toList())
                if (prob > SPEECH_THRESHOLD) {
                    silenceRun = 0
                } else {
                    silenceRun++
                    if (silenceRun >= SILENCE_FRAMES_TO_CUT || pending.size >= MAX_SEGMENT_SAMPLES) {
                        flushSegment()
                    }
                }
            }
        }

        val decoder = AudioFileDecoder(SAMPLE_RATE)
        decoder.decode(file) { chunk ->
            for (sample in chunk) leftover.add(sample)
            var offset = 0
            while (leftover.size - offset >= FRAME_SIZE) {
                val frame = FloatArray(FRAME_SIZE) { leftover[offset + it] }
                offset += FRAME_SIZE
                handleFrame(frame)
            }
            if (offset > 0) {
                leftover.subList(0, offset).clear()
            }
            // 进度回调（按 5% 粒度节流）
            if (durationMs > 0) {
                val pct = ((processedSamples * 100.0) / (durationMs * 16)).toInt()
                if (pct != lastReported && pct % 5 == 0) {
                    lastReported = pct
                    onProgress((pct / 100f).coerceIn(0f, 1f))
                }
            }
            coroutineContext.ensureActive()
        }

        // 收尾：不足一帧的尾巴补零后送入 VAD，再冲掉最后一段
        if (leftover.isNotEmpty()) {
            val frame = FloatArray(FRAME_SIZE)
            leftover.toFloatArray().copyInto(frame)
            handleFrame(frame)
        }
        flushSegment()

        val text = segments.joinToString("\n")
        Log.i(
            TAG,
            "转写完成 ${file.name}: ${segments.size} 段, ${text.length} 字, " +
                "语音 ${speechSamples / SAMPLE_RATE}s / 音频 ${processedSamples / SAMPLE_RATE}s"
        )
        Transcript(
            text = text,
            segments = segments,
            decodedSamples = processedSamples,
            durationMs = durationMs,
            speechMs = speechSamples * 1000 / SAMPLE_RATE
        )
    }
}