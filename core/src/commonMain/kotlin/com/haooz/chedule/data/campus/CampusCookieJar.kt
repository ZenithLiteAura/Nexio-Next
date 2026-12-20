package com.haooz.chedule.data.campus

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Clock

/**
 * 一条 Cookie（RFC 6265 风格的最小模型）：带 domain / path / secure / 过期时间。
 * 校园统一认证常把同一份登录态以「不同名字、不同域」的 Cookie 发给多个子系统（教务 / 电费 / 门户），
 * 旧版扁平 name→value 罐会出现同名 JSESSIONID 互相覆盖、A 站 Cookie 发给 B 站的问题，故升级为域感知罐。
 */
data class CampusCookie(
    val name: String,
    val value: String,
    /** 小写、不带前导点。hostOnly=true 时必须与请求 host 完全相等。 */
    val domain: String,
    val path: String = "/",
    val hostOnly: Boolean = true,
    val secure: Boolean = false,
    /** 绝对过期时间（毫秒）；null 表示会话 Cookie。 */
    val expiresAtMillis: Long? = null,
)

/**
 * 域/路径感知 Cookie 罐：
 * - [absorb] 按「发来该 Set-Cookie 的请求 URL」落域、落路径，并处理删除/过期；
 * - [header] 按目标 URL 只带匹配的 Cookie（hostOnly 精确或子域匹配、path 前缀、https 才带 secure、未过期），
 *   path 长的排前面，同名多值保持加入顺序；
 * - [fromManualCookieHeader] 供功能包里的「Cookie 字段」（用户在 WebView 登录后抓取或粘贴）按字段对应 URL 注入。
 */
class CampusCookieJar(initial: List<CampusCookie> = emptyList()) {
    private val cookies = ArrayList<CampusCookie>().apply { addAll(initial) }
    private val mutex = Mutex()

    suspend fun header(url: String): String = mutex.withLock { headerLocked(url, nowMs()) }

    suspend fun snapshot(): List<CampusCookie> = mutex.withLock { cookies.toList() }

    suspend fun clear() = mutex.withLock { cookies.clear() }

    suspend fun absorb(setCookies: List<String>, requestUrl: String, nowMillis: Long = nowMs()) = mutex.withLock {
        if (setCookies.isEmpty()) return@withLock
        val request = parseUrl(requestUrl) ?: return@withLock
        for (raw in setCookies) {
            for (part in SPLIT_SET_COOKIE.split(raw)) absorbOne(part.trim(), request, nowMillis)
        }
    }

    /** 手动粘贴/抓取的 Cookie 头（`a=b; c=d`）按 URL 的 host 注入（hostOnly、path=/、不设过期）。 */
    suspend fun injectFromHeader(headerText: String, url: String) = mutex.withLock {
        val request = parseUrl(url) ?: return@withLock
        for (pair in headerText.split(';')) {
            val text = pair.trim()
            if (text.isEmpty()) continue
            val eq = text.indexOf('=')
            if (eq <= 0) continue
            val name = text.substring(0, eq).trim()
            val value = text.substring(eq + 1).trim()
            if (name.isEmpty()) continue
            // 容忍用户误粘贴了 "Cookie:" 前缀
            if (name.equals("Cookie", ignoreCase = true) && value.isEmpty()) continue
            putLocked(CampusCookie(name, value, request.host, "/", hostOnly = true, secure = false, expiresAtMillis = null))
        }
    }

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    private fun headerLocked(url: String, nowMillis: Long): String {
        val request = parseUrl(url) ?: return ""
        return cookies.asSequence()
            .filter { matches(it, request, nowMillis) }
            .sortedByDescending { it.path.length }
            .joinToString("; ") { "${it.name}=${it.value}" }
    }

    private fun matches(cookie: CampusCookie, request: ParsedUrl, nowMillis: Long): Boolean {
        val expires = cookie.expiresAtMillis
        if (expires != null && expires <= nowMillis) return false
        if (cookie.secure && !request.https) return false
        val host = request.host
        val domainMatch = if (cookie.hostOnly) host == cookie.domain else host == cookie.domain || host.endsWith(".${cookie.domain}")
        if (!domainMatch) return false
        val path = request.path.ifEmpty { "/" }
        val cookiePath = cookie.path.ifEmpty { "/" }
        if (path == cookiePath) return true
        if (!path.startsWith(cookiePath)) return false
        return cookiePath.endsWith("/") || path.getOrNull(cookiePath.length) == '/'
    }

    private fun putLocked(cookie: CampusCookie) {
        cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
        if (cookie.value.isNotEmpty() && cookie.value != "deleted") cookies.add(cookie)
    }

