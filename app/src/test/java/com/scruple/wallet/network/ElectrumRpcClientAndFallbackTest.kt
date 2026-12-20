package com.scruple.wallet.network

import com.scruple.wallet.network.dto.AddPeerResultDto
import com.scruple.wallet.network.dto.AddressHistoryEntryDto
import com.scruple.wallet.network.dto.BanInfoDto
import com.scruple.wallet.network.dto.BlockDto
import com.scruple.wallet.network.dto.BlockTemplateDto
import com.scruple.wallet.network.dto.BumpTxResultDto
import com.scruple.wallet.network.dto.ChainInfoDto
import com.scruple.wallet.network.dto.DoubleSpendProofDto
import com.scruple.wallet.network.dto.GetHeadersResultDto
import com.scruple.wallet.network.dto.MempoolSummaryDto
import com.scruple.wallet.network.dto.MineResultDto
import com.scruple.wallet.network.dto.PeerInfoDto
import com.scruple.wallet.network.dto.RpcException
import com.scruple.wallet.network.dto.SpendableUtxoDto
import com.scruple.wallet.network.dto.SubmitBlockResultDto
import com.scruple.wallet.network.dto.SubmitTxResultDto
import com.scruple.wallet.network.dto.TxDetailDto
import com.scruple.wallet.network.node.ConnectionStatus
import com.scruple.wallet.network.node.EmbeddedNodeBackend
import com.scruple.wallet.network.node.EmbeddedNodeController
import com.scruple.wallet.network.node.EmbeddedNodeStatus
import com.scruple.wallet.network.node.InMemoryNodeProfileStore
import com.scruple.wallet.network.node.NetworkType
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.node.NodeMode
import com.scruple.wallet.network.node.NodeProfile
import com.scruple.wallet.network.rpc.ElectrumRpcClient
import com.scruple.wallet.network.rpc.RpcEndpointConfig
import com.scruple.wallet.network.rpc.ScrupleRpcApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class ElectrumRpcClientAndFallbackTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun electrumGetInfoFetchesHealthAndCachesFeatures() = runTest {
        val featuresCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/health") {
                    return MockResponse().setBody(
                        """{"status":"ok","network":"mainnet","height":4746,"node_height":4746,"synced":true,"tip_hash":"${"aa".repeat(32)}","mempool_txs":3}""",
                    )
                }
                val batch = Json.parseToJsonElement(request.body.readUtf8()).jsonArray
                val responses = batch.map { item ->
                    val obj = item.jsonObject
                    val id = obj["id"]!!.jsonPrimitive.int
                    val method = obj["method"]!!.jsonPrimitive.content
                    when (method) {
                        "server.features" -> {
                            featuresCalls.incrementAndGet()
                            """{"jsonrpc":"2.0","id":$id,"result":{"server_version":"scruple-electrum/0.1.0","network":"mainnet","genesis_hash":"${"bb".repeat(32)}","coinbase_maturity":24,"block_reward":100000000,"dust_floor":5000,"max_batch_size":100}}"""
                        }
                        "blockchain.block.header" ->
                            """{"jsonrpc":"2.0","id":$id,"result":{"height":4746,"hash":"${"aa".repeat(32)}","prev_hash":"${"cc".repeat(32)}","merkle_root":"${"dd".repeat(32)}","timestamp":1797806307,"target_bits":486593061,"target_bits_hex":"0x1d00d225","nonce":42,"hex":"${"00".repeat(85)}"}}"""
                        "blockchain.dsproof.list" ->
                            """{"jsonrpc":"2.0","id":$id,"result":[]}"""
                        else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"not found"}}"""
                    }
                }
                return MockResponse().setBody("[${responses.joinToString(",")}]")
            }
        }

        val client = ElectrumRpcClient(RpcEndpointConfig(server.url("/").toString()))
        val first = client.getInfo().getOrThrow()
        assertEquals(4746L, first.height)
        assertEquals(4746L, first.headerHeight)
        assertEquals("mainnet", first.network)
        assertEquals(24L, first.coinbaseMaturity)
        assertEquals("0x1d00d225", first.nextTargetBits)
        assertTrue(first.txindex)
        assertEquals(1, featuresCalls.get())

        // Second getInfo reuses cached server.features without re-fetching it.
        val second = client.getInfo().getOrThrow()
        assertEquals(4746L, second.height)
        assertEquals(1, featuresCalls.get())
    }

    @Test
    fun electrumBatchesUtxosAndSeenAddressesAcrossChunks() = runTest {
        val postRequests = AtomicInteger(0)
        val addrA = "11".repeat(32)
        val addrB = "22".repeat(32)
        val txidA = "aa".repeat(32)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                postRequests.incrementAndGet()
                val raw = request.body.readUtf8()
                val elem = Json.parseToJsonElement(raw)
                val items: List<JsonObject> = if (elem is JsonArray) {
                    elem.map { it.jsonObject }
                } else {
                    listOf(elem.jsonObject)
                }
                val replies = items.map { obj ->
                    val id = obj["id"]!!.jsonPrimitive.int
                    val method = obj["method"]!!.jsonPrimitive.content
                    val addr = obj["params"]!!.jsonArray[0].jsonPrimitive.content
                    when (method) {
                        "blockchain.address.listunspent" -> {
                            val res = if (addr == addrA) {
                                """[{"tx_hash":"$txidA","height":100,"tx_index":1,"out_index":0,"value":50000000,"addr_version":1,"is_coinbase":false,"mature":true}]"""
                            } else {
                                "[]"
                            }
                            """{"jsonrpc":"2.0","id":$id,"result":$res}"""
                        }
                        "blockchain.address.get_history" -> {
                            val total = if (addr == addrA || addr == addrB) 1 else 0
                            """{"jsonrpc":"2.0","id":$id,"result":{"items":[],"total":$total,"offset":0,"limit":1,"has_more":false}}"""
                        }
                        else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}"""
                    }
                }
                return if (elem is JsonArray) {
                    MockResponse().setBody("[${replies.joinToString(",")}]")
                } else {
                    MockResponse().setBody(replies.first())
                }
            }
        }

        val client = ElectrumRpcClient(RpcEndpointConfig(server.url("/").toString()))
        // 105 unique addresses should be split into exactly 2 HTTP batch requests (100 + 5).
        val addrs = listOf(addrA, addrB) + (3..105).map { idx ->
            idx.toString(16).padStart(64, '0')
        }

        val utxos = client.getUtxos(addrs).getOrThrow()
        assertEquals(1, utxos.size)
        assertEquals(100L, utxos[0].outpoint.height)
        assertEquals(50_000_000L, utxos[0].utxo.output.amount)
        assertEquals(addrA, utxos[0].utxo.output.addrHashHex)
        assertEquals(txidA, utxos[0].utxo.txidHex)
        assertEquals(2, postRequests.get())

        val seen = client.getSeenAddresses(addrs).getOrThrow()
        assertEquals(listOf(addrA, addrB), seen)
        assertEquals(4, postRequests.get())
    }

    @Test
    fun electrumGetAddressHistoryDeduplicatesSortsAndMapsDirections() = runTest {
        val walletAddr1 = "11".repeat(32)
        val walletAddr2 = "22".repeat(32)
        val extAddr = "99".repeat(32)
        val txConfirmedRecv = "aa".repeat(32)
        val txMempoolSend = "bb".repeat(32)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val batch = Json.parseToJsonElement(request.body.readUtf8()).jsonArray
                val replies = batch.map { item ->
                    val obj = item.jsonObject
                    val id = obj["id"]!!.jsonPrimitive.int
                    val method = obj["method"]!!.jsonPrimitive.content
                    val param0 = obj["params"]!!.jsonArray[0].jsonPrimitive.content
                    when (method) {
                        "blockchain.address.get_history" -> {
                            val itemsJson = if (param0 == walletAddr1) {
                                """[
                                  {"tx_hash":"$txMempoolSend","height":-1,"fee":500,"net_delta":-25000500,"is_coinbase":false},
                                  {"tx_hash":"$txConfirmedRecv","height":500,"tx_index":2,"timestamp":1797800000,"fee":400,"net_delta":100000000,"is_coinbase":false}
                                ]"""
                            } else {
                                """[
                                  {"tx_hash":"$txMempoolSend","height":-1,"fee":500,"net_delta":74999500,"is_coinbase":false}
                                ]"""
                            }
                            """{"jsonrpc":"2.0","id":$id,"result":{"items":$itemsJson,"total":2,"offset":0,"limit":50,"has_more":false}}"""
                        }
                        "blockchain.transaction.get" -> {
                            val txJson = if (param0 == txMempoolSend) {
                                """{
                                  "txid":"$txMempoolSend","wtxid":"$txMempoolSend","status":"mempool","confirmations":0,
                                  "is_coinbase":false,"bytes":340,"fee":500,"fee_per_byte":1.47,"hex":"deadbeef",
                                  "inputs":[{"height":500,"tx_index":2,"out_index":0,"amount":100000000,"addr_version":1,"addr_hash":"$walletAddr1"}],
                                  "outputs":[
                                    {"index":0,"address":"xsl1ext","addr_version":1,"addr_hash":"$extAddr","amount":25000000},
                                    {"index":1,"address":"xsl1chg","addr_version":1,"addr_hash":"$walletAddr2","amount":74999500}
                                  ]
                                }"""
                            } else {
                                """{
                                  "txid":"$txConfirmedRecv","wtxid":"$txConfirmedRecv","status":"confirmed","confirmations":10,
                                  "block_height":500,"tx_index":2,"timestamp":1797800000,"is_coinbase":false,"bytes":340,"fee":400,"hex":"cafe",
                                  "inputs":[{"height":400,"tx_index":0,"out_index":0,"amount":100000400,"addr_version":1,"addr_hash":"$extAddr"}],
                                  "outputs":[{"index":0,"address":"xsl1me","addr_version":1,"addr_hash":"$walletAddr1","amount":100000000}]
                                }"""
                            }
                            """{"jsonrpc":"2.0","id":$id,"result":$txJson}"""
                        }
                        else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}"""
                    }
                }
                return MockResponse().setBody("[${replies.joinToString(",")}]")
            }
        }

        val client = ElectrumRpcClient(RpcEndpointConfig(server.url("/").toString()))
        val entries = client.getAddressHistory(
            addrHashes = listOf(walletAddr1, walletAddr2),
            includeMempool = true,
            limit = 50,
            offset = 0,
        ).getOrThrow()

        assertEquals(2, entries.size)
        // Mempool send comes first, deduplicated across walletAddr1 and walletAddr2.
        assertEquals(txMempoolSend, entries[0].txid)
        assertEquals("send", entries[0].direction)
        assertEquals(25_000_000L, entries[0].amount)
        assertEquals(null, entries[0].blockHeight)
        assertEquals(0L, entries[0].confirmations)
        assertEquals("deadbeef", entries[0].rawHex)

        // Confirmed receive comes second.
        assertEquals(txConfirmedRecv, entries[1].txid)
        assertEquals("receive", entries[1].direction)
        assertEquals(100_000_000L, entries[1].amount)
        assertEquals(500L, entries[1].blockHeight)
        assertEquals(10L, entries[1].confirmations)
    }

    @Test
    fun electrumBroadcastBumpMempoolAndUnsupportedOps() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val raw = request.body.readUtf8()
                val elem = Json.parseToJsonElement(raw)
                if (elem is JsonArray) {
                    val replies = elem.map { item ->
                        val obj = item.jsonObject
                        val id = obj["id"]!!.jsonPrimitive.int
                        when (obj["method"]!!.jsonPrimitive.content) {
                            "blockchain.estimatefee" -> """{"jsonrpc":"2.0","id":$id,"result":3.0}"""
                            "mempool.get_fee_histogram" -> """{"jsonrpc":"2.0","id":$id,"result":[[5.0,1000],[2.0,2000]]}"""
                            else -> """{"jsonrpc":"2.0","id":$id,"result":null}"""
                        }
                    }
                    return MockResponse().setBody("[${replies.joinToString(",")}]")
                }
                val obj = elem.jsonObject
                val id = obj["id"]!!.jsonPrimitive.int
                val method = obj["method"]!!.jsonPrimitive.content
                return when (method) {
                    "blockchain.transaction.broadcast" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":$id,"result":{"txid":"${"ab".repeat(32)}","fee":450,"bytes":340,"fast_fluff":true}}""",
                    )
                    "blockchain.transaction.bump" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":$id,"result":{"txid":"${"cd".repeat(32)}","fee":900,"bytes":340,"replaced_txids":["${"ab".repeat(32)}"]}}""",
                    )
                    else -> MockResponse().setBody("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown"}}""")
                }
            }
        }

        val client = ElectrumRpcClient(RpcEndpointConfig(server.url("/").toString()))
        val submit = client.submitTx("deadbeef", fastFluff = true).getOrThrow()
        assertEquals("ab".repeat(32), submit.txid)
        assertTrue(submit.fastFluff)

        val bump = client.bumpTx("cafebabe").getOrThrow()
        assertEquals("cd".repeat(32), bump.txid)
        assertEquals(listOf("ab".repeat(32)), bump.replacedTxids)

        val mempool = client.getMempool().getOrThrow()
        assertEquals(2, mempool.txs.size)
        assertEquals(3000L, mempool.bytes)

        val mineErr = client.mine("xsl1test").exceptionOrNull()
        assertTrue(mineErr is RpcException.UnsupportedMethod)
    }

    @Test
    fun nodeManagerActivatesElectrumFallbackDuringIbdAndReturnsToLocalWhenSynced() = runTest {
        val localClient = FakeNodeRpcApi(
            baseUrl = "http://127.0.0.1:18332",
            infoProvider = {
                ChainInfoDto(
                    height = localHeight,
                    headerHeight = localHeaderHeight,
                    tipHash = "aa".repeat(32),
                    genesisHash = "bb".repeat(32),
                    mempoolLen = 0,
                    mempoolBytes = 0L,
                    utxoCount = 100,
                    prunedBelowHeight = 0L,
                    nextTargetBits = "0x1d00ffff",
                    connectedPeers = 2,
                    banCount = 0,
                    network = "mainnet",
                    coinbaseMaturity = 24L,
                )
            },
        )
        val electrumClient = FakeNodeRpcApi(
            baseUrl = ElectrumRpcClient.DEFAULT_MAINNET_ELECTRUM_URL,
            infoProvider = {
                ChainInfoDto(
                    height = 4746L,
                    headerHeight = 4746L,
                    tipHash = "ee".repeat(32),
                    genesisHash = "bb".repeat(32),
                    mempoolLen = 2,
                    mempoolBytes = 700L,
                    utxoCount = 0,
                    prunedBelowHeight = 0L,
                    nextTargetBits = "0x1d00d225",
                    connectedPeers = 1,
                    banCount = 0,
                    network = "mainnet",
                    coinbaseMaturity = 24L,
                    txindex = true,
                )
            },
        )

        val tmpDir = createTempDir("scruple-node-fb-test")
        try {
            val fakeBackend = FakeEmbeddedBackend()
            val controller = EmbeddedNodeController(baseDataDir = tmpDir, backend = fakeBackend)
            val embeddedMainnet = NodeProfile.defaultEmbedded(NetworkType.MAINNET)
            val electrumMainnet = NodeProfile.defaultElectrum(NetworkType.MAINNET)
            val store = InMemoryNodeProfileStore(
                initialProfiles = listOf(embeddedMainnet, electrumMainnet),
                initialActiveId = embeddedMainnet.id,
                initialElectrumFallbackEnabled = true,
            )

            val manager = NodeManager(
                store = store,
                clientFactory = { profile ->
                    if (profile.isElectrum) electrumClient else localClient
                },
                embeddedNodeController = controller,
                electrumFallbackClientFactory = { net ->
                    if (net == NetworkType.MAINNET) electrumClient else null
                },
            )

            manager.initialize()

            // Case 1: Embedded node is far behind (even before headers update: height=120, headerHeight=120 vs Electrum 4746).
            localClient.localHeight = 120L
            localClient.localHeaderHeight = 120L
            val laggingState = manager.syncNow().getOrThrow()
            assertTrue(laggingState.electrumFallbackActive)
            assertEquals(ConnectionStatus.SYNCING, laggingState.status)
            assertEquals(4746L, laggingState.electrumChainHeight)
            assertEquals(4746L, laggingState.effectiveWalletHeight)
            assertSame(electrumClient, manager.activeWalletClient.value)
            assertSame(localClient, manager.activeClient.value)

            // During embedded IBD on subsequent poll, local secondary RPCs (mempool/headers/bans) are skipped!
            localClient.resetCallCounts()
            localClient.localHeight = 500L
            localClient.localHeaderHeight = 4746L
            manager.syncNow().getOrThrow()
            assertEquals(0, localClient.mempoolCalls.get())
            assertEquals(0, localClient.headersCalls.get())
            assertEquals(0, localClient.banListCalls.get())
            assertEquals(1, localClient.peersCalls.get())

            // Case 2: Embedded node catches up to tip -> automatically returns to local embedded node.
            localClient.localHeight = 4746L
            localClient.localHeaderHeight = 4746L
            val caughtUpState = manager.syncNow().getOrThrow()
            assertFalse(caughtUpState.electrumFallbackActive)
            assertEquals(ConnectionStatus.CONNECTED, caughtUpState.status)
            assertSame(localClient, manager.activeWalletClient.value)

            // Case 3: Disabling Electrum fallback keeps wallet on local node even when behind.
            localClient.localHeight = 100L
            localClient.localHeaderHeight = 4746L
            manager.setElectrumFallbackEnabled(false)
            val disabledState = manager.syncNow().getOrThrow()
            assertFalse(disabledState.electrumFallbackEnabled)
            assertFalse(disabledState.electrumFallbackActive)
            assertSame(localClient, manager.activeWalletClient.value)

            // Case 4: Switching to NodeMode.ELECTRUM profile stops embedded node and uses Electrum directly.
            manager.setActiveProfile(electrumMainnet.id).getOrThrow()
            assertEquals(EmbeddedNodeStatus.STOPPED, controller.state.value.status)
            val electrumState = manager.syncNow().getOrThrow()
            assertEquals(ConnectionStatus.CONNECTED, electrumState.status)
            assertEquals(4746L, electrumState.height)
            assertSame(electrumClient, manager.activeClient.value)
            assertSame(electrumClient, manager.activeWalletClient.value)
            assertNotNull(electrumState.activeProfile?.takeIf { it.isElectrum })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private class FakeEmbeddedBackend : EmbeddedNodeBackend {
        private var running = false
        private var net: String? = null
        private var port = 0
        private var cookie: String? = null

        override fun isAvailable(): Boolean = true
        override fun startNode(network: String, dataDir: String, rpcPort: Int, p2pPort: Int, pruneBlocks: Int): String {
            running = true
            net = network
            port = rpcPort
            cookie = "deadbeef".repeat(8)
            return cookie!!
        }
        override fun stopNode() { running = false }
        override fun isRunning(): Boolean = running
        override fun getActiveNetwork(): String? = net
        override fun getRpcPort(): Int = port
        override fun getRpcCookie(): String? = cookie
        override fun getLastError(): String? = null
    }

    private class FakeNodeRpcApi(
        baseUrl: String,
        private val infoProvider: FakeNodeRpcApi.() -> ChainInfoDto,
    ) : ScrupleRpcApi {
        var localHeight: Long = 0L
        var localHeaderHeight: Long = 0L
        val mempoolCalls = AtomicInteger(0)
        val peersCalls = AtomicInteger(0)
        val banListCalls = AtomicInteger(0)
        val headersCalls = AtomicInteger(0)

        fun resetCallCounts() {
            mempoolCalls.set(0)
            peersCalls.set(0)
            banListCalls.set(0)
            headersCalls.set(0)
        }

        override val config: RpcEndpointConfig = RpcEndpointConfig(baseUrl)
        override suspend fun getInfo(): Result<ChainInfoDto> = Result.success(infoProvider())
        override suspend fun getSeenAddresses(addrHashes: List<String>): Result<List<String>> = Result.success(emptyList())
        override suspend fun getUtxos(addrHashes: List<String>): Result<List<SpendableUtxoDto>> = Result.success(emptyList())
        override suspend fun getAddressHistory(addrHashes: List<String>, includeMempool: Boolean, limit: Int, offset: Int): Result<List<AddressHistoryEntryDto>> = Result.success(emptyList())
        override suspend fun getMempool(): Result<MempoolSummaryDto> {
            mempoolCalls.incrementAndGet()
            return Result.success(MempoolSummaryDto())
        }
        override suspend fun getTx(txid: String): Result<TxDetailDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getHeaders(fromHeight: Long?, count: Int): Result<GetHeadersResultDto> {
            headersCalls.incrementAndGet()
            return Result.success(GetHeadersResultDto(tipHeight = localHeight, headers = emptyList()))
        }
        override suspend fun getBlockByHeight(height: Long, verbose: Boolean): Result<BlockDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getBlockByHash(hash: String, verbose: Boolean): Result<BlockDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getBlockTemplate(address: String): Result<BlockTemplateDto> = Result.failure(UnsupportedOperationException())
        override suspend fun submitBlock(blockHex: String): Result<SubmitBlockResultDto> = Result.failure(UnsupportedOperationException())
        override suspend fun submitTx(txHex: String, fastFluff: Boolean): Result<SubmitTxResultDto> = Result.failure(UnsupportedOperationException())
        override suspend fun bumpTx(bumpHex: String): Result<BumpTxResultDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getDsProofs(): Result<List<DoubleSpendProofDto>> = Result.success(emptyList())
        override suspend fun mine(address: String, blocks: Int, threads: Int, fullMem: Boolean): Result<MineResultDto> = Result.failure(UnsupportedOperationException())
        override suspend fun addPeer(peer: String): Result<AddPeerResultDto> = Result.failure(UnsupportedOperationException())
        override suspend fun getPeers(): Result<List<PeerInfoDto>> {
            peersCalls.incrementAndGet()
            return Result.success(emptyList())
        }
        override suspend fun getBanList(): Result<List<BanInfoDto>> {
            banListCalls.incrementAndGet()
            return Result.success(emptyList())
        }
        override suspend fun unbanPeer(ip: String): Result<Unit> = Result.success(Unit)
    }

    private fun createTempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir") ?: "/tmp", "$prefix-${System.nanoTime()}").apply { mkdirs() }
}
