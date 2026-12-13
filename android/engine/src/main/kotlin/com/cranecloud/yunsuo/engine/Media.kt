package com.cranecloud.yunsuo.engine

import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import org.w3c.dom.Element
import java.io.IOException
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

// ───────────────────────── 数据结构 ─────────────────────────

/** 加密信息。method = AES-128；keyHex 为手动指定的密钥（优先于 uri）。 */
@Serializable
data class MediaKey(val method: String, val uri: String? = null, val ivHex: String? = null, val keyHex: String? = null)

/** 一个分片。offset/length < 0 表示整段请求。key = keys 里的序号，-1 = 不加密。 */
@Serializable
data class MediaPart(val url: String, val offset: Long = -1, val length: Long = -1, val key: Int = -1, val seq: Long = 0)

@Serializable
data class MediaTrack(val type: String, val ext: String, val init: MediaPart? = null, val parts: List<MediaPart>)

@Serializable
data class MediaPlan(
    val source: String,
    val tracks: List<MediaTrack>,
    val keys: List<MediaKey> = emptyList(),
    val duration: Double = 0.0,
    val live: Boolean = false,
) {
    val partCount get() = tracks.sumOf { it.parts.size + if (it.init != null) 1 else 0 }
}

/** 用户选定的清晰度：怎样重新构建计划。 */
@Serializable
data class MediaChoice(
    val source: String,          // hls | dash
    val manifest: String,        // 主清单地址（dash 的 mpd / hls 的 master 或 media）
    val video: String? = null,   // hls：视频（或音视频混合）media playlist；dash：Representation id
    val audio: String? = null,   // hls：独立音轨 playlist；dash：音频 Representation id
    val keyHex: String? = null,  // 手动 AES key（十六进制或 base64）
    val ivHex: String? = null,
)

/** 给界面选的清晰度。 */
data class MediaVariant(val label: String, val bandwidth: Long, val height: Int, val choice: MediaChoice)

data class MediaInfo(val source: String, val variants: List<MediaVariant>, val duration: Double, val title: String?)

class MediaException(msg: String) : IOException(msg)

// ───────────────────────── 解析 ─────────────────────────

object MediaParser {

    fun looksLikeMedia(url: String, mime: String? = null): String? {
        val m = mime?.lowercase().orEmpty()
        val path = runCatching { URI(url).path?.lowercase() }.getOrNull() ?: url.lowercase()
        return when {
            m.contains("mpegurl") || path.endsWith(".m3u8") || path.endsWith(".m3u") -> "hls"
            m.contains("dash+xml") || path.endsWith(".mpd") -> "dash"
            else -> null
        }
    }

