package com.scruple.wallet.miner.pool

import com.scruple.wallet.core.crypto.AddressCodec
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
import java.util.concurrent.TimeUnit

/**
 * Lightweight REST API client for `scruple-pool` servers (`/api/v1/stats` & `/api/v1/miner/{addr}`).
 */
interface PoolRestApi {
    suspend fun fetchOverview(
        poolUrl: String,
        payoutAddress: String?,
        expectedNetwork: Network,
    ): Result<PoolRestOverview>
}

/**
 * OkHttp-backed implementation of [PoolRestApi] with 256 KiB response caps, strict timeouts,
 * network mismatch checks, and untrusted remote string sanitization.
 */
class OkHttpPoolRestClient(
    private val client: OkHttpClient = defaultClient(),
    private val json: Json = DEFAULT_JSON,
) : PoolRestApi {

    override suspend fun fetchOverview(
        poolUrl: String,
        payoutAddress: String?,
        expectedNetwork: Network,
    ): Result<PoolRestOverview> = withContext(Dispatchers.IO) {
        try {
            val endpoint = PoolUrlValidator.derivePoolHttpEndpoint(poolUrl).getOrElse {
                return@withContext Result.failure(it)
            }

            val statsBody = httpGetBounded(endpoint.endpointUrl("/api/v1/stats")).getOrElse {
                return@withContext Result.failure(it)
            }
            val stats = json.decodeFromString(RestStatsDto.serializer(), statsBody)

            if (stats.network.isNotBlank()) {
                val parsedNet = PoolProtocolCodec.parseNetworkName(stats.network)
                    ?: return@withContext Result.failure(
                        IllegalStateException(
                            "Pool reported unrecognized network '${PoolUrlValidator.sanitizePoolDisplayStr(stats.network, 24)}'"
                        )
                    )
                if (parsedNet != expectedNetwork) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            "Pool network mismatch: pool is on '${parsedNet.rpcName}', app is on '${expectedNetwork.rpcName}'"
                        )
                    )
                }
            }

            var minerFound = false
            var minerPending = 0L
            var minerPaid = 0L
            var minerAccepted = 0L
            var minerRejected = 0L
            var minerBestDiff = 0L
            var estSharePct = 0.0
            var estNextBlkGrains = 0L
            var minerWorkers: List<PoolWorkerSummary> = emptyList()

            val cleanAddr = payoutAddress?.trim().orEmpty()
            if (cleanAddr.isNotEmpty()) {
                val candidates = buildAddressLookupCandidates(cleanAddr, expectedNetwork)
                for (candidate in candidates) {
                    val encoded = PoolUrlValidator.pctEncodePathSegment(candidate)
                    val respText = httpGetBounded(endpoint.endpointUrl("/api/v1/miner/$encoded"))
                        .getOrNull() ?: continue
                    val parsed = runCatching {
                        json.decodeFromString(RestMinerLookupDto.serializer(), respText)
                    }.getOrNull() ?: continue

                    if (parsed.found || parsed.activeWorkers.isNotEmpty() || !minerFound) {
                        minerFound = parsed.found
                        minerPending = parsed.account.pendingGrains.coerceAtLeast(0L)
                        minerPaid = parsed.account.paidGrains.coerceAtLeast(0L)
                        minerAccepted = parsed.account.acceptedShares.coerceAtLeast(0L)
                        minerRejected = parsed.account.rejectedShares.coerceAtLeast(0L)
                        minerBestDiff = parsed.account.bestDifficulty.coerceAtLeast(0L)
                        estSharePct = PoolUrlValidator.clampPoolPct(parsed.estimatedPplnsSharePct, 100.0)
                        estNextBlkGrains = parsed.estimatedNextBlockGrains.coerceAtLeast(0L)
                        minerWorkers = parsed.activeWorkers
                            .take(MAX_LIGHTWEIGHT_WORKERS)
                            .map { w ->
                                PoolWorkerSummary(
                                    workerName = PoolUrlValidator.sanitizePoolDisplayStr(w.workerName, 32)
                                        .ifEmpty { "default" },
                                    agent = PoolUrlValidator.sanitizePoolDisplayStr(w.agent, 28),
                                    reportedHps = w.reportedHps.coerceAtLeast(0L),
                                    shareDifficulty = w.shareDifficulty.coerceAtLeast(0L),
                                    bestDifficulty = w.bestDifficulty.coerceAtLeast(0L),
                                    connectedSecs = w.connectedSecs.coerceAtLeast(0L),
                                )
                            }
                    }
                    if (parsed.found) break
                }
            }

            Result.success(
                PoolRestOverview(
                    poolUrl = poolUrl,
                    poolName = PoolUrlValidator.sanitizePoolDisplayStr(stats.poolName, 36),
                    network = PoolUrlValidator.sanitizePoolDisplayStr(stats.network, 16),
                    feeBps = stats.feeBps.coerceIn(0, 10_000),
                    coinbaseMaturity = stats.coinbaseMaturity.coerceAtLeast(0L),
                    minPayoutGrains = stats.minPayoutGrains.coerceAtLeast(0L),
                    height = stats.height.coerceAtLeast(0L),
                    activeWorkers = stats.activeWorkers.coerceAtLeast(0),
                    uniqueMinersConnected = stats.uniqueMinersConnected.coerceAtLeast(0),
                    poolHashrateHps = stats.poolHashrateHps.coerceAtLeast(0L),
                    poolNetworkSharePct = PoolUrlValidator.clampPoolPct(stats.poolNetworkSharePct, 100.0),
                    currentEffortPct = PoolUrlValidator.clampPoolPct(stats.currentEffortPct, 9_999.9),
                    expectedBlockEtaSecs = stats.expectedBlockEtaSecs.coerceAtLeast(0L),
                    blocksFound = stats.blocksFound.coerceAtLeast(0),
                    totalPaidGrains = stats.totalPaidGrains.coerceAtLeast(0L),
                    minerFound = minerFound,
                    minerPendingGrains = minerPending,
                    minerPaidGrains = minerPaid,
                    minerAcceptedShares = minerAccepted,
                    minerRejectedShares = minerRejected,
                    minerBestDifficulty = minerBestDiff,
                    estimatedPplnsSharePct = estSharePct,
                    estimatedNextBlockGrains = estNextBlkGrains,
                    minerWorkers = minerWorkers,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun buildAddressLookupCandidates(rawAddr: String, network: Network): List<String> {
        val candidates = mutableListOf(rawAddr)
        runCatching { AddressCodec.parseAddressForNetwork(rawAddr, network) }.onSuccess { parsed ->
            val bech = AddressCodec.formatBech32m(network, parsed.version, parsed.hash)
            val legacy = AddressCodec.formatLegacy(parsed.version, parsed.hash)
            if (bech !in candidates) candidates.add(bech)
            if (legacy !in candidates) candidates.add(legacy)
        }
        return candidates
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
                    return Result.failure(IOException("Pool HTTP ${resp.code}"))
                }
                val body = resp.body ?: return Result.failure(IOException("Empty pool HTTP response"))
                val contentLength = body.contentLength()
                if (contentLength > PoolProtocol.MAX_HTTP_BODY_BYTES) {
                    return Result.failure(IOException("Pool HTTP response exceeded 256 KiB cap"))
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
                            return Result.failure(IOException("Pool HTTP response exceeded 256 KiB cap"))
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
    private data class RestStatsDto(
        @SerialName("pool_name") val poolName: String = "",
        val network: String = "",
        @SerialName("fee_bps") val feeBps: Int = 0,
        @SerialName("coinbase_maturity") val coinbaseMaturity: Long = 0L,
        @SerialName("min_payout_grains") val minPayoutGrains: Long = 0L,
        val height: Long = 0L,
        @SerialName("active_workers") val activeWorkers: Int = 0,
        @SerialName("unique_miners_connected") val uniqueMinersConnected: Int = 0,
        @SerialName("pool_hashrate_hps") val poolHashrateHps: Long = 0L,
        @SerialName("pool_network_share_pct") val poolNetworkSharePct: Double = 0.0,
        @SerialName("current_effort_pct") val currentEffortPct: Double = 0.0,
        @SerialName("expected_block_eta_secs") val expectedBlockEtaSecs: Long = 0L,
        @SerialName("blocks_found") val blocksFound: Int = 0,
        @SerialName("total_paid_grains") val totalPaidGrains: Long = 0L,
    )

    @Serializable
    private data class RestAccountDto(
        @SerialName("pending_grains") val pendingGrains: Long = 0L,
        @SerialName("paid_grains") val paidGrains: Long = 0L,
        @SerialName("accepted_shares") val acceptedShares: Long = 0L,
        @SerialName("rejected_shares") val rejectedShares: Long = 0L,
        @SerialName("best_difficulty") val bestDifficulty: Long = 0L,
    )

    @Serializable
    private data class RestWorkerDto(
        @SerialName("worker_name") val workerName: String = "",
        val agent: String = "",
        @SerialName("reported_hps") val reportedHps: Long = 0L,
        @SerialName("share_difficulty") val shareDifficulty: Long = 0L,
        @SerialName("best_difficulty") val bestDifficulty: Long = 0L,
        @SerialName("connected_secs") val connectedSecs: Long = 0L,
    )

    @Serializable
    private data class RestMinerLookupDto(
        val found: Boolean = false,
        val account: RestAccountDto = RestAccountDto(),
        @SerialName("active_workers") val activeWorkers: List<RestWorkerDto> = emptyList(),
        @SerialName("estimated_pplns_share_pct") val estimatedPplnsSharePct: Double = 0.0,
        @SerialName("estimated_next_block_grains") val estimatedNextBlockGrains: Long = 0L,
    )

    companion object {
        private const val MAX_LIGHTWEIGHT_WORKERS = 16
        private const val HTTP_TIMEOUT_MS = 4_000L

        private val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(HTTP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(6_000L, TimeUnit.MILLISECONDS)
            .build()
    }
}
