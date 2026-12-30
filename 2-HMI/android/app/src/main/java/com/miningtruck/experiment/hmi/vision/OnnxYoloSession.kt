package com.miningtruck.experiment.hmi.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        val inputBuffer = ByteBuffer.allocateDirect(input.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(input)
        inputBuffer.rewind()
        val tensor = OnnxTensor.createTensor(env, inputBuffer, shape)
        try {
            session.run(mapOf(inputName to tensor)).use { result ->
                return toChannelMatrix(result.get(0).value)
            }
        } finally {
            tensor.close()
        }
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        private fun toChannelMatrix(value: Any?): Array<FloatArray> {
            val batch = value as? Array<*>
                ?: throw IllegalStateException("ONNX 输出不是数组：${value?.javaClass?.name ?: "null"}")
            if (batch.isEmpty()) throw IllegalStateException("ONNX 输出为空")
            if (batch[0] is FloatArray) {
                return Array(batch.size) { index ->
                    batch[index] as? FloatArray
                        ?: throw IllegalStateException("ONNX 输出行类型不一致")
                }
            }
            val channels = batch[0] as? Array<*>
                ?: throw IllegalStateException("ONNX 输出缺少 batch 维度")
            return Array(channels.size) { index ->
                when (val row = channels[index]) {
                    is FloatArray -> row
                    is Array<*> -> FloatArray(row.size) { i ->
                        (row[i] as? Number)?.toFloat()
                            ?: throw IllegalStateException("ONNX 输出含有非数字值")
                    }
                    else -> throw IllegalStateException("ONNX 输出维度不支持：${row?.javaClass?.name ?: "null"}")
                }
            }
        }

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
