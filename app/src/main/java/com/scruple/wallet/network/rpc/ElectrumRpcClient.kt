package com.scruple.wallet.network.rpc

import com.scruple.wallet.network.dto.AddPeerResultDto
import com.scruple.wallet.network.dto.AddressHistoryEntryDto
import com.scruple.wallet.network.dto.BanInfoDto
import com.scruple.wallet.network.dto.BlockDto
import com.scruple.wallet.network.dto.BlockTemplateDto
import com.scruple.wallet.network.dto.BumpTxResultDto
import com.scruple.wallet.network.dto.ChainInfoDto
import com.scruple.wallet.network.dto.DecodedInputDto
import com.scruple.wallet.network.dto.DecodedOutputDto
import com.scruple.wallet.network.dto.DoubleSpendProofDto
import com.scruple.wallet.network.dto.GetHeadersResultDto
import com.scruple.wallet.network.dto.HeaderInfoDto
import com.scruple.wallet.network.dto.HistoryInputDto
import com.scruple.wallet.network.dto.HistoryOutputDto
import com.scruple.wallet.network.dto.MempoolEntryDto
import com.scruple.wallet.network.dto.MempoolSummaryDto
import com.scruple.wallet.network.dto.MineResultDto
import com.scruple.wallet.network.dto.OutPointDto
import com.scruple.wallet.network.dto.OutputDto
import com.scruple.wallet.network.dto.PeerInfoDto
import com.scruple.wallet.network.dto.RpcException
import com.scruple.wallet.network.dto.SpendableUtxoDto
import com.scruple.wallet.network.dto.SubmitBlockResultDto
import com.scruple.wallet.network.dto.SubmitTxResultDto
import com.scruple.wallet.network.dto.TxDetailDto
import com.scruple.wallet.network.dto.UtxoDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.ceil

/**
 * Production JSON-RPC 2.0 HTTP client for `scruple-electrum` (`https://electrum.scruple.money`),
 * implementing [ScrupleRpcApi] so [com.scruple.wallet.data.repository.WalletRepository] and
 * [com.scruple.wallet.network.node.NodeManager] can use Electrum either as a standalone light-mode
 * backend or as an automatic fast-sync fallback while the embedded on-phone full node catches up.
 *
 * Batches address queries up to `max_batch_size` (default 100) per HTTP `POST /` round-trip so
 * syncing 40–100+ HD addresses completes in a single fast request.
 */
