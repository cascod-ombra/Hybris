package com.hybris.app.data.connect

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.hybris.app.i18n.tr

/**
 * Messaggi di Connect, uguali a proto.rs sul PC. Lettura rigida: campi sconosciuti, tipi
 * sbagliati, testi lunghi o con caratteri di controllo, ID fuori formato e liste troppo grandi
 * fanno scartare il messaggio (e chiudere la connessione).
 */
object ConnectProtocol {
    const val VERSION = 1
    /**
     * Versione con i brani dei tuoi file (`local-…`) in playlist e preferiti. Si usa solo con un
     * PC che la annuncia (mDNS "pv"=2): un PC vecchio rifiuterebbe l'accesso.
     */
    const val VERSION_LOCAL = 2
    /** Prima dell'autenticazione (abbinamento) il PC manda solo messaggi piccoli. */
    const val MAX_PREAUTH = 4 * 1024
    const val MAX_MESSAGE = 8 * 1024 * 1024

    const val MAX_TEXT = 300
    const val MAX_URL = 600
    const val MAX_PLAY = 5_000
    const val MAX_TRACKS = 30_000
    const val MAX_PLAYLISTS = 1_000
    const val MAX_IDS_PER_PLAYLIST = 20_000
    const val MAX_IDS_TOTAL = 200_000
    const val MAX_QUEUE_WINDOW = 400
    private const val MAX_POS_MS = 24L * 3600 * 1000
    const val MAX_TIME_MS = 4_102_444_800_000L

