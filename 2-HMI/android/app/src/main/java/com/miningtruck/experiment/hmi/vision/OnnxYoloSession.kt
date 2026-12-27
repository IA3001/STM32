package com.miningtruck.experiment.hmi.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * ONNX Runtime 原生推理会话适配：把 [YoloOnnxEngine] 预处理后的 CHW float 数组送入模型，
 * 返回 `[4+C, N]` 二维输出。模型输入名取会话第一个输入（`images`），输入固定 `[1,3,320,320]`。
 */
internal class OnnxYoloSession(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val inputName: String,
    private val inputSize: Int,
) : YoloSession {
    override fun run(input: FloatArray): Array<FloatArray> {
        val shape = longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape)
        try {
            session.run(mapOf(inputName to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val output = result.get(0).value as Array<Array<FloatArray>>
                return output[0]
            }
        } finally {
            tensor.close()
        }
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        fun fromModelBytes(modelBytes: ByteArray, inputSize: Int = 320): OnnxYoloSession {
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(maxOf(2, minOf(4, Runtime.getRuntime().availableProcessors())))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val session = env.createSession(modelBytes, options)
            val inputName = session.inputNames.iterator().next()
            return OnnxYoloSession(env, session, inputName, inputSize)
        }
    }
}
