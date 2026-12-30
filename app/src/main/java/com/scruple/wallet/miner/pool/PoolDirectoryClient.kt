package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.params.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

const val POOL_DIRECTORY_API_URL: String = "https://pools.scruple.money/api/v1/pools"
const val POOL_DIRECTORY_SHARE_CAUTION_PCT: Double = 25.0

data class PoolDirectoryAlert(
    val level: String = "info",
    val code: String = "",
    val title: String = "",
    val message: String = "",
)

data class PoolDirectoryDecentralizationSummary(
    val trackedHashrateHps: Long = 0L,
    val trackedPoolSharePct: Double = 0.0,
    val soloUnknownHashrateHps: Long = 0L,
    val soloUnknownSharePct: Double = 0.0,
    val top1SharePct: Double = 0.0,
    val top2SharePct: Double = 0.0,
    val top3SharePct: Double = 0.0,
    val largestPoolName: String? = null,
    val hhiNetwork: Int = 0,
    val hhiNetworkLabel: String = "",
    val riskLevel: String = "healthy",
    val alerts: List<PoolDirectoryAlert> = emptyList(),
    val onlinePoolCount: Int = 0,
    val totalPoolCount: Int = 0,
)

data class PoolDirectoryDecentralizationScore(
    val recommended: Boolean = false,
    val score: Int = 0,
    val synced: Boolean = false,
    val heightLag: Long = 0L,
    val reasons: List<String> = emptyList(),
    val cautionReasons: List<String> = emptyList(),
)

data class PoolDirectoryPoolStats(
    val height: Long? = null,
    val hashrateHps: Long = 0L,
    val hashrate1hHps: Long = 0L,
    val networkSharePct: Double = 0.0,
    val miners: Int = 0,
    val workers: Int = 0,
    val blocksFound: Int = 0,
    val blocksConfirmed: Int = 0,
    val expectedBlockEtaSecs: Long? = null,
    val uptimeSecs: Long = 0L,
    val totalPaidGrains: Long = 0L,
)

data class PoolDirectoryEntry(
    val id: String,
    val name: String,
    val network: String,
    val protocol: String,
    val website: String,
    val wsUrl: String,
    val tls: Boolean,
    val regions: List<String>,
    val regionLabel: String,
    val payoutScheme: String,
    val privacyMode: String,
    val notes: String,
    val feeBps: Int,
    val minPayoutGrains: Long,
    val coinbaseMaturity: Long,
    val status: String,
    val stale: Boolean,
    val apiLatencyMs: Long?,
    val stats: PoolDirectoryPoolStats,
    val decentralization: PoolDirectoryDecentralizationScore,
    val defaultWorker: String,
) {
    val isOnline: Boolean get() = status.equals("online", ignoreCase = true)
    val isDecentralizationRecommended: Boolean
        get() = PoolDirectoryLogic.isPoolDecentralizationRecommended(this)
}

data class PoolDirectorySnapshot(
    val schemaVersion: String = "",
    val network: String = "mainnet",
    val updatedAt: Long = 0L,
    val networkHashrateHps: Long = 0L,
    val decentralization: PoolDirectoryDecentralizationSummary = PoolDirectoryDecentralizationSummary(),
    val pools: List<PoolDirectoryEntry> = emptyList(),
    val fetchedAtEpochMs: Long = System.currentTimeMillis(),
) {
    val recommendedPools: List<PoolDirectoryEntry>
        get() = pools.filter { PoolDirectoryLogic.isPoolDecentralizationRecommended(it) }
}

/**
 * Pure decentralization selection, sorting, and canonical URL deduplication helpers matching
 * `scruple/src/pool.rs` (`pools.scruple.money` integration, PR #70).
 */
object PoolDirectoryLogic {
    private val secureRandom = SecureRandom()