    fun fetchText(client: OkHttpClient, url: String, headers: Map<String, String>, s: EngineSettings): Pair<String, String> {
        val req = Http.request(url, headers, s).removeHeader("Accept-Encoding").get().build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw HttpStatusException(r.code, "HTTP ${r.code}")
            val body = r.body?.string() ?: ""
            return r.request.url.toString() to body
        }
    }

    /** 读清单，列出可选清晰度（最高的在前）。 */
    fun inspect(client: OkHttpClient, url: String, headers: Map<String, String>, s: EngineSettings): MediaInfo {
        val (finalUrl, text) = fetchText(client, url, headers, s)
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return when {
            t.startsWith("#EXTM3U") -> inspectHls(finalUrl, t)
            t.startsWith("<") && t.contains("<MPD", ignoreCase = true) -> inspectDash(finalUrl, t)
            else -> throw MediaException("不是 m3u8 或 MPD 清单")
        }
    }

    // ── HLS ──

    private fun attrs(line: String): Map<String, String> {
        val out = HashMap<String, String>()
        val body = line.substringAfter(':', "")
        Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)").findAll(body).forEach { m ->
            out[m.groupValues[1]] = m.groupValues[2].trim('"')
        }
        return out
    }

    private fun resolve(base: String, ref: String): String = runCatching { URI(base).resolve(ref.trim().replace(" ", "%20")).toString() }.getOrDefault(ref)

    private fun inspectHls(url: String, text: String): MediaInfo {
        val lines = text.lines().map { it.trim() }
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF") }) {
            val dur = lines.filter { it.startsWith("#EXTINF:") }.sumOf { it.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0 }
            return MediaInfo("hls", listOf(MediaVariant("原始", 0, 0, MediaChoice("hls", url, video = url))), dur, null)
        }
        // 音轨组：GROUP-ID → 默认（或第一条）URI
        val audioGroups = HashMap<String, String>()
        lines.filter { it.startsWith("#EXT-X-MEDIA:") }.forEach { l ->
            val a = attrs(l)
            if (a["TYPE"] == "AUDIO" && a["URI"] != null) {
                val g = a["GROUP-ID"] ?: ""
                if (g !in audioGroups || a["DEFAULT"] == "YES") audioGroups[g] = resolve(url, a["URI"]!!)
            }
        }
        val vs = ArrayList<MediaVariant>()
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val a = attrs(lines[i])
            val uri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val bw = a["BANDWIDTH"]?.toLongOrNull() ?: a["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0
            val res = a["RESOLUTION"]
            val h = res?.substringAfter('x')?.toIntOrNull() ?: 0
            val audio = a["AUDIO"]?.let { audioGroups[it] }
            val label = buildString {
                append(if (h > 0) "${h}p" else if (a["CODECS"]?.contains("mp4a") == true && res == null) "仅音频" else "清晰度")
                if (bw > 0) append(" · ${Fmt.speed(bw / 8, true).replace("ps", "")}")
            }
            vs += MediaVariant(label, bw, h, MediaChoice("hls", url, video = resolve(url, uri), audio = audio))
        }
        return MediaInfo("hls", vs.distinctBy { it.choice.video }.sortedWith(compareByDescending<MediaVariant> { it.height }.thenByDescending { it.bandwidth }), 0.0, null)
    }

    private class HlsMedia(val parts: List<MediaPart>, val init: MediaPart?, val keys: List<MediaKey>, val duration: Double, val live: Boolean, val ext: String)

    private fun parseHlsMedia(url: String, text: String, keyOffset: Int, manualKey: String?, manualIv: String?): HlsMedia {
        if (!text.trimStart('\uFEFF').startsWith("#EXTM3U")) throw MediaException("不是 m3u8")
        val lines = text.lines().map { it.trim() }
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) throw MediaException("嵌套的主清单")
        var seq = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0
        val keys = ArrayList<MediaKey>()
        var curKey = -1
        var init: MediaPart? = null
        var pendingRange: Pair<Long, Long>? = null
        var lastEnd = 0L
        var dur = 0.0
        var segDur = 0.0
        val parts = ArrayList<MediaPart>()
        for (l in lines) {
            when {
                l.startsWith("#EXT-X-KEY:") -> {
                    val a = attrs(l)
                    val m = a["METHOD"] ?: "NONE"
                    curKey = when (m) {
                        "NONE" -> -1
                        "AES-128" -> {
                            keys += MediaKey("AES-128", a["URI"]?.let { resolve(url, it) }, manualIv ?: a["IV"]?.removePrefix("0x")?.removePrefix("0X"), manualKey)
                            keyOffset + keys.size - 1
                        }
                        else -> throw MediaException("不支持的加密方式 $m（DRM 保护的视频无法下载）")
                    }
                }
                l.startsWith("#EXT-X-MAP:") -> {
                    val a = attrs(l)
                    val br = a["BYTERANGE"]
                    val (len, off) = if (br != null) br.substringBefore('@').toLong() to (br.substringAfter('@', "0").toLongOrNull() ?: 0) else -1L to -1L
                    init = MediaPart(resolve(url, a["URI"] ?: continue), off, len, curKey, -1)
                }
                l.startsWith("#EXTINF:") -> segDur = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                l.startsWith("#EXT-X-BYTERANGE:") -> {
                    val v = l.substringAfter(':')
                    val len = v.substringBefore('@').trim().toLong()
                    val off = if ('@' in v) v.substringAfter('@').trim().toLong() else lastEnd
                    pendingRange = len to off
                }
                l.isNotEmpty() && !l.startsWith("#") -> {
                    val (len, off) = pendingRange ?: (-1L to -1L)
                    if (off >= 0) lastEnd = off + len
                    parts += MediaPart(resolve(url, l), off, len, curKey, seq)
                    seq++; dur += segDur; segDur = 0.0; pendingRange = null
                }
            }
        }
        if (parts.isEmpty()) throw MediaException("清单里没有分片")
        val live = lines.none { it.startsWith("#EXT-X-ENDLIST") } && lines.none { it.startsWith("#EXT-X-PLAYLIST-TYPE:VOD") }
        val firstPath = runCatching { URI(parts[0].url).path.lowercase() }.getOrDefault("")
        val ext = when {
            init != null || firstPath.endsWith(".m4s") || firstPath.endsWith(".mp4") || firstPath.endsWith(".m4a") || firstPath.endsWith(".m4v") -> "mp4"
            firstPath.endsWith(".aac") -> "aac"
            firstPath.endsWith(".mp3") -> "mp3"
            else -> "ts"
        }
        return HlsMedia(parts, init, keys, dur, live, ext)
    }

    // ── DASH ──

    private fun children(e: Element, tag: String): List<Element> {
        val out = ArrayList<Element>()
        val nl = e.childNodes
        for (i in 0 until nl.length) { val n = nl.item(i); if (n is Element && (n.localName ?: n.tagName.substringAfter(':')) == tag) out += n }
        return out
    }

    private fun child(e: Element, tag: String) = children(e, tag).firstOrNull()

    private fun baseOf(e: Element, parent: String): String =
        child(e, "BaseURL")?.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { resolve(parent, it) } ?: parent

    fun parseIsoDuration(s: String?): Double {
        if (s.isNullOrBlank()) return 0.0
        val m = Regex("P(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?").find(s) ?: return 0.0
        val (d, h, mi, se) = m.destructured
        return (d.toDoubleOrNull() ?: 0.0) * 86400 + (h.toDoubleOrNull() ?: 0.0) * 3600 + (mi.toDoubleOrNull() ?: 0.0) * 60 + (se.toDoubleOrNull() ?: 0.0)
    }

    private fun parseXml(text: String): Element {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        return f.newDocumentBuilder().parse(text.byteInputStream()).documentElement
    }

    private class DashRep(val id: String, val type: String, val bandwidth: Long, val width: Int, val height: Int, val mime: String, val rep: Element, val set: Element, val period: Element, val base: String)

    private fun dashReps(url: String, mpd: Element): Pair<List<DashRep>, Double> {
        if (mpd.getAttribute("type") == "dynamic") throw MediaException("暂不支持直播 DASH")
        val dur = parseIsoDuration(mpd.getAttribute("mediaPresentationDuration"))
        val mpdBase = baseOf(mpd, url)
        val period = child(mpd, "Period") ?: throw MediaException("MPD 里没有 Period")
        val pBase = baseOf(period, mpdBase)
        val reps = ArrayList<DashRep>()
        for (set in children(period, "AdaptationSet")) {
            if (children(set, "ContentProtection").isNotEmpty()) throw MediaException("视频有 DRM 保护，无法下载")
            val sBase = baseOf(set, pBase)
            for (rep in children(set, "Representation")) {
                if (children(rep, "ContentProtection").isNotEmpty()) throw MediaException("视频有 DRM 保护，无法下载")
                val mime = rep.getAttribute("mimeType").ifEmpty { set.getAttribute("mimeType") }
                val ct = set.getAttribute("contentType")
                val type = when {
                    mime.startsWith("video") || ct == "video" -> "video"
                    mime.startsWith("audio") || ct == "audio" -> "audio"
                    else -> continue
                }
                reps += DashRep(
                    rep.getAttribute("id"), type, rep.getAttribute("bandwidth").toLongOrNull() ?: 0,
                    (rep.getAttribute("width").ifEmpty { set.getAttribute("width") }).toIntOrNull() ?: 0,
                    (rep.getAttribute("height").ifEmpty { set.getAttribute("height") }).toIntOrNull() ?: 0,
                    mime, rep, set, period, baseOf(rep, sBase),
                )
            }
        }
        if (reps.isEmpty()) throw MediaException("MPD 里没有可下载的音视频")
        return reps to dur
    }

    private fun inspectDash(url: String, text: String): MediaInfo {
        val (reps, dur) = dashReps(url, parseXml(text))
        val bestAudio = reps.filter { it.type == "audio" }.maxByOrNull { it.bandwidth }
        val videos = reps.filter { it.type == "video" }.sortedWith(compareByDescending<DashRep> { it.height }.thenByDescending { it.bandwidth })
        val vs = videos.map { v ->
            MediaVariant("${if (v.height > 0) "${v.height}p" else v.id} · ${Fmt.speed(v.bandwidth / 8, true).replace("ps", "")}", v.bandwidth, v.height,
                MediaChoice("dash", url, video = v.id, audio = bestAudio?.id))
        }.ifEmpty { listOfNotNull(bestAudio?.let { MediaVariant("仅音频", it.bandwidth, 0, MediaChoice("dash", url, audio = it.id)) }) }
        return MediaInfo("dash", vs, dur, null)
    }

    private fun template(t: String, id: String, bw: Long, number: Long?, time: Long?): String =
        Regex("\\$(RepresentationID|Number|Time|Bandwidth)(%0(\\d+)d)?\\$|\\$\\$").replace(t) { m ->
            if (m.value == "$$") return@replace "$"
            val v: String = when (m.groupValues[1]) {
                "RepresentationID" -> return@replace id
                "Number" -> (number ?: 0).toString()
                "Time" -> (time ?: 0).toString()
                else -> bw.toString()
            }
            val w = m.groupValues[3].toIntOrNull()
            if (w != null) v.padStart(w, '0') else v
        }

    private fun rangeOf(r: String?): Pair<Long, Long> {
        if (r.isNullOrBlank()) return -1L to -1L
        val a = r.substringBefore('-').trim().toLong(); val b = r.substringAfter('-').trim().toLong()
        return a to (b - a + 1)
    }

    private fun dashTrack(r: DashRep, dur: Double): MediaTrack {
        // SegmentTemplate 可以写在 Representation / AdaptationSet / Period，逐层合并属性
        val tpls = listOfNotNull(child(r.rep, "SegmentTemplate"), child(r.set, "SegmentTemplate"), child(r.period, "SegmentTemplate"))
        fun ta(name: String): String? = tpls.firstNotNullOfOrNull { e -> e.getAttribute(name).takeIf { it.isNotEmpty() } }
        val ext = if (r.mime.contains("webm")) "webm" else if (r.type == "audio") "m4a" else "mp4"
        if (tpls.isNotEmpty()) {
            val media = ta("media") ?: throw MediaException("SegmentTemplate 缺少 media")
            val timescale = ta("timescale")?.toLongOrNull() ?: 1
            val start = ta("startNumber")?.toLongOrNull() ?: 1
            val init = ta("initialization")?.let { MediaPart(resolve(r.base, template(it, r.id, r.bandwidth, null, null)), seq = -1) }
            val timeline = tpls.firstNotNullOfOrNull { child(it, "SegmentTimeline") }
            val parts = ArrayList<MediaPart>()
            if (timeline != null) {
                var t = 0L; var n = start
                for (sEl in children(timeline, "S")) {
                    sEl.getAttribute("t").toLongOrNull()?.let { t = it }
                    val d = sEl.getAttribute("d").toLong()
                    var rep = sEl.getAttribute("r").toIntOrNull() ?: 0
                    if (rep < 0) rep = if (dur > 0) (ceil((dur * timescale - t) / d).toInt() - 1).coerceAtLeast(0) else 0
                    repeat(rep + 1) {
                        parts += MediaPart(resolve(r.base, template(media, r.id, r.bandwidth, n, t)), seq = n)
                        t += d; n++
                    }
                }
            } else {
                val d = ta("duration")?.toDoubleOrNull() ?: throw MediaException("SegmentTemplate 缺少 duration")
                val count = if (dur > 0) ceil(dur * timescale / d).toLong() else throw MediaException("无法确定分片数量")
                for (i in 0 until count) parts += MediaPart(resolve(r.base, template(media, r.id, r.bandwidth, start + i, (i * d).toLong())), seq = start + i)
            }
            return MediaTrack(r.type, ext, init, parts)
        }
        val list = child(r.rep, "SegmentList") ?: child(r.set, "SegmentList")
        if (list != null) {
            val init = child(list, "Initialization")?.let { e ->
                val (o, l) = rangeOf(e.getAttribute("range"))
                MediaPart(e.getAttribute("sourceURL").takeIf { it.isNotEmpty() }?.let { resolve(r.base, it) } ?: r.base, o, l, seq = -1)
            }
            val parts = children(list, "SegmentURL").mapIndexed { i, e ->
                val (o, l) = rangeOf(e.getAttribute("mediaRange"))
                MediaPart(e.getAttribute("media").takeIf { it.isNotEmpty() }?.let { resolve(r.base, it) } ?: r.base, o, l, seq = i.toLong())
            }
            return MediaTrack(r.type, ext, init, parts)
        }
        // SegmentBase / 只有 BaseURL：整个文件一段
        return MediaTrack(r.type, ext, null, listOf(MediaPart(r.base)))
    }

    // ── 构建计划 ──

    fun buildPlan(client: OkHttpClient, c: MediaChoice, headers: Map<String, String>, s: EngineSettings): MediaPlan {
        if (c.source == "dash") {
            val (finalUrl, text) = fetchText(client, c.manifest, headers, s)
            val (reps, dur) = dashReps(finalUrl, parseXml(text))
            val v = c.video?.let { id -> reps.firstOrNull { it.id == id } }
                ?: if (c.video == null && c.audio == null) reps.filter { it.type == "video" }.maxByOrNull { it.height * 1_000_000_000L + it.bandwidth } else null
            val a = c.audio?.let { id -> reps.firstOrNull { it.id == id } }
                ?: if (c.audio == null && c.video == null) reps.filter { it.type == "audio" }.maxByOrNull { it.bandwidth } else null
            val tracks = listOfNotNull(v?.let { dashTrack(it, dur) }, a?.let { dashTrack(it, dur) })
            if (tracks.isEmpty()) throw MediaException("找不到所选清晰度")
            return MediaPlan("dash", tracks, emptyList(), dur)
        }
        var videoUrl = c.video ?: c.manifest
        var audioUrl = c.audio
        var (finalUrl, text) = fetchText(client, videoUrl, headers, s)
        if (text.contains("#EXT-X-STREAM-INF")) {
            // 给的是主清单：自动选最高清晰度
            val best = inspectHls(finalUrl, text).variants.firstOrNull() ?: throw MediaException("主清单里没有清晰度")
            videoUrl = best.choice.video!!; audioUrl = audioUrl ?: best.choice.audio
            fetchText(client, videoUrl, headers, s).let { finalUrl = it.first; text = it.second }
        }
        val keyHex = c.keyHex?.let { normalizeKey(it) }
        val vm = parseHlsMedia(finalUrl, text, 0, keyHex, c.ivHex)
        val tracks = arrayListOf(MediaTrack(if (audioUrl != null) "video" else "muxed", vm.ext, vm.init, vm.parts))
        val keys = ArrayList(vm.keys)
        if (audioUrl != null && audioUrl != videoUrl) {
            val (af, at) = fetchText(client, audioUrl, headers, s)
            val am = parseHlsMedia(af, at, keys.size, keyHex, c.ivHex)
            keys += am.keys
            tracks += MediaTrack("audio", am.ext, am.init, am.parts)
        }
        return MediaPlan("hls", tracks, keys, vm.duration, vm.live)
    }

    /** 接受十六进制（32 位）或 base64（1DM 的 m3u8_key_base64）。 */
    fun normalizeKey(k: String): String? {
        val t = k.trim().removePrefix("0x")
        if (t.matches(Regex("[0-9a-fA-F]{32}"))) return t.lowercase()
        return runCatching { java.util.Base64.getDecoder().decode(t) }.getOrNull()?.takeIf { it.size == 16 }?.joinToString("") { "%02x".format(it) }
    }
}
