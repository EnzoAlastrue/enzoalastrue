package cinecloud.core

import java.io.IOException

/**
 * Accès direct à un fichier distant, par blocs gardés en mémoire. Une lecture qui avance prend des morceaux de plus en
 * plus grands (moins d'allers-retours) ; un saut repart d'un petit bloc (moins de données). [limit] plafonne le total.
 */
class BlockReader(private val size: Long, private val limit: Long, private val read: (start: Long, length: Int) -> ByteArray) {
    var spent = 0L; private set
    var error: IOException? = null; private set
    private var run = 1
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > 24
    }

    /** Copie au plus [length] octets ; -1 en fin de fichier. */
    @Synchronized fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return -1
        val index = position / BLOCK
        val block = blocks[index] ?: fetch(index)
        val from = (position - index * BLOCK).toInt()
        val n = minOf(length, block.size - from)
        block.copyInto(buffer, offset, from, from + n)
        return n
    }

    private fun fetch(index: Long): ByteArray {
        error?.let { throw it }
        if (spent > limit) throw IOException("Plafond de données atteint")
        run = if (blocks.containsKey(index - 1)) minOf(run * 2, 4) else 1
        val data = try { read(index * BLOCK, BLOCK * run) } catch (e: IOException) { error = e; throw e }
        spent += data.size
        for (i in 0 until run) {
            val at = i * BLOCK
            if (at < data.size) blocks[index + i] = data.copyOfRange(at, minOf(at + BLOCK, data.size))
        }
        return blocks[index] ?: throw IOException("Lecture vide")
    }

    companion object { const val BLOCK = 256 * 1024 }
}
