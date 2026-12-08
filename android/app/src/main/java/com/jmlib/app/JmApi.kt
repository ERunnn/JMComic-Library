package com.jmlib.app

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 禁漫接口的加解密。
 *
 * token = md5(ts + secret)
 * 响应 = base64 -> AES-ECB(密钥 md5(ts + secret)) -> 去 PKCS7 padding -> UTF-8 JSON
 */
object JmCrypto {

    const val APP_VERSION = "2.1.14"

    private const val TOKEN_SECRET = "185Hcomic3PAPP7R"
    private const val DATA_SECRET = "185Hcomic3PAPP7R"
    const val SCRAMBLE_TOKEN_SECRET = "18comicAPPContent"
    private const val DOMAIN_SECRET = "diosfjckwpqpdfjkvnqQjsik"

    fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(32)
        for (b in d) {
            val v = b.toInt() and 0xFF
            if (v < 16) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }

    fun tokenAndParam(ts: String, secret: String = TOKEN_SECRET): Pair<String, String> =
        md5(ts + secret) to "$ts,$APP_VERSION"

    /** 解密接口返回的 data 字段。ts 为空串时用于解密域名服务的响应。 */
    fun decodeResp(data: String, ts: String, secret: String = DATA_SECRET): String {
        val raw = java.util.Base64.getMimeDecoder().decode(data)
        val key = md5(ts + secret).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        val dec = cipher.doFinal(raw)
        var len = dec.size
        if (len > 0) {
            val pad = dec[len - 1].toInt() and 0xFF
            if (pad in 1..16) len -= pad
        }
        return String(dec, 0, len, Charsets.UTF_8)
    }

    fun decodeDomainList(data: String): String = decodeResp(data, "", DOMAIN_SECRET)
}

/** 极简 HTTP，只用 HttpURLConnection，不引三方库。 */
object Http {

    const val UA =
        "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 20000,
        cookieJar: MutableMap<String, String>? = null,
    ): ByteArray {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (cookieJar != null && cookieJar.isNotEmpty() && !headers.containsKey("Cookie")) {
                    setRequestProperty(
                        "Cookie",
                        cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" },
                    )
                }
            }
            val code = conn.responseCode

            // 接口要求带 cookie，从响应里捡 Set-Cookie
            if (cookieJar != null) {
                conn.headerFields.forEach { (k, v) ->
                    if (k != null && k.equals("Set-Cookie", ignoreCase = true) && v != null) {
                        v.forEach { line ->
                            val kv = line.split(";").firstOrNull()?.split("=", limit = 2)
                            if (kv != null && kv.size == 2) {
                                cookieJar[kv[0].trim()] = kv[1].trim()
                            }
                        }
                    }
                }
            }

            if (code >= 400) {
                val err = conn.errorStream?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
                throw ApiException(code, "HTTP $code ${err.take(120)}")
            }
            val stream = conn.inputStream
            return if ((conn.contentEncoding ?: "").contains("gzip", true)) {
                GZIPInputStream(stream).use { it.readBytes() }
            } else {
                stream.use { it.readBytes() }
            }
        } finally {
            conn?.disconnect()
        }
    }

    fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 20000,
        cookieJar: MutableMap<String, String>? = null,
    ): String = String(get(url, headers, timeoutMs, cookieJar), Charsets.UTF_8)
}

class ApiException(val code: Int, message: String) : Exception(message)

// ---------------- 数据模型 ----------------

data class AlbumBrief(
    val id: String,
    val title: String,
    val author: String,
    val category: String,
    val tags: List<String>,
)

data class ChapterRef(val id: String, val name: String)

data class AlbumDetail(
    val id: String,
    val title: String,
    val author: String,
    val tags: List<String>,
    val description: String,
    val pageCount: Int,
    val chapters: List<ChapterRef>,
) {
    val chapterCount: Int get() = chapters.size.coerceAtLeast(1)
}

data class ChapterDetail(
    val id: String,
    val name: String,
    val albumId: String,
    val images: List<String>,
)

// ---------------- 接口 ----------------

object JmApi {

    private val DEFAULT_DOMAINS = listOf(
        "www.cdnutc.club",
        "www.cdnutc.cc",
        "www.cdngwc.net",
        "www.cdngwc.club",
    )

    private val DOMAIN_SERVERS = listOf(
        "https://rup4a04-c01.tos-ap-southeast-1.bytepluses.com/newsvr-2025.txt",
        "https://rup4a04-c02.tos-cn-hongkong.bytepluses.com/newsvr-2025.txt",
        "https://rup4a04-c03.tos-cn-beijing.bytepluses.com.cn/newsvr-2025.txt",
    )

