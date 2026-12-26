package cinecloud.core

import java.io.IOException
import kotlin.random.Random
import kotlin.test.*

class BlockReaderTest {
    private val b = BlockReader.BLOCK
    private val data = Random(1).nextBytes(b * 12 + 77)
    private val asked = mutableListOf<Pair<Int, Int>>()
    private fun reader(limit: Long = Long.MAX_VALUE) = BlockReader(data.size.toLong(), limit) { s, n ->
        asked += (s / b).toInt() to n / b
        data.copyOfRange(s.toInt(), minOf(s.toInt() + n, data.size))
    }

    @Test fun `lecture suivie exacte, en morceaux croissants`() {
        val r = reader(); val out = ByteArray(data.size); var pos = 0
        while (true) { val n = r.readAt(pos.toLong(), out, pos, minOf(50_000, out.size - pos)); if (n <= 0) break; pos += n }
        assertContentEquals(data, out)
        assertEquals(listOf(0 to 1, 1 to 2, 3 to 4, 7 to 4, 11 to 4), asked)
        assertEquals(-1, r.readAt(data.size.toLong(), out, 0, 1))
    }

    @Test fun `un saut reste petit et le cache sert`() {
        val r = reader(); val buf = ByteArray(10)
        r.readAt(0, buf, 0, 10); r.readAt(8L * b + 5, buf, 0, 10); r.readAt(3, buf, 0, 10)
        assertContentEquals(data.copyOfRange(3, 13), buf)
        assertEquals(listOf(0 to 1, 8 to 1), asked)
    }

    @Test fun `plafond et panne memorisee`() {
        val r = reader(limit = 10); r.readAt(0, ByteArray(1), 0, 1)
        assertFailsWith<IOException> { r.readAt(5L * b, ByteArray(1), 0, 1) }
        assertNull(r.error)
        var calls = 0
        val broken = BlockReader(100, 100) { _, _ -> calls++; throw IOException("x") }
        repeat(3) { assertFailsWith<IOException> { broken.readAt(0, ByteArray(1), 0, 1) } }
        assertEquals(1, calls)
    }
}