    private fun absorbOne(raw: String, request: ParsedUrl, nowMillis: Long) {
        val parts = raw.split(';')
        val first = parts.firstOrNull()?.trim().orEmpty()
        val eq = first.indexOf('=')
        if (eq <= 0) return
        val name = first.substring(0, eq).trim()
        val value = first.substring(eq + 1).trim()
        if (name.isEmpty()) return
        var domainAttr: String? = null
        var path: String? = null
        var secure = false
        var hostOnly = true
        var maxAge: Long? = null
        var expiresAt: Long? = null
        for (index in 1 until parts.size) {
            val attr = parts[index].trim()
            if (attr.isEmpty()) continue
            val attrEq = attr.indexOf('=')
            val key = (if (attrEq >= 0) attr.substring(0, attrEq) else attr).trim().lowercase()
            val attrValue = if (attrEq >= 0) attr.substring(attrEq + 1).trim() else ""
            when (key) {
                "domain" -> {
                    val d = attrValue.trim().trimStart('.').lowercase()
                    if (d.isNotEmpty()) { domainAttr = d; hostOnly = false }
                }
                "path" -> path = attrValue.takeIf { it.startsWith("/") }
                "secure" -> secure = true
                "max-age" -> maxAge = attrValue.toLongOrNull()
                "expires" -> expiresAt = parseCookieDate(attrValue)
            }
        }
        val domain = domainAttr?.let { d ->
            // 只接受请求 host 本身或其父域，避免被其它域写入 Cookie。
            if (request.host == d || request.host.endsWith(".$d")) d else return
        } ?: request.host
        val cookiePath = path ?: defaultPath(request.path)
        val expired = (maxAge != null && maxAge <= 0L) || (maxAge == null && expiresAt != null && expiresAt <= nowMillis)
        val expiresAbsolute: Long? = when {
            maxAge != null -> if (maxAge <= 0L) nowMillis - 1 else nowMillis + maxAge * 1000L
            else -> expiresAt
        }
        val cookie = CampusCookie(name, value, domain, cookiePath, hostOnly, secure, expiresAbsolute)
        if (expired && expiresAbsolute == null) return
        if (expiresAbsolute != null && expiresAbsolute <= nowMillis) {
            cookies.removeAll { it.name == name && it.domain == domain && it.path == cookiePath }
            return
        }
        putLocked(cookie)
    }

    companion object {
        /** Expires 里的逗号后跟的是日期而不是新 cookie，用「逗号 + name=」切分合并后的多个 Set-Cookie。 */
        private val SPLIT_SET_COOKIE = Regex(",(?=\\s*[A-Za-z0-9_\\-]+=)")

        private data class ParsedUrl(val host: String, val path: String, val https: Boolean)

        private fun parseUrl(url: String): ParsedUrl? {
            val trimmed = url.trim()
            val schemeEnd = trimmed.indexOf("://")
            if (schemeEnd <= 0) return null
            val scheme = trimmed.substring(0, schemeEnd).lowercase()
            var rest = trimmed.substring(schemeEnd + 3)
            val hash = rest.indexOf('#')
            if (hash >= 0) rest = rest.substring(0, hash)
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val rawPath = if (slash >= 0) rest.substring(slash) else "/"
            val path = rawPath.substringBefore('?')
            // 去端口 / 用户信息
            var host = authority.substringAfterLast('@').lowercase()
            if (host.startsWith("[")) {
                val end = host.indexOf(']')
                if (end >= 0) host = host.substring(0, end + 1)
            } else {
                host = host.substringBefore(':')
            }
            if (host.isEmpty()) return null
            return ParsedUrl(host, path.ifEmpty { "/" }, scheme == "https")
        }

        private fun defaultPath(requestPath: String): String {
            if (!requestPath.startsWith("/")) return "/"
            val lastSlash = requestPath.lastIndexOf('/')
            return if (lastSlash <= 0) "/" else requestPath.substring(0, lastSlash)
        }

        private val EXPIRES = Regex("^([A-Za-z]{3}),?\\s+(\\d{1,2})[-\\s]([A-Za-z]{3})[-\\s](\\d{2,4})\\s+(\\d{1,2}):(\\d{2}):(\\d{2})\\s+.*$")
        private val MONTHS = mapOf("jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12)

        /** 解析 RFC 1123 / RFC 850 / asctime 常见到期时间；解析失败返回 null（按会话 Cookie 处理）。 */
        internal fun parseCookieDate(text: String): Long? {
            val value = text.trim()
            // 常见形态：Wed, 21 Oct 2015 07:28:00 GMT
            val m1 = Regex("^(?:[A-Za-z]{3}),?\\s+(\\d{1,2})[-\\s]([A-Za-z]{3})[-\\s](\\d{2,4})\\s+(\\d{1,2}):(\\d{2}):(\\d{2})").find(value)
            val m2 = if (m1 == null) Regex("^[A-Za-z]{3}\\s+([A-Za-z]{3})\\s+(\\d{1,2})\\s+(\\d{1,2}):(\\d{2}):(\\d{2})\\s+(\\d{2,4})").find(value) else null
            return try {
                if (m1 != null) {
                    val day = m1.groupValues[1].toInt(); val month = MONTHS[m1.groupValues[2].lowercase()] ?: return null
                    val year = m1.groupValues[3].toInt().let { if (it < 100) (if (it >= 70) 1900 + it else 2000 + it) else it }
                    val h = m1.groupValues[4].toInt(); val min = m1.groupValues[5].toInt(); val s = m1.groupValues[6].toInt()
                    LocalDateTime(year, month, day, h, min, s).toInstant(TimeZone.UTC).toEpochMilliseconds()
                } else if (m2 != null) {
                    val month = MONTHS[m2.groupValues[1].lowercase()] ?: return null
                    val day = m2.groupValues[2].toInt(); val h = m2.groupValues[3].toInt(); val min = m2.groupValues[4].toInt(); val s = m2.groupValues[5].toInt()
                    val year = m2.groupValues[6].toInt().let { if (it < 100) (if (it >= 70) 1900 + it else 2000 + it) else it }
                    LocalDateTime(year, month, day, h, min, s).toInstant(TimeZone.UTC).toEpochMilliseconds()
                } else null
            } catch (_: Exception) { null }
        }
    }
}
