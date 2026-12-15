package com.scruple.wallet.miner.pool

import java.net.InetAddress
import java.net.URI

/**
 * Derived HTTP(S) REST endpoint corresponding to a `scruple-pool-v1` WebSocket URL.
 */
data class PoolHttpEndpoint(
    val useTls: Boolean,
    val host: String,
    val port: Int,
    val basePrefix: String,
) {
    val scheme: String get() = if (useTls) "https" else "http"

    val defaultPort: Int get() = if (useTls) 443 else 80

    val formattedHost: String
        get() = if (host.contains(':')) "[$host]" else host

    val baseUrl: String
        get() {
            val portPart = if (port == defaultPort) "" else ":$port"
            return "$scheme://$formattedHost$portPart$basePrefix"
        }

    fun endpointUrl(path: String): String {
        val normalizedPath = if (path.startsWith('/')) path else "/$path"
        return "$baseUrl$normalizedPath"
    }
}

/**
 * Pool URL validation, HTTP REST endpoint derivation, plaintext-ws detection, and untrusted
 * remote display-string sanitization matching `scruple/src/pool.rs`.
 */
object PoolUrlValidator {

    /**
     * Normalize and validate a user-supplied `ws://` or `wss://` pool URL.
     */
    fun validatePoolUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Pool URL cannot be empty"))
        }
        if (!isAsciiPrintableNoWhitespace(trimmed)) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid pool URL: control, whitespace, and non-ASCII characters are not allowed"
                )
            )
        }
        if (trimmed.contains('#')) {
            return Result.failure(IllegalArgumentException("Pool URL must not include a #fragment"))
        }
        val schemeSep = trimmed.indexOf("://")
        if (schemeSep <= 0) {
            return Result.failure(
                IllegalArgumentException("Missing URL scheme: expected ws:// or wss://")
            )
        }
        val scheme = trimmed.substring(0, schemeSep).lowercase()
        if (scheme != "ws" && scheme != "wss") {
            return Result.failure(
                IllegalArgumentException("Unsupported pool URL scheme: expected ws:// or wss://")
            )
        }
        val derived = derivePoolHttpEndpoint(trimmed)
        if (derived.isFailure) {
            return Result.failure(derived.exceptionOrNull()!!)
        }
        return Result.success(trimmed)
    }

    /**
     * Parse a `ws://`, `wss://`, `http://`, or `https://` pool URL into a [PoolHttpEndpoint]
     * suitable for `/api/v1/` requests, stripping trailing `/ws/pool` or `/ws`.
     */
    fun derivePoolHttpEndpoint(poolUrl: String): Result<PoolHttpEndpoint> {
        val trimmed = poolUrl.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Pool URL cannot be empty"))
        }
        if (!isAsciiPrintableNoWhitespace(trimmed)) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid pool URL: control, whitespace, and non-ASCII characters are not allowed"
                )
            )
        }

        val withoutFrag = trimmed.substringBefore('#')
        val uri = try {
            URI(withoutFrag)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("Invalid pool URL: ${e.message}"))
        }

        val scheme = uri.scheme?.lowercase()
            ?: return Result.failure(
                IllegalArgumentException("Unsupported pool URL scheme: expected ws://, wss://, http://, or https://")
            )
        val useTls = when (scheme) {
            "wss", "https" -> true
            "ws", "http" -> false
            else -> return Result.failure(
                IllegalArgumentException("Unsupported pool URL scheme: expected ws://, wss://, http://, or https://")
            )
        }

        val rawAuthority = uri.rawAuthority
        if (rawAuthority.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("Pool URL is missing host"))
        }
        if (rawAuthority.contains('@')) {
            return Result.failure(IllegalArgumentException("Pool URL must not include userinfo"))
        }

        val defaultPort = if (useTls) 443 else 80
        val (host, port) = parseAuthority(rawAuthority, defaultPort).getOrElse {
            return Result.failure(it)
        }
        if (host.isEmpty()) {
            return Result.failure(IllegalArgumentException("Pool URL host cannot be empty"))
        }
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("Pool URL port must be 1..65535"))
        }
        if (!host.all { isValidHostChar(it) }) {
            return Result.failure(IllegalArgumentException("Invalid characters in pool host"))
        }

        val rawPath = (uri.rawPath ?: "").trimEnd('/')
        val stripped = stripAsciiCiSuffix(rawPath, "/ws/pool")
            ?: stripAsciiCiSuffix(rawPath, "/ws")
            ?: rawPath
        val cleanStripped = stripped.trimEnd('/')
        if (cleanStripped.any { it.code <= 0x1F || it.code == 0x7F || it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Invalid characters in pool URL path"))
        }
        val basePrefix = when {
            cleanStripped.isEmpty() -> ""
            cleanStripped.startsWith('/') -> cleanStripped
            else -> "/$cleanStripped"
        }

        return Result.success(
            PoolHttpEndpoint(
                useTls = useTls,
                host = host,
                port = port,
                basePrefix = basePrefix,
            )
        )
    }

    /**
     * Returns `true` when [url] uses plaintext `ws://` or `http://` targeting a non-loopback remote host.
     */
    fun isUnencryptedRemotePoolUrl(url: String): Boolean {
        val ep = derivePoolHttpEndpoint(url).getOrNull() ?: return false
        if (ep.useTls) return false
        val bare = ep.host.trim('[', ']')
        if (bare.equals("localhost", ignoreCase = true)) return false
        val isLoopbackIp = isLoopbackNumericLiteral(bare)
        return !isLoopbackIp
    }

    /**
     * Strip ASCII control characters, newlines, and Unicode bidi overrides from an untrusted
     * remote pool string and truncate cleanly at [maxChars] characters.
     */
    fun sanitizePoolDisplayStr(raw: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        val filtered = buildString(raw.length) {
            for (ch in raw) {
                val isBidi = ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
                if (!Character.isISOControl(ch) && !isBidi) {
                    append(ch)
                }
            }
        }.trim()
        if (filtered.length <= maxChars) return filtered
        if (maxChars == 1) return filtered.substring(0, 1)
        return filtered.substring(0, maxChars - 1) + "…"
    }

    /** Guard against `NaN`/`±Infinity` or negative/runaway remote pool percentages. */
    fun clampPoolPct(v: Double, max: Double): Double =
        if (v.isFinite()) v.coerceIn(0.0, max) else 0.0

    /** RFC 3986 path-segment percent encoding matching `pct_encode_path_segment` in `scruple/src/pool.rs`. */
    fun pctEncodePathSegment(s: String): String {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            val unreserved = (ch in 'a'..'z') ||
                (ch in 'A'..'Z') ||
                (ch in '0'..'9') ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            if (unreserved) {
                out.append(ch)
            } else {
                out.append('%')
                out.append(HEX_UPPER[u ushr 4])
                out.append(HEX_UPPER[u and 0x0F])
            }
        }
        return out.toString()
    }

    private fun parseAuthority(authority: String, defaultPort: Int): Result<Pair<String, Int>> {
        if (authority.startsWith('[')) {
            val endBracket = authority.indexOf(']')
            if (endBracket < 0) {
                return Result.failure(IllegalArgumentException("Malformed IPv6 host in pool URL"))
            }
            val host = authority.substring(1, endBracket)
            val after = authority.substring(endBracket + 1)
            val port = when {
                after.isEmpty() -> defaultPort
                after.startsWith(':') -> {
                    val parsed = after.substring(1).toIntOrNull()
                        ?: return Result.failure(IllegalArgumentException("Invalid port in pool URL"))
                    parsed
                }
                else -> return Result.failure(IllegalArgumentException("Malformed IPv6 authority in pool URL"))
            }
            return Result.success(host to port)
        }

        val lastColon = authority.lastIndexOf(':')
        if (lastColon >= 0) {
            val host = authority.substring(0, lastColon)
            val portStr = authority.substring(lastColon + 1)
            val port = portStr.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid port in pool URL"))
            return Result.success(host to port)
        }

        return Result.success(authority to defaultPort)
    }

    private fun isAsciiPrintableNoWhitespace(s: String): Boolean {
        for (ch in s) {
            val code = ch.code
            if (code > 0x7E || code <= 0x20) {
                return false
            }
        }
        return true
    }

    private fun isValidHostChar(ch: Char): Boolean =
        (ch in 'a'..'z') ||
            (ch in 'A'..'Z') ||
            (ch in '0'..'9') ||
            ch == '.' || ch == '-' || ch == '_' || ch == ':'

    private fun stripAsciiCiSuffix(s: String, suffix: String): String? {
        if (s.length < suffix.length) return null
        val split = s.length - suffix.length
        return if (s.regionMatches(split, suffix, 0, suffix.length, ignoreCase = true)) {
            s.substring(0, split)
        } else {
            null
        }
    }

    /**
     * Checks numeric IPv4/IPv6 loopback literals without triggering DNS resolution.
     */
    private fun isLoopbackNumericLiteral(host: String): Boolean {
        // IPv4 numeric check: a.b.c.d where all parts are decimal integers
        val ipv4Parts = host.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            val octets = ipv4Parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return octets[0] == 127
        }
        // IPv6 numeric literal contains ':' and only hex digits / ':' / '.'
        if (host.contains(':') && host.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
        }
        return false
    }

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
}