    val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        explicitNulls = false
        encodeDefaults = true
        classDiscriminator = "t"
    }

    fun isVideoId(s: String) = s.length == 11 && s.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' }

    /** ID di un tuo file: "local-" e 16 cifre esadecimali minuscole (PersonalFiles). */
    fun isLocalId(s: String) = s.length == 22 && s.startsWith("local-") && s.substring(6).all { it in '0'..'9' || it in 'a'..'f' }

    /** ID che la sincronizzazione porta con la versione [v] del protocollo. */
    fun isSyncId(s: String, v: Int) = isVideoId(s) || (v >= VERSION_LOCAL && isLocalId(s))
    private fun cleanText(s: String, max: Int) = s.codePointCount(0, s.length) <= max && s.none { Character.isISOControl(it) }
    private fun cleanUrl(s: String) = s.isEmpty() || (s.length <= MAX_URL && s.startsWith("https://") && s.none { Character.isISOControl(it) || it.isWhitespace() })

    fun clean(s: String, max: Int): String {
        val sb = StringBuilder()
        var n = 0
        var i = 0
        while (i < s.length && n < max) {
            val cp = s.codePointAt(i)
            if (!Character.isISOControl(cp)) {
                sb.appendCodePoint(cp)
                n++
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    fun safeUrl(s: String?) = if (s != null && cleanUrl(s)) s else ""

    fun checkTrack(t: WTrack): Boolean = checkTrack(t, VERSION)

    private fun checkTrack(t: WTrack, v: Int): Boolean =
        isSyncId(t.id, v) && cleanText(t.title, MAX_TEXT) && cleanText(t.artists, MAX_TEXT) && t.dur in 0..24 * 3600 && cleanUrl(t.thumb)

    fun checkSnapshot(s: Snapshot, v: Int = VERSION): String? {
        if (s.tracks.size > MAX_TRACKS || s.favs.size > MAX_TRACKS || s.playlists.size > MAX_PLAYLISTS) return tr("troppi elementi")
        if (!s.tracks.all { checkTrack(it, v) }) return "brano"
        if (!s.favs.all { isSyncId(it, v) }) return "preferito"
        val uids = HashSet<String>()
        var total = 0
        for (p in s.playlists) {
            if (!Hex.isHex(p.uid, 32) || !uids.add(p.uid)) return tr("uid playlist")
            if (p.name.isBlank() || !cleanText(p.name, 200)) return tr("nome playlist")
            if (p.src !in setOf("local", "youtube", "spotify") || !cleanUrl(p.url)) return tr("origine playlist")
            if (p.upd !in 0..MAX_TIME_MS) return tr("data playlist")
            total += p.ids.size
            if (p.ids.size > MAX_IDS_PER_PLAYLIST || total > MAX_IDS_TOTAL || !p.ids.all { isSyncId(it, v) }) return tr("brani playlist")
        }
        return null
    }

    fun checkState(s: State): Boolean =
        (s.id.isEmpty() || isVideoId(s.id)) && cleanText(s.title, MAX_TEXT) && cleanText(s.artists, MAX_TEXT) && cleanUrl(s.thumb) &&
            s.dur in 0..MAX_POS_MS && s.pos in 0..MAX_POS_MS && s.vol.isFinite() && s.vol in 0f..1f &&
            s.repeat in setOf("off", "all", "one") && cleanText(s.src, 100) && s.queue.size <= MAX_QUEUE_WINDOW && s.queue.all(::checkTrack) &&
            s.qlen in 0..1_000_000 && s.qoff in 0..s.qlen && s.cur in -1L..s.qlen.toLong()

    /**
     * Stessi tipi JSON del messaggio rimesso in forma: kotlinx accetta anche numeri e booleani
     * tra virgolette ("v":"1"), il PC no, e qui neanche.
     */
    private fun sameShape(orig: JsonElement, enc: JsonElement?): Boolean = when (orig) {
        is JsonObject -> enc is JsonObject && orig.all { (k, v) -> sameShape(v, enc[k]) }
        is JsonArray -> enc is JsonArray && enc.size == orig.size && orig.indices.all { sameShape(orig[it], enc[it]) }
        is JsonNull -> enc is JsonNull
        is JsonPrimitive -> enc is JsonPrimitive && enc !is JsonNull && enc.isString == orig.isString
    }

    /** Lettura rigida di un messaggio del PC; null se non va. [v]: versione chiesta all'accesso. */
    fun parse(text: String, v: Int = VERSION): ServerMsg? {
        val m = try {
            val tree = json.parseToJsonElement(text)
            val msg = json.decodeFromJsonElement(ServerMsg.serializer(), tree)
            if (!sameShape(tree, json.encodeToJsonElement(ServerMsg.serializer(), msg))) return null
            msg
        } catch (e: Exception) {
            return null
        }
        val ok = when (m) {
            is ServerMsg.Pair2 -> Hex.isHex(m.pc, 32) && cleanText(m.name, 60) && Hex.isHex(m.b, 512) && Hex.isHex(m.c, 64)
            is ServerMsg.Pair4 -> Hex.isHex(m.tok, 64) && cleanText(m.name, 60)
            is ServerMsg.Hello -> m.v == v && Hex.isHex(m.pc, 32) && cleanText(m.name, 60) && m.gen >= 0
            is ServerMsg.StateMsg -> checkState(m.st)
            is ServerMsg.Synced -> checkSnapshot(m.snap, v) == null && m.gen >= 0 && Hex.isHex(m.bid, 32)
            is ServerMsg.Changed -> m.gen >= 0
            is ServerMsg.Err -> cleanText(m.e, 60)
            is ServerMsg.Pong -> true
            is ServerMsg.Handoff -> m.tracks.size in 1..MAX_PLAY && m.tracks.all(::checkTrack) && m.start in 0 until m.tracks.size &&
                m.pos in 0..MAX_POS_MS && cleanText(m.src, 100)
            is ServerMsg.Take -> true
        }
        return if (ok) m else null
    }

    // ---------------------------------------------------------------- messaggi del telefono

    private fun obj(t: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject { put("t", t); body() }.toString()

    fun auth(dev: String, tok: String, v: Int = VERSION) = obj("auth") { put("v", v); put("dev", dev); put("tok", tok) }
    fun pair1(dev: String, name: String, a: String) = obj("pair1") { put("v", VERSION); put("dev", dev); put("name", name); put("a", a) }
    fun pair3(c: String) = obj("pair3") { put("c", c) }
    fun toggle() = obj("toggle")
    fun next() = obj("next")
    fun prev() = obj("prev")
    fun ping() = obj("ping")
    fun seek(ms: Long) = obj("seek") { put("ms", ms.coerceIn(0, MAX_POS_MS)) }
    fun volume(v: Float) = obj("vol") { put("v", v.coerceIn(0f, 1f)) }
    fun shuffle(on: Boolean) = obj("shuffle") { put("on", on) }
    fun repeat(m: String) = obj("repeat") { put("m", m) }
    fun jump(i: Int, id: String) = obj("jump") { put("i", i); put("id", id) }
    fun play(tracks: List<WTrack>, start: Int, pos: Long, src: String): String {
        val list = json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(WTrack.serializer()), tracks)
        return JsonObject(mapOf("t" to JsonPrimitive("play"), "tracks" to list, "start" to JsonPrimitive(start), "pos" to JsonPrimitive(pos.coerceIn(0, MAX_POS_MS)), "src" to JsonPrimitive(clean(src, 100)))).toString()
    }
    /** Dove suona il telefono: [on] = usa il PC per l'audio. */
    fun route(on: Boolean, playing: Boolean, title: String) = obj("route") { put("on", on); put("playing", playing); put("title", clean(title, MAX_TEXT)) }
    fun pull() = obj("pull")
    fun add(tracks: List<WTrack>, next: Boolean): String {
        val list = json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(WTrack.serializer()), tracks.take(MAX_PLAY))
        return JsonObject(mapOf("t" to JsonPrimitive("add"), "tracks" to list, "next" to JsonPrimitive(next))).toString()
    }
    fun sync(snap: Snapshot, bid: String): String {
        val s: JsonElement = json.encodeToJsonElement(Snapshot.serializer(), snap)
        return JsonObject(mapOf("t" to JsonPrimitive("sync"), "snap" to s, "bid" to JsonPrimitive(bid))).toString()
    }
}

@Serializable
data class WTrack(val id: String, val title: String = "", val artists: String = "", val dur: Int = 0, val thumb: String = "")

@Serializable
data class SPlaylist(val uid: String, val name: String, val src: String, val url: String = "", val ids: List<String>, val upd: Long)

@Serializable
data class Snapshot(val tracks: List<WTrack> = emptyList(), val playlists: List<SPlaylist> = emptyList(), val favs: List<String> = emptyList())

@Serializable
data class State(
    val id: String = "",
    val title: String = "",
    val artists: String = "",
    val thumb: String = "",
    val dur: Long = 0,
    val pos: Long = 0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val vol: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val src: String = "",
    val queue: List<WTrack> = emptyList(),
    val qoff: Int = 0,
    val qlen: Int = 0,
    val cur: Long = -1
)

@Serializable
sealed class ServerMsg {
    @Serializable @SerialName("pair2") data class Pair2(val pc: String, val name: String, val b: String, val c: String) : ServerMsg()
    @Serializable @SerialName("pair4") data class Pair4(val tok: String, val name: String) : ServerMsg()
    @Serializable @SerialName("hello") data class Hello(val v: Int, val pc: String, val name: String, val gen: Long) : ServerMsg()
    @Serializable @SerialName("state") data class StateMsg(val st: State) : ServerMsg()
    @Serializable @SerialName("synced") data class Synced(val snap: Snapshot, val gen: Long, val bid: String) : ServerMsg()
    @Serializable @SerialName("changed") data class Changed(val gen: Long) : ServerMsg()
    @Serializable @SerialName("err") data class Err(val e: String) : ServerMsg()
    @Serializable @SerialName("pong") data object Pong : ServerMsg()
    /** Il PC passa la sua musica al telefono (dal brano [start], al punto [pos]) e si ferma. */
    @Serializable @SerialName("handoff") data class Handoff(val tracks: List<WTrack>, val start: Int, val pos: Long, val src: String, val play: Boolean) : ServerMsg()
    /** Il PC chiede la musica del telefono: il telefono la passa al PC. */
    @Serializable @SerialName("take") data object Take : ServerMsg()
}
