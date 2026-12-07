package com.intuition.szfiles.index.semantic

import java.io.DataInputStream
import java.io.File
import java.text.Normalizer

/**
 * SentencePiece Unigram tokenizer (XLM-R vocabulary) for the embedding model, matching Hugging Face's on file
 * names: NFKC, spaces folded, Metaspace pre-tokenizer ("▁" before each word), Viterbi over piece scores per word,
 * framing `<s> … </s>`. Reads `vocab.bin` ("SZV1", count, then per piece: float score, u16 length, UTF-8 bytes).
 */
internal class Tokenizer(file: File) {
    private val ids: HashMap<String, Int>
    private val scores: FloatArray
    private val maxPieceLen: Int
    private val unkScore: Float

    init {
        DataInputStream(file.inputStream().buffered(1 shl 16)).use { inp ->
            val magic = ByteArray(4).also { inp.readFully(it) }
            require(String(magic, Charsets.US_ASCII) == "SZV1") { "not a vocabulary file" }
            val n = Integer.reverseBytes(inp.readInt())
            ids = HashMap(n * 2)
            scores = FloatArray(n)
            var maxLen = 1
            var minScore = 0f
            val buf = ByteArray(1024)
            for (i in 0 until n) {
                val score = java.lang.Float.intBitsToFloat(Integer.reverseBytes(inp.readInt()))
                val len = java.lang.Short.reverseBytes(inp.readShort()).toInt() and 0xFFFF
                val bytes = if (len <= buf.size) buf else ByteArray(len)
                inp.readFully(bytes, 0, len)
                val piece = String(bytes, 0, len, Charsets.UTF_8)
                scores[i] = score
                if (i !in SPECIAL) {
                    ids.putIfAbsent(piece, i)
                    if (piece.length > maxLen) maxLen = piece.length
                    if (score < minScore) minScore = score
                }
            }
            maxPieceLen = maxLen
            unkScore = minScore - 10f
        }
    }

    /** Token ids for [text], framed and truncated to [maxLen]. */
    fun encode(text: String, maxLen: Int): IntArray {
        val norm = normalize(text).replace(' ', '▁')
        val t = if (norm.startsWith("▁")) norm else "▁$norm"
        val out = ArrayList<Int>(maxLen)
        out += BOS
        var start = 0
        for (i in 1..t.length) {
            if (i == t.length || t[i] == '▁') {
                viterbi(t.substring(start, i), out)
                start = i
                if (out.size >= maxLen - 1) break
            }
        }
        while (out.size > maxLen - 1) out.removeAt(out.size - 1)
        out += EOS
        return out.toIntArray()
    }

    private fun viterbi(w: String, out: MutableList<Int>) {
        val n = w.length
        if (n == 0) return
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val backPos = IntArray(n + 1)
        val backId = IntArray(n + 1)
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var single = false
            val cl = if (Character.isHighSurrogate(w[i]) && i + 1 < n) 2 else 1
            val lim = minOf(n, i + maxPieceLen)
            for (j in i + 1..lim) {
                val id = ids[w.substring(i, j)] ?: continue
                if (j - i == cl) single = true
                val sc = best[i] + scores[id]
                if (sc > best[j]) { best[j] = sc; backPos[j] = i; backId[j] = id }
            }
            if (!single) {
                val sc = best[i] + unkScore
                if (sc > best[i + cl]) { best[i + cl] = sc; backPos[i + cl] = i; backId[i + cl] = UNK }
            }
        }
        val rev = ArrayList<Int>()
        var j = n
        while (j > 0) { rev += backId[j]; j = backPos[j] }
        for (k in rev.indices.reversed()) {
            val id = rev[k]
            if (id == UNK && out.lastOrNull() == UNK) continue
            out += id
        }
    }

    companion object {
        const val BOS = 0
        const val PAD = 1
        const val EOS = 2
        const val UNK = 3
        private val SPECIAL = setOf(0, 1, 2, 3, 250001)
        private const val SPACE_LIKE = "\t\n\r\u000C\u0085  ​‌‍‎‏﻿�"

        fun normalize(s: String): String {
            val t = Normalizer.normalize(s, Normalizer.Form.NFKC)
            val sb = StringBuilder(t.length)
            var lastSpace = true // also trims the start
            for (c in t) {
                val type = Character.getType(c)
                val isSpace = c in SPACE_LIKE || type == Character.SPACE_SEPARATOR.toInt()
                if (isSpace) {
                    if (!lastSpace) sb.append(' ')
                    lastSpace = true
                } else if (type == Character.CONTROL.toInt() && c != '\u0000') {
                    continue
                } else {
                    sb.append(c); lastSpace = false
                }
            }
            if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
            return sb.toString()
        }
    }
}
