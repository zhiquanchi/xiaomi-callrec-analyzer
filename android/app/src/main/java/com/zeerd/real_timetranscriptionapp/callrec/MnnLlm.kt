package com.zeerd.real_timetranscriptionapp.callrec

import android.util.Log

/**
 * MNN-LLM 后端（JNI 封装，CPU 推理）。
 *
 * 与 LiteRT-LM 对比用：MNN 侧用官方预转换的 Qwen2.5-1.5B-Instruct-MNN
 * （MiniCPM5 目前没有公开的 MNN 权重，模型规模接近，可比性需注明）。
 */
class MnnLlm(
    private val modelDir: String,
    private val threads: Int = 8,
    private val backend: String = "cpu"   // "cpu" / "opencl"
) : AutoCloseable {
    companion object {
        private const val TAG = "MnnLlm"
        init {
            System.loadLibrary("mnn_jni")
        }
    }

    private var handle: Long = 0L

    fun load(): Long {
        val start = System.currentTimeMillis()
        handle = nativeLoad(modelDir, threads, backend)
        val cost = System.currentTimeMillis() - start
        Log.i(TAG, "MNN 模型加载 ${cost}ms, handle=$handle")
        return cost
    }

    @Synchronized
    fun generate(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 400,
        onToken: (String) -> Unit = {}
    ): String {
        check(handle != 0L) { "MNN 模型未加载" }
        return nativeGenerate(handle, systemPrompt, userPrompt, maxTokens, TokenCallback(onToken))
    }

    fun isReady(): Boolean = handle != 0L

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            runCatching { nativeFree(handle) }
            handle = 0L
        }
    }

    class TokenCallback(private val onToken: (String) -> Unit) {
        @Suppress("unused")
        fun onToken(piece: String) = onToken.invoke(piece)
    }

    private external fun nativeLoad(dir: String, threads: Int, backend: String): Long
    private external fun nativeGenerate(handle: Long, system: String, user: String, maxTokens: Int, cb: Any?): String
    private external fun nativeFree(handle: Long)
}