    @Volatile
    private var domains: List<String> = DEFAULT_DOMAINS

    @Volatile
    private var domainReady = false

    /** 接口要求带 cookie（ipcountry / ipm5），从 /setting 的 Set-Cookie 拿。 */
    private val cookieJar: MutableMap<String, String> =
        java.util.Collections.synchronizedMap(LinkedHashMap())

    @Volatile
    private var cookieReady = false

    @Synchronized
    private fun ensureCookies() {
        if (cookieReady) return
        try {
            request("/setting", emptyMap(), skipCookie = true)
        } catch (_: Exception) {
        }
        cookieReady = true
    }

    @Volatile
    var imgHost: String = "https://cdn-msp.jmdanjonproxy.vip"
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun currentDomains(): List<String> = domains

    /** 拉一次最新 API 域名；失败就继续用内置的。 */
    @Synchronized
    fun ensureDomain() {
        if (domainReady) return
        for (url in DOMAIN_SERVERS) {
            try {
                val bytes = Http.get(url, mapOf("User-Agent" to Http.UA), 12000)
                var text = String(bytes, Charsets.UTF_8)
                // 去掉开头的非 ASCII 字符
                var i = 0
                while (i < text.length && text[i].code > 127) i++
                text = text.substring(i).trim()
                val json = JSONObject(JmCrypto.decodeDomainList(text))
                val arr = json.optJSONArray("Server") ?: continue
                val list = ArrayList<String>()
                for (k in 0 until arr.length()) {
                    val d = arr.optString(k).trim()
                    if (d.isNotEmpty()) list.add(d)
                }
                if (list.isNotEmpty()) {
                    domains = list
                    domainReady = true
                    return
                }
            } catch (_: Exception) {
                // 换下一个域名服务器
            }
        }
        // 全部失败：标记为已尝试，避免每次都重试
        domainReady = true
    }

    private fun buildUrl(domain: String, path: String, params: Map<String, String>): String {
        val q = params.entries.joinToString("&") { "${it.key}=${urlEncode(it.value)}" }
        return "https://$domain$path" + if (q.isEmpty()) "" else "?$q"
    }

