package com.intuition.szfiles.index.semantic

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.LongBuffer

/**
 * The embedding model on ONNX Runtime: granite-embedding-107m-multilingual, int8, CLS pooling and L2 norm inside
 * the graph. Inputs `input_ids`, `attention_mask` (int64 [batch, seq]); output `embedding` (float [batch, 384]).
 */
internal class Embedder(model: File, vocab: File, threads: Int) : AutoCloseable {
    val tokenizer = Tokenizer(vocab)
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        model.path,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )

    /**
     * Normalised embeddings of [texts], each cut to [maxLen] tokens. Thread-safe: ONNX Runtime sessions allow
     * concurrent runs (a query while the indexer embeds).
     */
    fun embed(texts: List<String>, maxLen: Int): Array<FloatArray> {
        if (texts.isEmpty()) return emptyArray()
        val tokens = texts.map { tokenizer.encode(it, maxLen) }
        val seq = tokens.maxOf { it.size }
        val ids = LongArray(texts.size * seq) { Tokenizer.PAD.toLong() }
        val mask = LongArray(texts.size * seq)
        for ((b, t) in tokens.withIndex()) for ((k, id) in t.withIndex()) {
            ids[b * seq + k] = id.toLong(); mask[b * seq + k] = 1
        }
        val shape = longArrayOf(texts.size.toLong(), seq.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { idsT ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { maskT ->
                session.run(mapOf("input_ids" to idsT, "attention_mask" to maskT)).use { r ->
                    @Suppress("UNCHECKED_CAST")
                    return (r.get(0).value as Array<FloatArray>)
                }
            }
        }
    }

    override fun close() = session.close()

    companion object {
        const val DIM = 384
    }
}
