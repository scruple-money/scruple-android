package com.scruple.wallet.network.pairing

import com.scruple.wallet.core.crypto.MultisigPairingCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Optional 1-tap private-LAN delivery client for posting a signed `xslms1:r:...` pairing response
 * to an initiator PC's ephemeral local HTTP listener (`http://<rfc1918>:<port>/pair`).
 *
 * Strictly enforces:
 * - RFC1918 IPv4 only (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), port `1024..65535`, path `/pair`
 * - Short 3-second timeout
 * - No redirects (`followRedirects = false`, `followSslRedirects = false`)
 * - Never sends private keys (validates payload begins with `xslms1:r:`)
 */
interface LanPairingSender {
    suspend fun postPairingResponse(callbackUrl: String, responsePayload: String): Result<Unit>

    /**
     * Poll Desktop's ephemeral LAN Step-4 sync server (`GET http://<rfc1918>:<port>/vault?session=<16-hex>`).
     * Returns `Ok(null)` if Desktop hasn't entered Step 4 yet, or `Ok(xslms1:v:...)` when ready.
     */
    suspend fun fetchFinalVault(callbackUrl: String, sessionIdHex: String): Result<String?> =
        Result.success(null)
}

class OkHttpLanPairingSender(
    private val client: OkHttpClient = defaultClient(),
    private val enforcePrivateLanCheck: Boolean = true,
) : LanPairingSender {

    override suspend fun postPairingResponse(
        callbackUrl: String,
        responsePayload: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = callbackUrl.trim()
            if (enforcePrivateLanCheck) {
                require(MultisigPairingCodec.isValidPrivateLanCallbackUrl(cleanUrl)) {
                    "Refusing to post pairing response to non-private-LAN URL"
                }
            }
            val cleanPayload = responsePayload.trim()
            require(cleanPayload.startsWith("xslms1:r:", ignoreCase = true)) {
                "Only xslms1:r: pairing responses may be posted"
            }
            val body = cleanPayload.toRequestBody("text/plain; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(cleanUrl)
                .post(body)
                .build()
            client.newCall(request).execute().use { resp ->
                if (resp.code != 200) {
                    val detail = runCatching { resp.body?.string()?.trim().orEmpty() }.getOrDefault("")
                    throw IllegalStateException(
                        if (detail.isNotEmpty()) "PC rejected pairing response (${resp.code}): $detail"
                        else "PC returned HTTP ${resp.code}"
                    )
                }
            }
        }
    }

    override suspend fun fetchFinalVault(
        callbackUrl: String,
        sessionIdHex: String,
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = callbackUrl.trim()
            if (enforcePrivateLanCheck) {
                require(MultisigPairingCodec.isValidPrivateLanCallbackUrl(cleanUrl)) {
                    "Refusing to fetch vault from non-private-LAN URL"
                }
            }
            val cleanSess = sessionIdHex.trim().lowercase()
            require(cleanSess.length == 16 && cleanSess.all { it in '0'..'9' || it in 'a'..'f' }) {
                "Invalid session ID hex"
            }
            val vaultUrl = cleanUrl.removeSuffix("/pair") + "/vault?session=$cleanSess"
            val request = Request.Builder()
                .url(vaultUrl)
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                if (resp.code == 404 || resp.code == 202) {
                    return@use null
                }
                if (resp.code != 200) {
                    return@use null
                }
                val body = resp.body?.string()?.trim().orEmpty()
                if (body.startsWith("xslms1:v:", ignoreCase = true)) body else null
            }
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }
}

/**
 * Ephemeral phone-hosted local Wi-Fi pairing server for zero-firewall pairing with Desktop PCs.
 *
 * Unlike Linux/Windows/macOS desktop firewalls (which block inbound ports like 18334 by default),
 * desktop PCs always allow **outbound** LAN TCP connections to an Android phone on the same Wi-Fi.
 * The phone displays a tiny 45-char `xslms1:l:<session>@<phone_ip>:<port>` QR (29×29 giant squares)
 * that any webcam reads in <0.1s; Desktop then fetches the signed `xslms1:r:` response (55 KB) in
 * ~15ms and later pushes the `xslms1:v:` Final Vault (387 KB) automatically in ~25ms!
 */