    /** Canonical comparison key for deduplicating pool WebSocket URLs across saved & directory entries. */
    fun canonicalPoolUrlKey(url: String): String {
        val parsed = PoolUrlValidator.derivePoolHttpEndpoint(url).getOrNull()
        if (parsed != null) {
            val scheme = if (parsed.useTls) "wss" else "ws"
            val host = parsed.host.lowercase()
            val defaultPort = if (parsed.useTls) 443 else 80
            val hostPart = if (parsed.port == defaultPort) host else "$host:${parsed.port}"
            val rawPath = url.trim().substringAfter("://", "").substringAfter('/', "")
                .substringBefore('?').substringBefore('#').trimEnd('/')
            val path = if (rawPath.isEmpty()) "" else "/$rawPath"
            return "$scheme://$hostPart$path"
        }
        return url.trim().trimEnd('/').lowercase()
    }

    /**
     * Local safety gate matching `scruple/src/pool.rs::is_pool_decentralization_recommended`:
     * online, TLS (`wss://`), synced to chain tip, marked recommended, and strictly below 25% share.
     */
    fun isPoolDecentralizationRecommended(pool: PoolDirectoryEntry): Boolean =
        pool.status.equals("online", ignoreCase = true) &&
            pool.tls &&
            pool.decentralization.recommended &&
            pool.decentralization.synced &&
            PoolUrlValidator.clampPoolPct(pool.stats.networkSharePct, 100.0) < POOL_DIRECTORY_SHARE_CAUTION_PCT

    /**
     * Inverse-share decentralization weight matching `pools.scruple.money`'s `pickWeightedPool`:
     * smaller healthy pools receive strictly higher selection weight to spread network hashrate.
     */
    fun poolDecentralizationWeight(pool: PoolDirectoryEntry): Double {
        val share = PoolUrlValidator.clampPoolPct(pool.stats.networkSharePct, 100.0)
        val score = pool.decentralization.score.coerceIn(10, 100).toDouble()
        return (1.0 / (share + 2.0)) * (score / 50.0)
    }

    fun sortPoolsForDecentralization(pools: List<PoolDirectoryEntry>): List<PoolDirectoryEntry> =
        pools.sortedWith(
            compareByDescending<PoolDirectoryEntry> { isPoolDecentralizationRecommended(it) }
                .thenByDescending { it.status.equals("online", ignoreCase = true) }
                .thenByDescending { it.decentralization.score }
                .thenBy { PoolUrlValidator.clampPoolPct(it.stats.networkSharePct, 100.0) }
                .thenBy { it.feeBps }
                .thenBy { it.name.lowercase() }
                .thenBy { it.wsUrl },
        )

    /**
     * Deterministically pick one recommended pool using inverse-share weighting given [unitSample]
     * in `[0.0, 1.0)`. Excludes [excludeUrl] when another recommended pool exists so repeated rolls
     * rotate to a fresh pool.
     */
    fun pickWeightedDecentralizedPoolWithUnit(
        pools: List<PoolDirectoryEntry>,
        unitSample: Double,
        excludeUrl: String? = null,
    ): PoolDirectoryEntry? {
        val recommended = pools.filter { isPoolDecentralizationRecommended(it) }
        if (recommended.isEmpty()) return null
        val excludeKey = excludeUrl?.takeIf { it.isNotBlank() }?.let(::canonicalPoolUrlKey)
        val candidates = if (excludeKey != null) {
            val filtered = recommended.filter { canonicalPoolUrlKey(it.wsUrl) != excludeKey }
            filtered.ifEmpty { recommended }
        } else {
            recommended
        }
        val weights = candidates.map { poolDecentralizationWeight(it) }
        val total = weights.sum()
        if (total <= 0.0 || !total.isFinite()) return candidates.firstOrNull()
        val u = if (unitSample.isFinite()) unitSample.coerceIn(0.0, 0.999999999) else 0.0
        var target = u * total
        for (i in candidates.indices) {
            target -= weights[i]
            if (target < 0.0) return candidates[i]
        }
        return candidates.last()
    }