class ElectrumRpcClient(
    override val config: RpcEndpointConfig,
    baseHttpClient: OkHttpClient = DEFAULT_HTTP_CLIENT,
    private val json: Json = DEFAULT_JSON,
) : ScrupleRpcApi {

    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(config.writeTimeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(config.callTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    private val nextRequestId = AtomicLong(1L)

    @Volatile
    private var cachedFeatures: ElectrumFeaturesDto? = null

    @Volatile
    private var lastKnownTipHeight: Long = 0L

    private val healthUrl = config.parsedUrl.newBuilder()
        .encodedPath(buildHealthPath(config.parsedUrl.encodedPath))
        .query(null)
        .fragment(null)
        .build()

    // -----------------------------------------------------------------------
    // 1. info
    // -----------------------------------------------------------------------

    override suspend fun getInfo(): Result<ChainInfoDto> {
        val health = fetchHealth().getOrElse { return Result.failure(it) }
        lastKnownTipHeight = health.height

        val existingFeatures = cachedFeatures
        val batchCalls = ArrayList<Pair<String, JsonArray>>(3)
        val featuresIdx = if (existingFeatures == null) {
            batchCalls.add("server.features" to buildJsonArray {})
            batchCalls.lastIndex
        } else {
            -1
        }
        val headerIdx = if (health.height >= 0L) {
            batchCalls.add("blockchain.block.header" to buildJsonArray { add(JsonPrimitive(health.height)) })
            batchCalls.lastIndex
        } else {
            -1
        }
        batchCalls.add("blockchain.dsproof.list" to buildJsonArray {})
        val dsIdx = batchCalls.lastIndex

        val batchResults = callBatch(batchCalls).getOrElse { return Result.failure(it) }

        val features = if (featuresIdx >= 0) {
            decodeOrNull(batchResults[featuresIdx], ElectrumFeaturesDto.serializer())
                ?.also { cachedFeatures = it }
        } else {
            existingFeatures
        }
        val tipHeader = if (headerIdx >= 0) {
            decodeOrNull(batchResults[headerIdx], ElectrumHeaderSummaryDto.serializer())
        } else {
            null
        }
        val dsProofs = decodeOrNull(batchResults[dsIdx], ListSerializer(ElectrumDsProofDto.serializer()))
            .orEmpty()

        val effectiveNetwork = health.network.ifBlank { features?.network.orEmpty() }
        return Result.success(
            ChainInfoDto(
                height = health.height,
                headerHeight = maxOf(health.nodeHeight, health.height),
                tipHash = health.tipHash.ifBlank { tipHeader?.hash.orEmpty() },
                genesisHash = features?.genesisHash.orEmpty(),
                mempoolLen = health.mempoolTxs,
                mempoolBytes = 0L,
                utxoCount = 0,
                prunedBelowHeight = 0L,
                nextTargetBits = tipHeader?.targetBitsHex ?: "0x00000000",
                peers = emptyList(),
                connectedPeers = 1,
                banCount = 0,
                network = effectiveNetwork,
                coinbaseMaturity = features?.coinbaseMaturity ?: 0L,
                blockReward = features?.blockReward ?: 0L,
                dustFloor = features?.dustFloor ?: 0L,
                txindex = true,
                clockSkewWarnings = 0L,
                dsproofCount = dsProofs.size,
            ),
        )
    }

    // -----------------------------------------------------------------------
    // 2. seen_addresses (batched `blockchain.address.get_history` with limit=1)
    // -----------------------------------------------------------------------

    override suspend fun getSeenAddresses(addrHashes: List<String>): Result<List<String>> {
        if (addrHashes.isEmpty()) return Result.success(emptyList())
        val uniqueInput = addrHashes.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val batchSize = maxBatchSize()
        val seen = LinkedHashSet<String>()

        for (chunk in uniqueInput.chunked(batchSize)) {
            val calls = chunk.map { addr ->
                "blockchain.address.get_history" to buildJsonArray {
                    add(JsonPrimitive(addr))
                    add(JsonPrimitive(0))
                    add(JsonPrimitive(1))
                }
            }
            val responses = callBatch(calls).getOrElse { return Result.failure(it) }
            for (i in chunk.indices) {
                val res = responses[i].getOrElse { return Result.failure(it) }
                val history = decodeElement("blockchain.address.get_history", res, ElectrumAddressHistoryDto.serializer())
                    .getOrElse { return Result.failure(it) }
                if (history.total > 0 || history.items.isNotEmpty()) {
                    seen.add(chunk[i])
                }
            }
        }
        return Result.success(seen.toList())
    }

    // -----------------------------------------------------------------------
    // 3. utxos (batched `blockchain.address.listunspent`)
    // -----------------------------------------------------------------------

    override suspend fun getUtxos(addrHashes: List<String>): Result<List<SpendableUtxoDto>> {
        if (addrHashes.isEmpty()) return Result.success(emptyList())
        val uniqueInput = addrHashes.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val batchSize = maxBatchSize()
        val merged = LinkedHashMap<OutPointDto, SpendableUtxoDto>()

        for (chunk in uniqueInput.chunked(batchSize)) {
            val calls = chunk.map { addr ->
                "blockchain.address.listunspent" to buildJsonArray { add(JsonPrimitive(addr)) }
            }
            val responses = callBatch(calls).getOrElse { return Result.failure(it) }
            for (i in chunk.indices) {
                val addrHex = chunk[i]
                val addrBytes = decodeHex32(addrHex)
                    ?: return Result.failure(
                        RpcException.SerializationError("Invalid 32-byte addr_hash '$addrHex'"),
                    )
                val res = responses[i].getOrElse { return Result.failure(it) }
                val items = decodeElement(
                    "blockchain.address.listunspent",
                    res,
                    ListSerializer(ElectrumUtxoItemDto.serializer()),
                ).getOrElse { return Result.failure(it) }

                for (item in items) {
                    val txidBytes = decodeHex32(item.txHash)
                        ?: return Result.failure(
                            RpcException.SerializationError("Invalid 32-byte tx_hash '${item.txHash}'"),
                        )
                    val outpoint = OutPointDto(
                        height = item.height,
                        txIndex = item.txIndex,
                        outIndex = item.outIndex,
                    )
                    merged[outpoint] = SpendableUtxoDto(
                        outpoint = outpoint,
                        utxo = UtxoDto(
                            txid = txidBytes,
                            output = OutputDto(
                                addrVersion = item.addrVersion,
                                addrHash = addrBytes,
                                amount = item.value,
                            ),
                            isCoinbase = item.isCoinbase,
                        ),
                        mature = item.mature,
                    )
                }
            }
        }

        val sorted = merged.values.sortedWith(
            compareBy<SpendableUtxoDto>(
                { it.outpoint.height },
                { it.outpoint.txIndex },
                { it.outpoint.outIndex },
            ),
        )
        return Result.success(sorted)
    }

    // -----------------------------------------------------------------------
    // 4. address_history (batched `get_history` + batched verbose `transaction.get`)
    // -----------------------------------------------------------------------

    override suspend fun getAddressHistory(
        addrHashes: List<String>,
        includeMempool: Boolean,
        limit: Int,
        offset: Int,
    ): Result<List<AddressHistoryEntryDto>> {
        if (addrHashes.isEmpty()) return Result.success(emptyList())
        val uniqueInput = addrHashes.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        val walletSet = uniqueInput.toHashSet()
        val clampedLimit = limit.coerceIn(1, MAX_HISTORY_LIMIT)
        val safeOffset = offset.coerceAtLeast(0)
        val fetchWindow = (safeOffset + clampedLimit).coerceIn(1, MAX_HISTORY_LIMIT)
        val batchSize = maxBatchSize()

        // Step 1: Collect unique tx references across all wallet addresses in batched requests.
        val refsByTxid = LinkedHashMap<String, ElectrumHistoryItemDto>()
        for (chunk in uniqueInput.chunked(batchSize)) {
            val calls = chunk.map { addr ->
                "blockchain.address.get_history" to buildJsonArray {
                    add(JsonPrimitive(addr))
                    add(JsonPrimitive(0))
                    add(JsonPrimitive(fetchWindow))
                }
            }
            val responses = callBatch(calls).getOrElse { return Result.failure(it) }
            for (resp in responses) {
                val elem = resp.getOrElse { return Result.failure(it) }
                val history = decodeElement("blockchain.address.get_history", elem, ElectrumAddressHistoryDto.serializer())
                    .getOrElse { return Result.failure(it) }
                for (item in history.items) {
                    if (!includeMempool && item.height < 0L) continue
                    val key = item.txHash.trim().lowercase()
                    if (key.isEmpty()) continue
                    refsByTxid.putIfAbsent(key, item)
                }
            }
        }

        if (refsByTxid.isEmpty()) return Result.success(emptyList())

        // Step 2: Order mempool-first, then confirmed newest-first (matching scruple/src/rpc.rs).
        val orderedPage = refsByTxid.values.sortedWith(
            compareBy<ElectrumHistoryItemDto>(
                { it.height >= 0L },
                { if (it.height < 0L) 0L else -it.height },
                { if (it.height < 0L) 0 else -(it.txIndex ?: 0) },
                { it.txHash.lowercase() },
            ),
        ).drop(safeOffset).take(clampedLimit)

        if (orderedPage.isEmpty()) return Result.success(emptyList())

        // Step 3: Batch-fetch verbose transaction details only for the requested page.
        val entries = ArrayList<AddressHistoryEntryDto>(orderedPage.size)
        for (chunk in orderedPage.chunked(batchSize)) {
            val calls = chunk.map { ref ->
                "blockchain.transaction.get" to buildJsonArray {
                    add(JsonPrimitive(ref.txHash.trim().lowercase()))
                    add(JsonPrimitive(true))
                }
            }
            val responses = callBatch(calls).getOrElse { return Result.failure(it) }
            for (i in chunk.indices) {
                val ref = chunk[i]
                val elem = responses[i].getOrNull() ?: continue
                val tx = decodeElement("blockchain.transaction.get", elem, ElectrumTxVerboseDto.serializer())
                    .getOrNull() ?: continue
                entries.add(buildHistoryEntry(tx, ref, walletSet))
            }
        }

        return Result.success(entries)
    }

    // -----------------------------------------------------------------------
    // 5. mempool (synthesized from `estimatefee` + `mempool.get_fee_histogram`)
    // -----------------------------------------------------------------------

    override suspend fun getMempool(): Result<MempoolSummaryDto> {
        val calls = listOf(
            "blockchain.estimatefee" to buildJsonArray { add(JsonPrimitive(1)) },
            "blockchain.estimatefee" to buildJsonArray { add(JsonPrimitive(3)) },
            "mempool.get_fee_histogram" to buildJsonArray {},
        )
        val responses = callBatch(calls).getOrElse { return Result.failure(it) }
        val priorityEst = responses[0].getOrNull()?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(1.0)
        val normalEst = responses[1].getOrNull()?.jsonPrimitive?.doubleOrNull?.coerceAtLeast(1.0)
        val histogramElem = responses[2].getOrNull()

        var totalBytes = 0L
        val syntheticTxs = ArrayList<MempoolEntryDto>()
        if (histogramElem is JsonArray) {
            for ((idx, bin) in histogramElem.withIndex()) {
                val pair = runCatching { bin.jsonArray }.getOrNull() ?: continue
                if (pair.size < 2) continue
                val rate = pair[0].jsonPrimitive.doubleOrNull?.takeIf { it.isFinite() && it > 0.0 } ?: continue
                val binBytes = pair[1].jsonPrimitive.longOrNull?.coerceAtLeast(1L) ?: continue
                totalBytes += binBytes
                syntheticTxs.add(
                    MempoolEntryDto(
                        txid = "electrum_bin_$idx",
                        fee = ceil(rate * binBytes).toLong().coerceAtLeast(1L),
                        bytes = binBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        feePerByte = rate,
                        inputs = 1,
                        outputs = 1,
                    ),
                )
            }
        }

        if (syntheticTxs.isEmpty() && (normalEst != null || priorityEst != null)) {
            val normalRate = normalEst ?: 2.0
            val priorityRate = maxOf(priorityEst ?: 5.0, normalRate + 1.0)
            if (normalRate > 1.0 || priorityRate > 2.0) {
                syntheticTxs.add(
                    MempoolEntryDto(
                        txid = "electrum_est_normal",
                        fee = ceil(normalRate * 350.0).toLong(),
                        bytes = 350,
                        feePerByte = normalRate,
                        inputs = 1,
                        outputs = 2,
                    ),
                )
                syntheticTxs.add(
                    MempoolEntryDto(
                        txid = "electrum_est_priority",
                        fee = ceil(priorityRate * 350.0).toLong(),
                        bytes = 350,
                        feePerByte = priorityRate,
                        inputs = 1,
                        outputs = 2,
                    ),
                )
            }
        }

        return Result.success(
            MempoolSummaryDto(
                count = syntheticTxs.size,
                bytes = totalBytes,
                txs = syntheticTxs,
            ),
        )
    }

    // -----------------------------------------------------------------------
    // 6. get_tx
    // -----------------------------------------------------------------------

    override suspend fun getTx(txid: String): Result<TxDetailDto> {
        val params = buildJsonArray {
            add(JsonPrimitive(txid.trim().lowercase()))
            add(JsonPrimitive(true))
        }
        val elem = callSingle("blockchain.transaction.get", params).getOrElse { return Result.failure(it) }
        val dto = decodeElement("blockchain.transaction.get", elem, ElectrumTxVerboseDto.serializer())
            .getOrElse { return Result.failure(it) }
        return Result.success(dto.toCoreTxDetail())
    }

    // -----------------------------------------------------------------------
    // 7. get_headers
    // -----------------------------------------------------------------------

    override suspend fun getHeaders(fromHeight: Long?, count: Int): Result<GetHeadersResultDto> {
        val clampedCount = count.coerceIn(1, MAX_HEADERS_COUNT)
        val tipHeight = if (fromHeight == null || lastKnownTipHeight <= 0L) {
            fetchHealth().map { it.height }.getOrDefault(lastKnownTipHeight)
        } else {
            lastKnownTipHeight
        }
        lastKnownTipHeight = tipHeight

        val startHeight = fromHeight?.coerceAtLeast(0L)
            ?: (tipHeight - clampedCount + 1L).coerceAtLeast(0L)

        val params = buildJsonArray {
            add(JsonPrimitive(startHeight))
            add(JsonPrimitive(clampedCount))
        }
        val elem = callSingle("blockchain.block.headers", params).getOrElse { return Result.failure(it) }
        val dto = decodeElement("blockchain.block.headers", elem, ElectrumHeadersChunkDto.serializer())
            .getOrElse { return Result.failure(it) }

        val mapped = dto.headers.map { h ->
            HeaderInfoDto(
                height = h.height,
                hash = h.hash,
                prevHash = h.prevHash,
                merkleRoot = h.merkleRoot,
                timestamp = h.timestamp,
                targetBits = h.targetBitsHex,
                nonce = h.nonce,
                work = "0",
                txCount = 0,
                bytes = h.hex.length / 2,
            )
        }
        return Result.success(
            GetHeadersResultDto(
                tipHeight = maxOf(tipHeight, mapped.maxOfOrNull { it.height } ?: 0L),
                headers = mapped,
            ),
        )
    }

    // -----------------------------------------------------------------------
    // 11 & 12. submit_tx & bump_tx
    // -----------------------------------------------------------------------

    override suspend fun submitTx(txHex: String, fastFluff: Boolean): Result<SubmitTxResultDto> {
        val params = buildJsonArray {
            add(JsonPrimitive(txHex.trim()))
            add(JsonPrimitive(fastFluff))
        }
        val elem = callSingle("blockchain.transaction.broadcast", params).getOrElse { return Result.failure(it) }
        return decodeElement("blockchain.transaction.broadcast", elem, SubmitTxResultDto.serializer())
    }

    override suspend fun bumpTx(bumpHex: String): Result<BumpTxResultDto> {
        val params = buildJsonArray { add(JsonPrimitive(bumpHex.trim())) }
        val elem = callSingle("blockchain.transaction.bump", params).getOrElse { return Result.failure(it) }
        return decodeElement("blockchain.transaction.bump", elem, BumpTxResultDto.serializer())
    }

    // -----------------------------------------------------------------------
    // 13. dsproofs
    // -----------------------------------------------------------------------

    override suspend fun getDsProofs(): Result<List<DoubleSpendProofDto>> {
        val elem = callSingle("blockchain.dsproof.list", buildJsonArray {})
            .getOrElse { return Result.failure(it) }
        val list = decodeElement("blockchain.dsproof.list", elem, ListSerializer(ElectrumDsProofDto.serializer()))
            .getOrElse { return Result.failure(it) }
        return Result.success(
            list.map {
                DoubleSpendProofDto(
                    outpoint = it.outpoint,
                    originalTxid = it.originalTxid,
                    conflictingTxid = it.conflictingTxid,
                )
            },
        )
    }

    // -----------------------------------------------------------------------
    // Node-only methods (unsupported on Electrum servers)
    // -----------------------------------------------------------------------

    override suspend fun getBlockByHeight(height: Long, verbose: Boolean): Result<BlockDto> =
        unsupported("get_block")

    override suspend fun getBlockByHash(hash: String, verbose: Boolean): Result<BlockDto> =
        unsupported("get_block")

    override suspend fun getBlockTemplate(address: String): Result<BlockTemplateDto> =
        unsupported("get_block_template")

    override suspend fun submitBlock(blockHex: String): Result<SubmitBlockResultDto> =
        unsupported("submit_block")

    override suspend fun mine(address: String, blocks: Int, threads: Int, fullMem: Boolean): Result<MineResultDto> =
        unsupported("mine")

    override suspend fun addPeer(peer: String): Result<AddPeerResultDto> =
        unsupported("add_peer")

    override suspend fun getPeers(): Result<List<PeerInfoDto>> =
        unsupported("peers")

    override suspend fun getBanList(): Result<List<BanInfoDto>> =
        unsupported("ban_list")

    override suspend fun unbanPeer(ip: String): Result<Unit> =
        unsupported("unban_peer")

    private fun <T> unsupported(method: String): Result<T> = Result.failure(
        RpcException.UnsupportedMethod(
            method = method,
            message = "Electrum server does not support full-node method '$method'",
        ),
    )

    // -----------------------------------------------------------------------
    // JSON-RPC 2.0 Transport (HTTP GET /health + Single & Batched POST /)
    // -----------------------------------------------------------------------

    private fun maxBatchSize(): Int =
        (cachedFeatures?.maxBatchSize ?: DEFAULT_MAX_BATCH_SIZE).coerceIn(1, DEFAULT_MAX_BATCH_SIZE)

    private suspend fun fetchHealth(): Result<ElectrumHealthDto> {
        val request = Request.Builder()
            .url(healthUrl)
            .get()
            .header("Accept", "application/json")
            .build()
        val bodyStr = executeHttp("health", request).getOrElse { return Result.failure(it) }
        return try {
            Result.success(json.decodeFromString(ElectrumHealthDto.serializer(), bodyStr))
        } catch (e: Exception) {
            Result.failure(
                RpcException.SerializationError("Failed to decode Electrum /health response: ${e.message}", e),
            )
        }
    }

    private suspend fun callSingle(method: String, params: JsonArray): Result<JsonElement> {
        val id = nextRequestId.getAndIncrement()
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString().toByteArray(Charsets.UTF_8)

        val request = Request.Builder()
            .url(config.parsedUrl)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()

        val bodyStr = executeHttp(method, request).getOrElse { return Result.failure(it) }
        val envelope = try {
            json.decodeFromString(JsonRpc2Response.serializer(), bodyStr)
        } catch (e: Exception) {
            return Result.failure(
                RpcException.SerializationError("Failed to decode Electrum '$method' response: ${e.message}", e),
            )
        }
        return unwrapEnvelope(method, envelope)
    }

    private suspend fun callBatch(
        calls: List<Pair<String, JsonArray>>,
    ): Result<List<Result<JsonElement>>> {
        if (calls.isEmpty()) return Result.success(emptyList())
        if (calls.size == 1) {
            val (m, p) = calls[0]
            return Result.success(listOf(callSingle(m, p)))
        }

        val ids = LongArray(calls.size) { nextRequestId.getAndIncrement() }
        val payload = buildJsonArray {
            for (i in calls.indices) {
                val (method, params) = calls[i]
                add(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", ids[i])
                        put("method", method)
                        put("params", params)
                    },
                )
            }
        }.toString().toByteArray(Charsets.UTF_8)

        val request = Request.Builder()
            .url(config.parsedUrl)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()

        val label = calls.first().first
        val bodyStr = executeHttp("batch($label x${calls.size})", request)
            .getOrElse { return Result.failure(it) }

        val envelopes = try {
            json.decodeFromString(ListSerializer(JsonRpc2Response.serializer()), bodyStr)
        } catch (e: Exception) {
            // Some servers return a single JSON-RPC error object if the whole batch was rejected.
            val singleErr = runCatching {
                json.decodeFromString(JsonRpc2Response.serializer(), bodyStr)
            }.getOrNull()?.error
            if (singleErr != null) {
                return Result.failure(RpcException.MethodError(label, singleErr.message))
            }
            return Result.failure(
                RpcException.SerializationError("Failed to decode Electrum batch response: ${e.message}", e),
            )
        }

        val byId = HashMap<Long, JsonRpc2Response>(envelopes.size * 2)
        for (env in envelopes) {
            env.id?.longOrNull?.let { byId[it] = env }
        }

        val ordered = ArrayList<Result<JsonElement>>(calls.size)
        for (i in calls.indices) {
            val method = calls[i].first
            val env = byId[ids[i]]
            if (env == null) {
                ordered.add(
                    Result.failure(
                        RpcException.SerializationError("Electrum batch missing response for id=${ids[i]} ($method)"),
                    ),
                )
            } else {
                ordered.add(unwrapEnvelope(method, env))
            }
        }
        return Result.success(ordered)
    }

    private fun unwrapEnvelope(method: String, env: JsonRpc2Response): Result<JsonElement> {
        if (env.error != null) {
            return if (env.error.code == -32601) {
                Result.failure(RpcException.UnsupportedMethod(method, env.error.message))
            } else {
                Result.failure(RpcException.MethodError(method, "${env.error.message} (code ${env.error.code})"))
            }
        }
        return Result.success(env.result ?: JsonNull)
    }

    private fun <T> decodeElement(
        method: String,
        element: JsonElement,
        serializer: KSerializer<T>,
    ): Result<T> = try {
        Result.success(json.decodeFromJsonElement(serializer, element))
    } catch (e: Exception) {
        Result.failure(
            RpcException.SerializationError("Failed to decode Electrum '$method' result: ${e.message}", e),
        )
    }

    private fun <T> decodeOrNull(result: Result<JsonElement>, serializer: KSerializer<T>): T? {
        val elem = result.getOrNull() ?: return null
        return runCatching { json.decodeFromJsonElement(serializer, elem) }.getOrNull()
    }

    private suspend fun executeHttp(label: String, request: Request): Result<String> {
        val call = httpClient.newCall(request)
        return try {
            val response = call.awaitResponse()
            response.use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.code == 401) {
                    return Result.failure(RpcException.Unauthorized())
                }
                if (!resp.isSuccessful) {
                    val errMsg = runCatching {
                        json.decodeFromString(JsonRpc2Response.serializer(), body).error?.message
                    }.getOrNull()
                    return Result.failure(RpcException.HttpError(resp.code, errMsg))
                }
                Result.success(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.failure(
                RpcException.NetworkError("Electrum request '$label' failed: ${e.message ?: "I/O error"}", e),
            )
        } catch (e: Exception) {
            Result.failure(
                RpcException.NetworkError("Electrum request '$label' failed: ${e.message ?: "unexpected error"}", e),
            )
        }
    }

    private fun buildHistoryEntry(
        tx: ElectrumTxVerboseDto,
        ref: ElectrumHistoryItemDto,
        walletSet: Set<String>,
    ): AddressHistoryEntryDto {
        val walletOutputs = ArrayList<HistoryOutputDto>()
        val externalOutputs = ArrayList<HistoryOutputDto>()
        var walletOutSum = 0L
        var externalOutSum = 0L

        for (out in tx.outputs) {
            val lower = out.addrHash.lowercase()
            val mapped = HistoryOutputDto(
                outIndex = out.index,
                addrHash = lower,
                amount = out.amount,
            )
            if (lower in walletSet) {
                walletOutputs.add(mapped)
                walletOutSum += out.amount
            } else {
                externalOutputs.add(mapped)
                externalOutSum += out.amount
            }
        }

        val walletInputs = ArrayList<HistoryInputDto>()
        for (inp in tx.inputs) {
            val lower = inp.addrHash?.lowercase() ?: continue
            if (lower in walletSet) {
                walletInputs.add(
                    HistoryInputDto(
                        outpoint = OutPointDto(
                            height = inp.height,
                            txIndex = inp.txIndex,
                            outIndex = inp.outIndex,
                        ),
                        addrHash = lower,
                        amount = inp.amount ?: 0L,
                    ),
                )
            }
        }

        val (direction, amount) = when {
            tx.isCoinbase -> "coinbase" to walletOutSum
            walletInputs.isEmpty() -> "receive" to walletOutSum
            externalOutputs.isEmpty() -> "self" to walletOutSum
            else -> "send" to externalOutSum
        }

        val isConfirmed = tx.status.equals("confirmed", ignoreCase = true) &&
            (tx.blockHeight ?: ref.height) >= 0L
        val resolvedHeight = if (isConfirmed) {
            tx.blockHeight ?: ref.height.takeIf { it >= 0L }
        } else {
            null
        }

        return AddressHistoryEntryDto(
            txid = tx.txid.lowercase(),
            direction = direction,
            amount = amount,
            fee = tx.fee ?: ref.fee ?: 0L,
            blockHeight = resolvedHeight,
            timestamp = tx.timestamp ?: ref.timestamp,
            confirmations = if (isConfirmed) tx.confirmations.coerceAtLeast(1L) else 0L,
            coinbase = tx.isCoinbase,
            walletOutputs = walletOutputs,
            walletInputs = walletInputs,
            externalOutputs = externalOutputs,
            rawHex = tx.hex,
        )
    }

    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(e))
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (cont.isActive) {
                            cont.resume(response)
                        } else {
                            response.close()
                        }
                    }
                },
            )
        }

    // -----------------------------------------------------------------------
    // Electrum Wire DTOs
    // -----------------------------------------------------------------------

    @Serializable
    private data class JsonRpc2Error(
        val code: Int,
        val message: String,
    )

    @Serializable
    private data class JsonRpc2Response(
        val jsonrpc: String = "2.0",
        val id: JsonPrimitive? = null,
        val result: JsonElement? = null,
        val error: JsonRpc2Error? = null,
    )

    @Serializable
    private data class ElectrumHealthDto(
        val status: String = "",
        val network: String = "",
        val height: Long = 0L,
        @SerialName("node_height")
        val nodeHeight: Long = 0L,
        val synced: Boolean = false,
        @SerialName("tip_hash")
        val tipHash: String = "",
        @SerialName("mempool_txs")
        val mempoolTxs: Int = 0,
    )

    @Serializable
    private data class ElectrumFeaturesDto(
        @SerialName("server_version")
        val serverVersion: String = "",
        val network: String = "",
        @SerialName("genesis_hash")
        val genesisHash: String = "",
        @SerialName("coinbase_maturity")
        val coinbaseMaturity: Long = 0L,
        @SerialName("block_reward")
        val blockReward: Long = 0L,
        @SerialName("dust_floor")
        val dustFloor: Long = 0L,
        @SerialName("max_batch_size")
        val maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
    )

    @Serializable
    private data class ElectrumHeaderSummaryDto(
        val height: Long,
        val hash: String,
        @SerialName("prev_hash")
        val prevHash: String,
        @SerialName("merkle_root")
        val merkleRoot: String,
        val timestamp: Long,
        @SerialName("target_bits_hex")
        val targetBitsHex: String = "0x00000000",
        val nonce: ULong = 0UL,
        val hex: String = "",
    )

    @Serializable
    private data class ElectrumHeadersChunkDto(
        val count: Int = 0,
        val max: Int = MAX_HEADERS_COUNT,
        val hex: String = "",
        val headers: List<ElectrumHeaderSummaryDto> = emptyList(),
    )

    @Serializable
    private data class ElectrumUtxoItemDto(
        @SerialName("tx_hash")
        val txHash: String,
        val height: Long,
        @SerialName("tx_index")
        val txIndex: Int,
        @SerialName("out_index")
        val outIndex: Int,
        val value: Long,
        @SerialName("addr_version")
        val addrVersion: Int = 1,
        @SerialName("is_coinbase")
        val isCoinbase: Boolean = false,
        val mature: Boolean = true,
    )

    @Serializable
    private data class ElectrumHistoryItemDto(
        @SerialName("tx_hash")
        val txHash: String,
        val height: Long,
        @SerialName("tx_index")
        val txIndex: Int? = null,
        val timestamp: Long? = null,
        val fee: Long? = null,
        @SerialName("net_delta")
        val netDelta: Long = 0L,
        @SerialName("is_coinbase")
        val isCoinbase: Boolean = false,
    )

    @Serializable
    private data class ElectrumAddressHistoryDto(
        val items: List<ElectrumHistoryItemDto> = emptyList(),
        val total: Int = 0,
        val offset: Int = 0,
        val limit: Int = 100,
        @SerialName("has_more")
        val hasMore: Boolean = false,
    )

    @Serializable
    private data class ElectrumTxVerboseDto(
        val txid: String,
        val wtxid: String = "",
        val status: String = "confirmed",
        val confirmations: Long = 0L,
        @SerialName("block_height")
        val blockHeight: Long? = null,
        @SerialName("block_hash")
        val blockHash: String? = null,
        @SerialName("tx_index")
        val txIndex: Int? = null,
        val timestamp: Long? = null,
        @SerialName("is_coinbase")
        val isCoinbase: Boolean = false,
        val bytes: Int = 0,
        val fee: Long? = null,
        @SerialName("fee_per_byte")
        val feePerByte: Double? = null,
        @SerialName("double_spend_detected")
        val doubleSpendDetected: Boolean = false,
        val inputs: List<DecodedInputDto> = emptyList(),
        val outputs: List<DecodedOutputDto> = emptyList(),
        val hex: String = "",
    ) {
        fun toCoreTxDetail(): TxDetailDto = TxDetailDto(
            txid = txid,
            wtxid = wtxid,
            status = status,
            confirmations = confirmations,
            blockHeight = blockHeight,
            blockHash = blockHash,
            txIndex = txIndex,
            timestamp = timestamp,
            isCoinbase = isCoinbase,
            bytes = bytes,
            fee = fee,
            feePerByte = feePerByte,
            doubleSpendDetected = doubleSpendDetected,
            inputs = inputs,
            outputs = outputs,
            rawHex = hex,
        )
    }

    @Serializable
    private data class ElectrumDsProofDto(
        val outpoint: String,
        @SerialName("original_txid")
        val originalTxid: String,
        @SerialName("conflicting_txid")
        val conflictingTxid: String,
    )

    companion object {
        const val DEFAULT_MAINNET_ELECTRUM_URL: String = "https://electrum.scruple.money"
        const val DEFAULT_MAX_BATCH_SIZE: Int = 100
        const val MAX_HISTORY_LIMIT: Int = 1_000
        const val MAX_HEADERS_COUNT: Int = 2_000

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val DEFAULT_HTTP_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .retryOnConnectionFailure(true)
                .build()
        }

        private val DEFAULT_JSON: Json = Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

        private fun buildHealthPath(basePath: String): String {
            val trimmed = basePath.trimEnd('/')
            return if (trimmed.isEmpty()) "/health" else "$trimmed/health"
        }

        private fun decodeHex32(hex: String): ByteArray? {
            val clean = hex.trim()
            if (clean.length != 64) return null
            val out = ByteArray(32)
            for (i in 0 until 32) {
                val hi = Character.digit(clean[i * 2], 16)
                val lo = Character.digit(clean[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }
    }
}
