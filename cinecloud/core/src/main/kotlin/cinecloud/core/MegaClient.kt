package cinecloud.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@Serializable
data class MegaSession(val sid: String, val masterKey: String)

/** Un fichier du cloud. [path] est relatif à la racine, ex. `Séries/Dark/Dark.S01E01.mkv`. */
@Serializable
data class MegaFile(val handle: String, val path: String, val size: Long, val key: String, val added: Long = 0,
    /** Durée donnée par MEGA, 0 si inconnue. */
    val seconds: Int = 0,
) {
    val name get() = path.substringAfterLast('/')
    val folder get() = path.substringBeforeLast('/', "")
}

data class DownloadInfo(val url: String, val size: Long)

class MegaException(val code: Int, message: String) : IOException(message) {
    val needsMfa get() = code == -26
    val sessionExpired get() = code == -15
}

/** Client MEGA en lecture seule. */
class MegaClient(
    private val http: OkHttpClient,
    private val gateway: String = "https://g.api.mega.co.nz/",
    var session: MegaSession? = null,
    private val retryDelayMs: Long = 1000,
) {
    private val counter = AtomicLong(Random.nextLong(1, 1_000_000_000))
    private val json = Json { ignoreUnknownKeys = true }

    fun login(email: String, password: String, mfa: String? = null): MegaSession {
        val user = email.trim().lowercase()
        val pw = password.toByteArray()
        val pre = call(null) { put("a", "us0"); put("user", user) }.jsonObject
        val key: ByteArray
        val hash: ByteArray
        when (pre["v"]?.jsonPrimitive?.intOrNull) {
            1 -> { key = MegaCrypto.passwordKeyV1(pw); hash = MegaCrypto.userHashV1(user.toByteArray(), key) }
            2 -> {
                val derived = MegaCrypto.passwordKeyV2(pw, MegaCrypto.b64(pre.str("s")!!))
                key = derived.copyOf(16); hash = derived.copyOfRange(16, 32)
            }
            else -> throw MegaException(0, "Ce type de compte MEGA n'est pas pris en charge.")
        }
        val r = call(null) {
            put("a", "us"); put("user", user); put("uh", MegaCrypto.b64(hash))
            if (!mfa.isNullOrBlank()) put("mfa", mfa.trim())
        }.jsonObject
        val master = MegaCrypto.ecbDecrypt(key, MegaCrypto.b64(r.str("k")!!))
        val csid = r.str("csid") ?: throw MegaException(0, "Compte MEGA non confirmé.")
        val privk = MegaCrypto.b64(r.str("privk")!!).let { it.copyOf(it.size - it.size % 16) }
        val sid = MegaCrypto.sessionId(MegaCrypto.b64(csid), MegaCrypto.ecbDecrypt(master, privk))
        return MegaSession(sid, MegaCrypto.b64(master)).also { session = it }
    }

    /** Tous les fichiers du disque cloud (corbeille exclue) et des dossiers partagés avec le compte. */
    fun listFiles(): List<MegaFile> {
        val s = requireSession()
        val master = MegaCrypto.b64(s.masterKey)
        val r = call(s.sid) { put("a", "f"); put("c", 1) }.jsonObject
        val nodes = r["f"]?.jsonArray.orEmpty().map { it.jsonObject }
        val shareKeys = HashMap<String, ByteArray>()
        fun addShareKey(handle: String?, key: String?) {
            val raw = key?.let { runCatching { MegaCrypto.b64(it) }.getOrNull() } ?: return
            if (handle != null && raw.size == 16) shareKeys[handle] = MegaCrypto.ecbDecrypt(master, raw)
        }
        r["ok"]?.jsonArray?.forEach { addShareKey(it.jsonObject.str("h"), it.jsonObject.str("k")) }
        nodes.forEach { addShareKey(it.str("h"), it.str("sk")) }

        class Node(val o: JsonObject, val type: Int, val name: String?, val key: ByteArray?)
        val byHandle = nodes.associate { o ->
            val type = o["t"]?.jsonPrimitive?.intOrNull ?: -1
            val opened = if (type in 0..1) open(o, master, shareKeys) else null
            o.str("h")!! to Node(o, type, opened?.first, opened?.second)
        }
        fun path(n: Node): String? {
            val parts = ArrayDeque<String>()
            var cur: Node? = n
            var depth = 0
            while (cur != null && cur.type in 0..1) {
                if (depth++ > 200) return null
                parts.addFirst((cur.name ?: "?").replace('/', '_'))
                cur = byHandle[cur.o.str("p")]
            }
            return if (cur == null || cur.type == 2) parts.joinToString("/") else null
        }
        return byHandle.values.filter { it.type == 0 && it.name != null && it.key?.size == 32 }.mapNotNull { n ->
            MegaFile(
                handle = n.o.str("h")!!, path = path(n) ?: return@mapNotNull null,
                size = n.o["s"]?.jsonPrimitive?.longOrNull ?: 0,
                key = MegaCrypto.b64(n.key!!), added = n.o["ts"]?.jsonPrimitive?.longOrNull ?: 0,
                seconds = n.o.str("fa")?.let { MegaCrypto.mediaSeconds(it, n.key) } ?: 0,
            )
        }
    }

    fun downloadUrl(handle: String): DownloadInfo {
        val r = call(requireSession().sid) { put("a", "g"); put("g", 1); put("ssl", 2); put("n", handle) }.jsonObject
        val url = r.str("g")?.takeIf { it.startsWith("http") }
            ?: throw MegaException(r["e"]?.jsonPrimitive?.intOrNull ?: 0, "MEGA refuse la lecture de ce fichier pour l'instant.")
        return DownloadInfo(url, r["s"]!!.jsonPrimitive.long)
    }

    fun logout() {
        val sid = session?.sid ?: return
        session = null
        runCatching { call(sid) { put("a", "sml") } }
    }

    private fun requireSession() = session ?: throw MegaException(-15, "Session MEGA expirée, reconnecte-toi.")

    /** Nom et clé d'un nœud, ou null si aucune clé connue ne l'ouvre. */
    private fun open(o: JsonObject, master: ByteArray, shares: Map<String, ByteArray>): Pair<String, ByteArray>? {
        val attrs = o.str("a") ?: return null
        for (alt in o.str("k").orEmpty().split("/")) {
            val owner = alt.substringBefore(':', "")
            val found = runCatching {
                val enc = MegaCrypto.b64(alt.substringAfterLast(':'))
                if (enc.size != 16 && enc.size != 32) return@runCatching null
                val key = MegaCrypto.ecbDecrypt(shares[owner] ?: master, enc)
                val plain = String(MegaCrypto.cbcDecrypt(MegaCrypto.nodeAesKey(key), MegaCrypto.b64(attrs)))
                if (!plain.startsWith("MEGA{")) return@runCatching null
                json.parseToJsonElement(plain.substring(4).substringBefore('\u0000')).jsonObject.str("n")?.let { it to key }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun call(sid: String?, build: JsonObjectBuilder.() -> Unit): JsonElement {
        val body = JsonArray(listOf(buildJsonObject(build))).toString()
        val url = "${gateway}cs?id=${counter.incrementAndGet()}" + (sid?.let { "&sid=$it" } ?: "")
        var proof: String? = null
        var attempt = 0
        while (true) {
            val req = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            proof?.let { req.header("X-Hashcash", it) }
            proof = null
            val answer = http.newCall(req.build()).execute().use { resp ->
                val challenge = resp.header("X-Hashcash")
                if (challenge != null) { proof = MegaCrypto.hashcash(challenge); null }
                else if (resp.code >= 500) JsonPrimitive(-3)
                else if (!resp.isSuccessful) throw IOException("MEGA répond ${resp.code}")
                else json.parseToJsonElement(resp.body!!.string())
            }
            if (answer != null) {
                val item = if (answer is JsonArray) answer.firstOrNull() ?: throw IOException("Réponse MEGA vide") else answer
                val code = (item as? JsonPrimitive)?.intOrNull
                if (code == null || code >= 0) return item
                if (code != -3) throw MegaException(code, message(code))
            }
            if (++attempt > 5) throw MegaException(-3, message(-3))
            if (proof == null) Thread.sleep(retryDelayMs shl attempt)
        }
    }

    private fun message(code: Int) = when (code) {
        -3, -4, -18 -> "MEGA est surchargé, réessaie dans un instant."
        -5 -> "Code de double authentification incorrect."
        -9 -> "E-mail ou mot de passe incorrect, ou fichier introuvable."
        -15 -> "Session MEGA expirée, reconnecte-toi."
        -16 -> "Ce compte MEGA est bloqué."
        -17, -24 -> "Quota de transfert MEGA dépassé."
        -26 -> "Code de double authentification requis."
        else -> "Erreur MEGA ($code)."
    }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
