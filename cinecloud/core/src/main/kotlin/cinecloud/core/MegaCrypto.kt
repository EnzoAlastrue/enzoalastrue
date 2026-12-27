package cinecloud.core

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Primitives du protocole MEGA (AES-128, RSA brut, PBKDF2). */
object MegaCrypto {
    fun b64(s: String): ByteArray =
        Base64.getUrlDecoder().decode(s.replace('+', '-').replace('/', '_').replace(",", "").trimEnd('='))

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    private fun aes(key: ByteArray) = SecretKeySpec(key, "AES")

    fun ecbDecrypt(key: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/NoPadding").run { init(Cipher.DECRYPT_MODE, aes(key)); doFinal(data) }

    fun cbcDecrypt(key: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.DECRYPT_MODE, aes(key), IvParameterSpec(ByteArray(16))); doFinal(data)
        }

    /** Clé AES réelle d'un nœud : les clés de fichier (32 octets) sont repliées par XOR. */
    fun nodeAesKey(nodeKey: ByteArray): ByteArray =
        if (nodeKey.size == 32) ByteArray(16) { (nodeKey[it].toInt() xor nodeKey[it + 16].toInt()).toByte() }
        else nodeKey.copyOf(16)

    /** Déchiffreur du contenu, positionné sur [offset] (multiple de 16). */
    fun contentCipher(nodeKey: ByteArray, offset: Long): Cipher {
        require(offset % 16 == 0L)
        val iv = ByteArray(16)
        nodeKey.copyInto(iv, 0, 16, 24)
        var block = offset / 16
        for (i in 15 downTo 8) { iv[i] = block.toByte(); block = block ushr 8 }
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, aes(nodeAesKey(nodeKey)), IvParameterSpec(iv))
        }
    }

    /** Anciens comptes (v1) : dérivation maison de MEGA. */
    fun passwordKeyV1(password: ByteArray): ByteArray {
        var key = intArrayOf(147, 196, 103, 227, 125, 176, 199, 164, 209, 190, 63, 129, 1, 82, 203, 86)
            .map { it.toByte() }.toByteArray()
        val ciphers = password.indices.step(16).map { start ->
            val part = password.copyOfRange(start, minOf(start + 16, password.size)).copyOf(16)
            Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes(part)) }
        }
        repeat(65536) { for (c in ciphers) key = c.update(key) }
        return key
    }

    fun userHashV1(email: ByteArray, key: ByteArray): ByteArray {
        var hash = ByteArray(16)
        email.forEachIndexed { i, b -> hash[i % 16] = (hash[i % 16].toInt() xor b.toInt()).toByte() }
        val c = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes(key)) }
        repeat(16384) { hash = c.update(hash) }
        return hash.copyOfRange(0, 4) + hash.copyOfRange(8, 12)
    }

    /** PBKDF2-HMAC-SHA512, 32 octets. Écrit à la main : absent des vieux Android, et le mot de passe y est traité en UTF-8. */
    fun passwordKeyV2(password: ByteArray, salt: ByteArray, iterations: Int = 100_000): ByteArray {
        val mac = Mac.getInstance("HmacSHA512").apply { init(SecretKeySpec(password, "HmacSHA512")) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out.copyOf(32)
    }

    /** Déchiffre l'identifiant de session avec la clé RSA privée (p, q, d au format MPI). */
    fun sessionId(csid: ByteArray, privateKey: ByteArray): String {
        var pos = 0
        fun mpi(src: ByteArray, at: Int): Pair<BigInteger, Int> {
            val bits = ((src[at].toInt() and 255) shl 8) or (src[at + 1].toInt() and 255)
            val len = (bits + 7) / 8
            return BigInteger(1, src.copyOfRange(at + 2, at + 2 + len)) to at + 2 + len
        }
        fun next(): BigInteger { val (v, end) = mpi(privateKey, pos); pos = end; return v }
        val p = next(); val q = next(); val d = next()
        val plain = mpi(csid, 0).first.modPow(d, p * q).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return b64(plain.copyOf(43))
    }

    /**
     * Durée en secondes d'une vidéo, notée par l'appli MEGA à l'envoi (attribut 8 de `fa`) ; 0 si absente.
     * Huit octets chiffrés en XXTEA avec la seconde moitié de la clé du fichier.
     */
    fun mediaSeconds(fa: String, nodeKey: ByteArray): Int {
        val code = fa.split(':', '/').firstOrNull { it.startsWith("8*") }?.drop(2) ?: return 0
        val raw = runCatching { b64(code) }.getOrNull()?.takeIf { it.size == 8 && nodeKey.size == 32 } ?: return 0
        val v = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).let { intArrayOf(it.int, it.int) }
        val k = ByteBuffer.wrap(nodeKey, 16, 16).let { b -> IntArray(4) { b.int } }
        val delta = 0x9E3779B9.toInt()
        fun mix(sum: Int, other: Int, p: Int) =
            (((other ushr 5) xor (other shl 2)) + ((other ushr 3) xor (other shl 4))) xor
                ((sum xor other) + (k[p xor ((sum ushr 2) and 3)] xor other))
        var sum = 32 * delta // 6 + 52 / 2 tours
        while (sum != 0) {
            v[1] -= mix(sum, v[0], 1)
            v[0] -= mix(sum, v[1], 0)
            sum -= delta
        }
        val b = IntArray(8) { (v[it / 4] ushr (it % 4 * 8)) and 255 }
        if (b[7] >= 254) return 0 // vidéo que MEGA n'a pas su lire
        val time = (b[4] shr 7) + (b[5] shl 1) + (b[6] shl 9)
        return if (b[4] and 64 != 0) time * 60 + 131100 else time
    }

    /** Preuve de travail anti-robot demandée par MEGA (en-tête X-Hashcash). */
    fun hashcash(challenge: String): String {
        val parts = challenge.split(":")
        require(parts.size >= 4 && parts[0] == "1") { "Vérification MEGA inconnue" }
        val easiness = parts[1].toInt()
        val threshold = (((easiness and 63) shl 1) + 1).toLong() shl ((easiness shr 6) * 7 + 3)
        val token = b64(parts[3])
        val buf = ByteArray(4 + 262144 * 48)
        for (i in 0 until 262144) token.copyInto(buf, 4 + i * 48)
        val sha = MessageDigest.getInstance("SHA-256")
        while (true) {
            val h = sha.digest(buf)
            var v = 0L
            for (i in 0..3) v = (v shl 8) or (h[i].toLong() and 255)
            if (v <= threshold) return "1:${parts[3]}:${b64(buf.copyOf(4))}"
            var j = 0
            while (++buf[j] == 0.toByte()) j++
        }
    }
}
