package cinecloud.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import kotlin.test.*

/** Le compte de `mega.json` est un faux, généré puis vérifié avec la bibliothèque megajs. */
class MegaTest {
    private val fx = Json.parseToJsonElement(javaClass.getResource("/mega.json")!!.readText()).jsonObject
    private val plain = MegaCrypto.b64(fx.str("plain")!!)
    private val enc = MegaCrypto.b64(fx.str("enc")!!)
    private val http = OkHttpClient()
    private val commands = mutableListOf<String>()
    private var onDownload: (HttpExchange, Int, Int) -> Unit = { x, a, b -> x.reply(200, enc.copyOfRange(a, b + 1)) }
    private var onCommand: (JsonObject, HttpExchange) -> JsonElement? = { _, _ -> null }

    private val mega: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { x ->
            val range = Regex("/dl/(\\d+)-(\\d+)").matchEntire(x.requestURI.path)
            if (range != null) onDownload(x, range.groupValues[1].toInt(), range.groupValues[2].toInt())
            else {
                val o = Json.parseToJsonElement(x.requestBody.readBytes().decodeToString()).jsonArray[0].jsonObject
                commands += o.str("a")!!
                val r = onCommand(o, x) ?: when (o.str("a")) {
                    "us0" -> fx["us0"]!!
                    "us" -> if (o.str("uh") == fx.str("uh")) fx["us"]!! else JsonPrimitive(-9)
                    "f" -> fx["f"]!!
                    "g" -> buildJsonObject { put("s", plain.size); put("g", "$base/dl") }
                    else -> JsonPrimitive(-2)
                }
                x.reply(200, JsonArray(listOf(r)).toString().toByteArray())
            }
        }
        start()
    }
    private val base: String get() = "http://127.0.0.1:${mega.address.port}"
    private val client = MegaClient(http, "$base/", retryDelayMs = 1)
    private val errors = mutableListOf<Throwable>()
    private val server = StreamServer(http, { client.downloadUrl(it) }, retryDelayMs = 1) { errors += it }

    @AfterTest fun stop() { mega.stop(0); server.close() }

    private fun HttpExchange.reply(code: Int, body: ByteArray) {
        sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
        responseBody.use { it.write(body) }
    }
    private fun login() = client.login(" Faux@Example.com ", fx.str("password")!!)
    private fun episodeUrl(): String { login(); return server.urlFor(client.listFiles().first { it.handle == "EPISODE1" }) }
    private fun get(url: String, range: String? = null) =
        http.newCall(Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()).execute()

    @Test fun `connexion v2 retrouve session et cle`() {
        val s = login()
        assertEquals(fx.str("sid"), s.sid)
        assertEquals(fx.str("master"), s.masterKey)
    }

    @Test fun `empreinte des anciens comptes identique a megajs`() {
        val key = MegaCrypto.passwordKeyV1(fx.str("password")!!.toByteArray())
        assertEquals(fx.str("uhV1"), MegaCrypto.b64(MegaCrypto.userHashV1(fx.str("email")!!.toByteArray(), key)))
    }

    @Test fun `mauvais mot de passe`() {
        assertEquals(-9, assertFailsWith<MegaException> { client.login(fx.str("email")!!, "non") }.code)
    }

    @Test fun `double authentification demandee puis envoyee`() {
        onCommand = { o, _ -> if (o.str("a") == "us" && o.str("mfa") != "123456") JsonPrimitive(-26) else null }
        assertTrue(assertFailsWith<MegaException> { login() }.needsMfa)
        client.login(fx.str("email")!!, fx.str("password")!!, "123456")
    }

    @Test fun `liste sans corbeille ni fichier illisible, avec dossiers partages`() {
        login()
        assertEquals(
            setOf("Séries/Dark/Dark.S01E01.mkv", "Amélie (2001).mp4", "Séries/Partagé.2010.mp4"),
            client.listFiles().map { it.path }.toSet(),
        )
        assertTrue(commands.all { it in setOf("us0", "us", "f") })
    }

    /** Valeurs produites par le code officiel de MEGA (meganz/sdk, mediafileattribute.cpp). */
    @Test fun `duree des videos donnee par MEGA`() {
        login()
        val file = client.listFiles().first { it.handle == "EPISODE1" }
        assertEquals(42, file.seconds)
        assertEquals(0, client.listFiles().first { it.handle == "FILM0001" }.seconds)
        val key = MegaCrypto.b64(file.key)
        assertEquals(7200, MegaCrypto.mediaSeconds("12:8*LvgZaNt0idg", key))
        assertEquals(200_000.0, MegaCrypto.mediaSeconds("12:8*1DnV5ZHheQY", key).toDouble(), 60.0)
        for (bad in listOf("", "12:0*abc", "12:8*", "12:8*abc", "12:8*1vTSj6zkBCw")) assertEquals(0, MegaCrypto.mediaSeconds(bad, key))
    }

    @Test fun `surcharge puis hashcash sont reessayes`() {
        var n = 0
        onCommand = { o, x ->
            if (o.str("a") != "us0") null else when (n++) {
                0 -> JsonPrimitive(-3)
                1 -> { x.responseHeaders.add("X-Hashcash", "1:255:0:" + MegaCrypto.b64(ByteArray(48) { it.toByte() })); JsonPrimitive(-3) }
                else -> { assertTrue(x.requestHeaders.getFirst("X-Hashcash").startsWith("1:")); null }
            }
        }
        login()
        assertEquals(3, n)
    }

    @Test fun `lecture complete et plages exactes`() {
        val url = episodeUrl()
        get(url).use { assertEquals(200, it.code); assertContentEquals(plain, it.body!!.bytes()) }
        for ((a, b) in listOf(0 to 0, 5 to 20, 16 to 31, 100_001 to 270_003, 300_000 to 300_006)) get(url, "bytes=$a-$b").use {
            assertEquals(206, it.code)
            assertEquals("bytes $a-$b/${plain.size}", it.header("Content-Range"))
            assertContentEquals(plain.copyOfRange(a, b + 1), it.body!!.bytes())
        }
        get(url, "bytes=299999-").use { assertContentEquals(plain.copyOfRange(299999, plain.size), it.body!!.bytes()) }
        get(url, "bytes=-7").use { assertContentEquals(plain.copyOfRange(plain.size - 7, plain.size), it.body!!.bytes()) }
        get(url, "bytes=${plain.size}-").use { assertEquals(416, it.code) }
    }

    @Test fun `lecture d'un petit morceau sans charger le reste`() {
        episodeUrl()
        val file = client.listFiles().first { it.handle == "EPISODE1" }
        val asked = mutableListOf<IntRange>()
        onDownload = { x, a, b -> asked += a..b; x.reply(200, enc.copyOfRange(a, b + 1)) }
        assertContentEquals(plain.copyOfRange(1000, 1500), server.read(file, 1000, 500))
        assertContentEquals(plain.copyOfRange(300_000, plain.size), server.read(file, 300_000, 5000))
        assertEquals(0, server.read(file, file.size, 10).size)
        assertEquals(listOf(992..1499, 300_000..300_006), asked)
    }

    @Test fun `coupure reseau reprise au bon octet`() {
        val url = episodeUrl()
        var n = 0
        onDownload = { x, a, b ->
            if (n++ < 3) { // annonce tout, n'envoie qu'un bout non aligné
                x.sendResponseHeaders(200, (b - a + 1).toLong())
                x.responseBody.write(enc, a, 50_021); x.responseBody.flush(); x.close()
            } else x.reply(200, enc.copyOfRange(a, b + 1))
        }
        get(url).use { assertContentEquals(plain, it.body!!.bytes()) }
        assertTrue(n >= 4)
    }

    @Test fun `lien expire est renouvele`() {
        val url = episodeUrl()
        var n = 0
        onDownload = { x, a, b -> if (n++ == 0) x.reply(403, ByteArray(0)) else x.reply(200, enc.copyOfRange(a, b + 1)) }
        get(url, "bytes=0-99").use { assertContentEquals(plain.copyOf(100), it.body!!.bytes()) }
        assertEquals(2, commands.count { it == "g" })
    }

    @Test fun `quota depasse signale avec le delai`() {
        val url = episodeUrl()
        onDownload = { x, _, _ -> x.responseHeaders.add("X-MEGA-Time-Left", "3600"); x.reply(509, ByteArray(0)) }
        get(url).use { assertEquals(509, it.code) }
        assertEquals(3600L, assertIs<StreamServer.QuotaException>(errors.single()).waitSeconds)
    }

    @Test fun `sans le jeton rien n'est servi`() {
        val url = episodeUrl()
        get(url.replace(Regex("(127.0.0.1:\\d+/)[^/]+"), "$1faux")).use { assertEquals(404, it.code) }
    }
}