    fun pickWeightedDecentralizedPool(
        pools: List<PoolDirectoryEntry>,
        excludeUrl: String? = null,
    ): PoolDirectoryEntry? =
        pickWeightedDecentralizedPoolWithUnit(pools, secureRandom.nextDouble(), excludeUrl)

    /**
     * Convert a sanitized directory entry into a local [SavedPoolProfile], intentionally NEVER
     * importing any remote `custom_address` field so a remote directory can never hijack payouts.
     */
    fun toSavedPoolProfile(entry: PoolDirectoryEntry): SavedPoolProfile = SavedPoolProfile(
        name = PoolUrlValidator.sanitizePoolDisplayStr(entry.name, 48).ifEmpty { entry.wsUrl },
        url = entry.wsUrl,
        worker = entry.defaultWorker.ifBlank { PoolProtocol.DEFAULT_WORKER_NAME },
        customAddress = "",
    )
}

interface PoolDirectoryApi {
    suspend fun fetchDirectory(expectedNetwork: Network): Result<PoolDirectorySnapshot>
}

/**
 * OkHttp client for `https://pools.scruple.money/api/v1/pools` with strict 256 KiB cap,
 * TLS/protocol validation, and untrusted remote string sanitization.
 */
class OkHttpPoolDirectoryClient(
    private val endpointUrl: String = POOL_DIRECTORY_API_URL,
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = DEFAULT_JSON,
) : PoolDirectoryApi {

    override suspend fun fetchDirectory(expectedNetwork: Network): Result<PoolDirectorySnapshot> =
        withContext(Dispatchers.IO) {
            try {
                val body = httpGetBounded(endpointUrl).getOrElse {
                    return@withContext Result.failure(it)
                }
                val payload = json.decodeFromString(DirectoryPoolsApiDto.serializer(), body)
                if (payload.network.isNotBlank()) {
                    val parsedNet = PoolProtocolCodec.parseNetworkName(payload.network)
                    if (parsedNet != null && parsedNet != expectedNetwork) {
                        return@withContext Result.failure(
                            IllegalStateException(
                                "Pool directory returned '${parsedNet.rpcName}', expected '${expectedNetwork.rpcName}'",
                            ),
                        )
                    }
                }

                val seenUrlKeys = LinkedHashSet<String>()
                val entries = ArrayList<PoolDirectoryEntry>()
                for (raw in payload.pools.take(MAX_DIRECTORY_POOLS)) {
                    if (raw.protocol.isNotBlank() &&
                        !raw.protocol.equals(PoolProtocol.PROTOCOL_VERSION, ignoreCase = true)
                    ) {
                        continue
                    }
                    if (raw.network.isNotBlank()) {
                        val pNet = PoolProtocolCodec.parseNetworkName(raw.network)
                        if (pNet != null && pNet != expectedNetwork) continue
                    }
                    val rawWsUrl = raw.wsUrl.ifBlank { raw.guiProfile?.url.orEmpty() }
                    val validWsUrl = PoolUrlValidator.validatePoolUrl(rawWsUrl).getOrNull() ?: continue
                    val key = PoolDirectoryLogic.canonicalPoolUrlKey(validWsUrl)
                    if (!seenUrlKeys.add(key)) continue

                    val cleanWebsite = raw.website.trim().takeIf {
                        it.startsWith("https://", ignoreCase = true) && it.length <= 200
                    }.orEmpty()
                    val cleanName = PoolUrlValidator.sanitizePoolDisplayStr(
                        raw.name.ifBlank { raw.guiProfile?.name.orEmpty() },
                        48,
                    ).ifEmpty { validWsUrl }
                    val defaultWorker = PoolUrlValidator.sanitizePoolDisplayStr(
                        raw.guiProfile?.worker.orEmpty(),
                        32,
                    ).ifEmpty { PoolProtocol.DEFAULT_WORKER_NAME }

                    entries.add(
                        PoolDirectoryEntry(
                            id = PoolUrlValidator.sanitizePoolDisplayStr(raw.id, 48).ifEmpty { key },
                            name = cleanName,
                            network = expectedNetwork.rpcName,
                            protocol = PoolProtocol.PROTOCOL_VERSION,
                            website = cleanWebsite,
                            wsUrl = validWsUrl,
                            tls = validWsUrl.startsWith("wss://", ignoreCase = true),
                            regions = raw.regions.take(8)
                                .mapNotNull { PoolUrlValidator.sanitizePoolDisplayStr(it, 16).takeIf(String::isNotEmpty) },
                            regionLabel = PoolUrlValidator.sanitizePoolDisplayStr(raw.regionLabel, 32),
                            payoutScheme = PoolUrlValidator.sanitizePoolDisplayStr(raw.payoutScheme, 24),
                            privacyMode = PoolUrlValidator.sanitizePoolDisplayStr(raw.privacyMode, 24),
                            notes = PoolUrlValidator.sanitizePoolDisplayStr(raw.notes, 140),
                            feeBps = raw.feeBps.coerceIn(0, 10_000),
                            minPayoutGrains = raw.minPayoutGrains.coerceAtLeast(0L),
                            coinbaseMaturity = raw.coinbaseMaturity.coerceAtLeast(0L),
                            status = PoolUrlValidator.sanitizePoolDisplayStr(raw.status, 16).lowercase(),
                            stale = raw.stale,
                            apiLatencyMs = raw.apiLatencyMs?.coerceAtLeast(0L),
                            stats = PoolDirectoryPoolStats(
                                height = raw.stats.height?.coerceAtLeast(0L),
                                hashrateHps = raw.stats.hashrateHps.coerceAtLeast(0L),
                                hashrate1hHps = raw.stats.hashrate1hHps.coerceAtLeast(0L),
                                networkSharePct = PoolUrlValidator.clampPoolPct(raw.stats.networkSharePct, 100.0),
                                miners = raw.stats.miners.coerceAtLeast(0),
                                workers = raw.stats.workers.coerceAtLeast(0),
                                blocksFound = raw.stats.blocksFound.coerceAtLeast(0),
                                blocksConfirmed = raw.stats.blocksConfirmed.coerceAtLeast(0),
                                expectedBlockEtaSecs = raw.stats.expectedBlockEtaSecs?.coerceAtLeast(0L),
                                uptimeSecs = raw.stats.uptimeSecs.coerceAtLeast(0L),
                                totalPaidGrains = raw.stats.totalPaidGrains.coerceAtLeast(0L),
                            ),
                            decentralization = PoolDirectoryDecentralizationScore(
                                recommended = raw.decentralization.recommended,
                                score = raw.decentralization.score.coerceIn(0, 100),
                                synced = raw.decentralization.synced,
                                heightLag = raw.decentralization.heightLag.coerceAtLeast(0L),
                                reasons = raw.decentralization.reasons.take(6)
                                    .mapNotNull { PoolUrlValidator.sanitizePoolDisplayStr(it, 80).takeIf(String::isNotEmpty) },
                                cautionReasons = raw.decentralization.cautionReasons.take(6)
                                    .mapNotNull { PoolUrlValidator.sanitizePoolDisplayStr(it, 80).takeIf(String::isNotEmpty) },
                            ),
                            defaultWorker = defaultWorker,
                        ),
                    )
                }

                val sorted = PoolDirectoryLogic.sortPoolsForDecentralization(entries)
                val dec = payload.decentralization
                val summary = PoolDirectoryDecentralizationSummary(
                    trackedHashrateHps = dec.trackedHashrateHps.coerceAtLeast(0L),
                    trackedPoolSharePct = PoolUrlValidator.clampPoolPct(dec.trackedPoolSharePct, 100.0),
                    soloUnknownHashrateHps = dec.soloUnknownHashrateHps.coerceAtLeast(0L),
                    soloUnknownSharePct = PoolUrlValidator.clampPoolPct(dec.soloUnknownSharePct, 100.0),
                    top1SharePct = PoolUrlValidator.clampPoolPct(dec.top1SharePct, 100.0),
                    top2SharePct = PoolUrlValidator.clampPoolPct(dec.top2SharePct, 100.0),
                    top3SharePct = PoolUrlValidator.clampPoolPct(dec.top3SharePct, 100.0),
                    largestPoolName = dec.largestPoolName?.let {
                        PoolUrlValidator.sanitizePoolDisplayStr(it, 48).takeIf(String::isNotEmpty)
                    },
                    hhiNetwork = dec.hhiNetwork.coerceAtLeast(0),
                    hhiNetworkLabel = PoolUrlValidator.sanitizePoolDisplayStr(dec.hhiNetworkLabel, 32),
                    riskLevel = PoolUrlValidator.sanitizePoolDisplayStr(dec.riskLevel, 24).lowercase()
                        .ifEmpty { "healthy" },
                    alerts = dec.alerts.take(6).map { a ->
                        PoolDirectoryAlert(
                            level = PoolUrlValidator.sanitizePoolDisplayStr(a.level, 16).lowercase(),
                            code = PoolUrlValidator.sanitizePoolDisplayStr(a.code, 32),
                            title = PoolUrlValidator.sanitizePoolDisplayStr(a.title, 72),
                            message = PoolUrlValidator.sanitizePoolDisplayStr(a.message, 180),
                        )
                    },
                    onlinePoolCount = dec.onlinePoolCount.coerceAtLeast(sorted.count { it.isOnline }),
                    totalPoolCount = dec.totalPoolCount.coerceAtLeast(sorted.size),
                )

                Result.success(
                    PoolDirectorySnapshot(
                        schemaVersion = PoolUrlValidator.sanitizePoolDisplayStr(payload.schemaVersion, 16),
                        network = expectedNetwork.rpcName,
                        updatedAt = payload.updatedAt.coerceAtLeast(0L),
                        networkHashrateHps = payload.networkStats.networkHashrateHps.coerceAtLeast(0L),
                        decentralization = summary,
                        pools = sorted,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    private fun httpGetBounded(url: String): Result<String> {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "scruple-android")
            .get()
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(IOException("Pool directory HTTP ${resp.code}"))
                }
                val body = resp.body ?: return Result.failure(IOException("Empty pool directory response"))
                val contentLength = body.contentLength()
                if (contentLength > PoolProtocol.MAX_HTTP_BODY_BYTES) {
                    return Result.failure(IOException("Pool directory response exceeded 256 KiB cap"))
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                body.byteStream().use { stream ->
                    var total = 0
                    while (true) {
                        val read = stream.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > PoolProtocol.MAX_HTTP_BODY_BYTES) {
                            return Result.failure(IOException("Pool directory response exceeded 256 KiB cap"))
                        }
                        out.write(buf, 0, read)
                    }
                }
                Result.success(out.toString(Charsets.UTF_8.name()))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    @Serializable
    private data class DirectoryGuiProfileDto(
        val name: String = "",
        val url: String = "",
        val worker: String = "",
        // Intentionally ignored during conversion so a remote directory can never inject custom_address.
        @SerialName("custom_address") val customAddress: String = "",
    )

    @Serializable
    private data class DirectoryAlertDto(
        val level: String = "",
        val code: String = "",
        val title: String = "",
        val message: String = "",
    )

    @Serializable
    private data class DirectoryNetworkStatsDto(
        @SerialName("network_hashrate_hps") val networkHashrateHps: Long = 0L,
    )

    @Serializable
    private data class DirectoryDecentralizationSummaryDto(
        @SerialName("tracked_hashrate_hps") val trackedHashrateHps: Long = 0L,
        @SerialName("tracked_pool_share_pct") val trackedPoolSharePct: Double = 0.0,
        @SerialName("solo_unknown_hashrate_hps") val soloUnknownHashrateHps: Long = 0L,
        @SerialName("solo_unknown_share_pct") val soloUnknownSharePct: Double = 0.0,
        @SerialName("top1_share_pct") val top1SharePct: Double = 0.0,
        @SerialName("top2_share_pct") val top2SharePct: Double = 0.0,
        @SerialName("top3_share_pct") val top3SharePct: Double = 0.0,
        @SerialName("largest_pool_name") val largestPoolName: String? = null,
        @SerialName("hhi_network") val hhiNetwork: Int = 0,
        @SerialName("hhi_network_label") val hhiNetworkLabel: String = "",
        @SerialName("risk_level") val riskLevel: String = "",
        val alerts: List<DirectoryAlertDto> = emptyList(),
        @SerialName("online_pool_count") val onlinePoolCount: Int = 0,
        @SerialName("total_pool_count") val totalPoolCount: Int = 0,
    )

    @Serializable
    private data class DirectoryPoolStatsDto(
        val height: Long? = null,
        @SerialName("hashrate_hps") val hashrateHps: Long = 0L,
        @SerialName("hashrate_1h_hps") val hashrate1hHps: Long = 0L,
        @SerialName("network_share_pct") val networkSharePct: Double = 0.0,
        val miners: Int = 0,
        val workers: Int = 0,
        @SerialName("blocks_found") val blocksFound: Int = 0,
        @SerialName("blocks_confirmed") val blocksConfirmed: Int = 0,
        @SerialName("expected_block_eta_secs") val expectedBlockEtaSecs: Long? = null,
        @SerialName("uptime_secs") val uptimeSecs: Long = 0L,
        @SerialName("total_paid_grains") val totalPaidGrains: Long = 0L,
    )

    @Serializable
    private data class DirectoryDecentralizationScoreDto(
        val recommended: Boolean = false,
        val score: Int = 0,
        val synced: Boolean = false,
        @SerialName("height_lag") val heightLag: Long = 0L,
        val reasons: List<String> = emptyList(),
        @SerialName("caution_reasons") val cautionReasons: List<String> = emptyList(),
    )

    @Serializable
    private data class DirectoryPoolDto(
        val id: String = "",
        val name: String = "",
        val network: String = "",
        val protocol: String = "",
        val website: String = "",
        @SerialName("ws_url") val wsUrl: String = "",
        val regions: List<String> = emptyList(),
        @SerialName("region_label") val regionLabel: String = "",
        @SerialName("payout_scheme") val payoutScheme: String = "",
        @SerialName("privacy_mode") val privacyMode: String = "",
        val notes: String = "",
        @SerialName("fee_bps") val feeBps: Int = 0,
        @SerialName("min_payout_grains") val minPayoutGrains: Long = 0L,
        @SerialName("coinbase_maturity") val coinbaseMaturity: Long = 0L,
        val status: String = "",
        val stale: Boolean = false,
        @SerialName("api_latency_ms") val apiLatencyMs: Long? = null,
        val stats: DirectoryPoolStatsDto = DirectoryPoolStatsDto(),
        val decentralization: DirectoryDecentralizationScoreDto = DirectoryDecentralizationScoreDto(),
        @SerialName("gui_profile") val guiProfile: DirectoryGuiProfileDto? = null,
    )

    @Serializable
    private data class DirectoryPoolsApiDto(
        @SerialName("schema_version") val schemaVersion: String = "",
        val network: String = "",
        @SerialName("updated_at") val updatedAt: Long = 0L,
        @SerialName("network_stats") val networkStats: DirectoryNetworkStatsDto = DirectoryNetworkStatsDto(),
        val decentralization: DirectoryDecentralizationSummaryDto = DirectoryDecentralizationSummaryDto(),
        val pools: List<DirectoryPoolDto> = emptyList(),
    )

    companion object {
        private const val MAX_DIRECTORY_POOLS = 128
        private const val HTTP_TIMEOUT_MS = 5_000L

        private val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(7_000L, TimeUnit.MILLISECONDS)
            .build()
    }
}