    private fun urlEncode(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /**
     * 请求一次 API，自动切域名重试。
     * 返回值是解密后的 JSONObject。
     */
    fun request(
        path: String,
        params: Map<String, String> = emptyMap(),
        tokenSecret: String = "185Hcomic3PAPP7R",
        rawText: Boolean = false,
        skipCookie: Boolean = false,
    ): String {
        ensureDomain()
        if (!skipCookie) ensureCookies()
        var last: Exception? = null

        for (domain in domains) {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val (token, tokenParam) = JmCrypto.tokenAndParam(ts, tokenSecret)
            val headers = mapOf(
                "User-Agent" to Http.UA,
                "Accept-Encoding" to "gzip, deflate",
                "token" to token,
                "tokenparam" to tokenParam,
            )
            try {
                val text = Http.getText(buildUrl(domain, path, params), headers, 20000, cookieJar)
                if (rawText) return text

                val obj = JSONObject(text)
                val code = obj.optInt("code", -1)
                if (code != 200) {
                    throw ApiException(code, obj.optString("errorMsg", "code=$code"))
                }
                val data = if (obj.isNull("data")) "" else obj.optString("data", "")
                if (data.isEmpty()) return ""
                return JmCrypto.decodeResp(data, ts, tokenSecret)
            } catch (e: Exception) {
                last = e
                lastError = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
        throw last ?: ApiException(-1, "所有域名都不可用")
    }

    private fun requestJson(
        path: String,
        params: Map<String, String> = emptyMap(),
        tokenSecret: String = "185Hcomic3PAPP7R",
    ): JSONObject {
        val text = request(path, params, tokenSecret)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    // ---- 具体接口 ----

    fun refreshImgHost() {
        try {
            val o = requestJson("/setting")
            val host = o.optString("img_host", "")
            if (host.startsWith("http")) imgHost = host.trimEnd('/')
        } catch (_: Exception) {
        }
    }

    fun categoriesFilter(page: Int, time: String, order: String = "mv"): List<AlbumBrief> {
        val o = "mv_$time"
        val json = requestJson(
            "/categories/filter",
            mapOf("page" to page.toString(), "order" to "", "c" to "all", "o" to o),
        )
        return parseBriefList(json)
    }

    fun search(query: String, page: Int): List<AlbumBrief> {
        val json = requestJson(
            "/search",
            mapOf(
                "main_tag" to "0",
                "search_query" to query,
                "page" to page.toString(),
                "o" to "mr",
                "t" to "a",
            ),
        )
        // 直接搜 JM 号会返回 redirect_aid
        val redirect = json.optString("redirect_aid", "")
        if (redirect.isNotEmpty() && redirect != "0") {
            val detail = albumDetail(redirect)
            return listOf(AlbumBrief(detail.id, detail.title, detail.author, "", detail.tags))
        }
        return parseBriefList(json)
    }

    /** 作者等字段有时是字符串、有时是 JSON 数组，统一成 "A/B"。 */
    private fun textOrArray(o: JSONObject, key: String): String {
        return when (val v = o.opt(key)) {
            null, JSONObject.NULL -> ""
            is org.json.JSONArray -> (0 until v.length())
                .mapNotNull { v.optString(it).takeIf { s -> s.isNotBlank() } }
                .joinToString("/")
            else -> v.toString()
        }
    }

    private fun parseBriefList(json: JSONObject): List<AlbumBrief> {
        val arr = json.optJSONArray("content") ?: return emptyList()
        val out = ArrayList<AlbumBrief>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            if (id.isEmpty()) continue
            val cat = o.optJSONObject("category")?.optString("title", "").orEmpty()
            val tagsArr = o.optJSONArray("tags")
            val tags = ArrayList<String>()
            if (tagsArr != null) {
                for (k in 0 until tagsArr.length()) tags.add(tagsArr.optString(k))
            }
            out.add(
                AlbumBrief(
                    id = id,
                    title = o.optString("name", ""),
                    author = textOrArray(o, "author"),
                    category = cat,
                    tags = tags,
                )
            )
        }
        return out
    }

    fun albumDetail(albumId: String): AlbumDetail {
        var json = requestJson("/album", mapOf("id" to albumId))
        // 传的是章节 ID 时会返回 series_id 指向真正的本子
        val seriesId = json.optString("series_id", "")
        if (seriesId.isNotEmpty() && seriesId != "0" && seriesId != albumId) {
            json = requestJson("/album", mapOf("id" to seriesId))
        }
        val chapters = ArrayList<ChapterRef>()
        val series = json.optJSONArray("series")
        if (series != null) {
            for (i in 0 until series.length()) {
                val s = series.optJSONObject(i) ?: continue
                chapters.add(ChapterRef(s.optString("id", ""), s.optString("name", "")))
            }
        }
        val tagsArr = json.optJSONArray("tags")
        val tags = ArrayList<String>()
        if (tagsArr != null) {
            for (k in 0 until tagsArr.length()) tags.add(tagsArr.optString(k))
        }
        val id = json.optString("id", albumId)
        if (chapters.isEmpty()) chapters.add(ChapterRef(id, json.optString("name", "")))

        return AlbumDetail(
            id = id,
            title = json.optString("name", ""),
            author = textOrArray(json, "author"),
            tags = tags,
            description = json.optString("description", ""),
            pageCount = json.optString("total_photos", "0").toIntOrNull() ?: 0,
            chapters = chapters,
        )
    }

    fun chapter(photoId: String): ChapterDetail {
        val json = requestJson("/chapter", mapOf("id" to photoId))
        val imgs = json.optJSONArray("images")
        val list = ArrayList<String>()
        if (imgs != null) {
            for (i in 0 until imgs.length()) {
                val s = imgs.optString(i)
                if (s.isNotEmpty()) list.add(s)
            }
        }
        return ChapterDetail(
            id = json.optString("id", photoId),
            name = json.optString("name", ""),
            albumId = json.optString("series_id", ""),
            images = list,
        )
    }

    /** 取图片切割参数。这个接口返回的不是 JSON，用正则抠。 */
    fun scrambleId(photoId: String): Int {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val text = try {
            request(
                "/chapter_view_template",
                mapOf(
                    "id" to photoId,
                    "mode" to "vertical",
                    "page" to "0",
                    "app_img_shunt" to "1",
                    "express" to "off",
                    "v" to ts,
                ),
                tokenSecret = JmCrypto.SCRAMBLE_TOKEN_SECRET,
                rawText = true,
            )
        } catch (_: Exception) {
            return 0
        }
        return Regex("var scramble_id = (\\d+);").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    fun imageUrl(photoId: String, filename: String): String = "$imgHost/media/photos/$photoId/$filename"
}