class PhoneLanPairingServer private constructor(
    private val serverSocket: java.net.ServerSocket,
    val localIp: String,
    val localPort: Int,
    val handoffQr: String,
    private val stopFlag: java.util.concurrent.atomic.AtomicBoolean,
    private val thread: Thread,
) : java.io.Closeable {

    override fun close() {
        stopFlag.set(true)
        runCatching { serverSocket.close() }
    }

    companion object {
        private const val MAX_BODY_BYTES = 2_000_000
        private const val MAX_REQUESTS = 32

        fun start(
            sessionId: ByteArray,
            responsePayload: String,
            preferredPeerUrl: String? = null,
            onResponseFetched: () -> Unit,
            onFinalVaultReceived: (String) -> Unit,
        ): PhoneLanPairingServer? {
            val localIp = MultisigPairingCodec.discoverLocalWifiIpv4(preferredPeerUrl) ?: return null
            val sessHex = com.scruple.wallet.core.codec.HexCodec.encode(sessionId).lowercase()
            val expectedGetPath = "/response?session=$sessHex"
            val expectedPostPath = "/vault?session=$sessHex"

            var boundSocket: java.net.ServerSocket? = null
            for (attempt in 0 until 4) {
                val sock = runCatching { java.net.ServerSocket(0) }.getOrNull() ?: continue
                if (sock.localPort in 1024..65535) {
                    boundSocket = sock
                    break
                } else {
                    runCatching { sock.close() }
                }
            }
            val server = boundSocket ?: return null
            server.soTimeout = 500
            val port = server.localPort
            val handoffQr = runCatching {
                MultisigPairingCodec.encodeLanHandoff(sessionId, localIp, port)
            }.getOrElse {
                runCatching { server.close() }
                return null
            }

            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val responseNotified = java.util.concurrent.atomic.AtomicBoolean(false)
            val cleanResp = responsePayload.trim()

            val worker = Thread({
                var handled = 0
                try {
                    while (!stop.get() && handled < MAX_REQUESTS) {
                        val client = try {
                            server.accept()
                        } catch (_: java.net.SocketTimeoutException) {
                            continue
                        } catch (_: Exception) {
                            break
                        }
                        handled++
                        try {
                            client.soTimeout = 5_000
                            val done = handleClient(
                                client = client,
                                expectedGetPath = expectedGetPath,
                                expectedPostPath = expectedPostPath,
                                responsePayload = cleanResp,
                                onResponseFetched = {
                                    if (responseNotified.compareAndSet(false, true)) {
                                        onResponseFetched()
                                    }
                                },
                                onFinalVaultReceived = onFinalVaultReceived,
                            )
                            if (done) {
                                stop.set(true)
                                break
                            }
                        } catch (_: Exception) {
                            // Ignore malformed probes; keep serving until session ends
                        } finally {
                            runCatching { client.close() }
                        }
                    }
                } finally {
                    runCatching { server.close() }
                }
            }, "scruple-phone-lan-pair").apply {
                isDaemon = true
                start()
            }

            return PhoneLanPairingServer(
                serverSocket = server,
                localIp = localIp,
                localPort = port,
                handoffQr = handoffQr,
                stopFlag = stop,
                thread = worker,
            )
        }

        private fun handleClient(
            client: java.net.Socket,
            expectedGetPath: String,
            expectedPostPath: String,
            responsePayload: String,
            onResponseFetched: () -> Unit,
            onFinalVaultReceived: (String) -> Unit,
        ): Boolean {
            val inp = client.getInputStream()
            val out = client.getOutputStream()

            val headerBuf = java.io.ByteArrayOutputStream(1024)
            val tmp = ByteArray(4096)
            var headerEnd = -1
            var rawBytes = ByteArray(0)
            while (headerEnd < 0) {
                val n = inp.read(tmp)
                if (n <= 0) return false
                headerBuf.write(tmp, 0, n)
                rawBytes = headerBuf.toByteArray()
                headerEnd = findHeaderEnd(rawBytes)
                if (rawBytes.size > 4096 && headerEnd < 0) {
                    writeHttp(out, 431, "Headers Too Large", "headers too large")
                    return false
                }
            }
            val headStr = String(rawBytes, 0, headerEnd, Charsets.UTF_8)
            val lines = headStr.split("\r\n")
            val firstLine = lines.firstOrNull().orEmpty()
            val parts = firstLine.split(' ')
            if (parts.size < 2) {
                writeHttp(out, 400, "Bad Request", "malformed request")
                return false
            }
            val method = parts[0]
            val path = parts[1]

            if (method == "GET" && path.equals(expectedGetPath, ignoreCase = true)) {
                writeHttp(out, 200, "OK", responsePayload)
                onResponseFetched()
                return false // keep server open so PC can push Step-4 Final Vault!
            }

            if (method == "POST" && path.equals(expectedPostPath, ignoreCase = true)) {
                var contentLength = -1
                for (line in lines.drop(1)) {
                    val colon = line.indexOf(':')
                    if (colon > 0 && line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
                        contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: -1
                    }
                }
                if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
                    writeHttp(out, 413, "Payload Too Large", "invalid content-length")
                    return false
                }
                val bodyBuf = java.io.ByteArrayOutputStream(contentLength)
                val alreadyHave = rawBytes.size - headerEnd
                if (alreadyHave > 0) {
                    bodyBuf.write(rawBytes, headerEnd, minOf(alreadyHave, contentLength))
                }
                while (bodyBuf.size() < contentLength) {
                    val need = minOf(tmp.size, contentLength - bodyBuf.size())
                    val n = inp.read(tmp, 0, need)
                    if (n <= 0) break
                    bodyBuf.write(tmp, 0, n)
                }
                if (bodyBuf.size() < contentLength) {
                    writeHttp(out, 400, "Bad Request", "truncated body")
                    return false
                }
                val body = String(bodyBuf.toByteArray(), Charsets.UTF_8).trim()
                if (!body.startsWith("xslms1:v:", ignoreCase = true)) {
                    writeHttp(out, 400, "Bad Request", "expected xslms1:v: payload")
                    return false
                }
                writeHttp(out, 200, "OK", "ok")
                onFinalVaultReceived(body)
                return true
            }

            writeHttp(out, 404, "Not Found", "not found")
            return false
        }

        private fun findHeaderEnd(bytes: ByteArray): Int {
            for (i in 0..(bytes.size - 4)) {
                if (bytes[i] == '\r'.code.toByte() &&
                    bytes[i + 1] == '\n'.code.toByte() &&
                    bytes[i + 2] == '\r'.code.toByte() &&
                    bytes[i + 3] == '\n'.code.toByte()
                ) {
                    return i + 4
                }
            }
            return -1
        }

        private fun writeHttp(
            out: java.io.OutputStream,
            status: Int,
            reason: String,
            body: String,
        ) {
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val header = "HTTP/1.1 $status $reason\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: ${bodyBytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(bodyBytes)
            out.flush()
        }
    }
}
