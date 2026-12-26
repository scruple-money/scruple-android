package com.scruple.wallet.ecash

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.crypto.Bip39
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.data.repository.EcashRepository
import com.scruple.wallet.ui.coins.CoinsScreen
import com.scruple.wallet.ui.coins.CoinsSegment
import com.scruple.wallet.ui.coins.CoinsUiState
import com.scruple.wallet.ui.coins.EcashActivityItemUi
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.ecash.EcashActions
import com.scruple.wallet.ui.ecash.EcashFederationItemUi
import com.scruple.wallet.ui.ecash.EcashMeltItemUi
import com.scruple.wallet.ui.ecash.EcashMintQuoteItemUi
import com.scruple.wallet.ui.ecash.EcashNoteItemUi
import com.scruple.wallet.ui.ecash.EcashSheetMode
import com.scruple.wallet.ui.ecash.EcashUiState
import com.scruple.wallet.ui.ecash.WalletLayerMode
import com.scruple.wallet.ui.theme.ScrupleTheme
import com.scruple.wallet.ui.wallet.BalanceBreakdownUi
import com.scruple.wallet.ui.wallet.WalletActions
import com.scruple.wallet.ui.wallet.WalletScreen
import com.scruple.wallet.ui.wallet.WalletSummaryUi
import com.scruple.wallet.ui.wallet.WalletUiState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EcashIntegrationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleMnemonic =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art"

    private fun sampleWalletData(): WalletData {
        val entropy = Bip39.toEntropy(sampleMnemonic)
        val seed = Bip39.toSeed(sampleMnemonic, "")
        return WalletData(
            masterSeedHex = HexCodec.encode(seed),
            mnemonicEntropyHex = HexCodec.encode(entropy),
        )
    }

    @Test
    fun repository_runsFullMainnetLifecycle_andAutoConnectsDefaultMint() = runTest {
        val fake = FakeEcashBackend()
        val tmpDir = Files.createTempDirectory("ecash-repo-mainnet-test").toFile()
        try {
            val repo = EcashRepository(ecashBaseDir = tmpDir, backend = fake)
            val wallet = sampleWalletData()

            // Mainnet eCash opens & unlocks directly
            repo.syncWithWalletSession("primary", wallet, null, Network.MAINNET).getOrThrow()
            assertTrue(repo.state.value.isReady)
            assertEquals(Network.MAINNET, repo.state.value.network)
            assertTrue(repo.state.value.usesSharedWalletSeed)
            assertTrue(repo.state.value.snapshot.federations.isEmpty())

            // Transient failure on auto-connect does NOT permanently suppress retry
            fake.failNextJoin = true
            assertTrue(repo.ensureDefaultMintConnected().isFailure)
            assertTrue(repo.state.value.snapshot.federations.isEmpty())

            // Retry auto-connects the default Mainnet mint (https://scruple.grownostr.org)
            assertEquals(true, repo.ensureDefaultMintConnected().getOrThrow())
            assertEquals(listOf(EcashConstants.DEFAULT_MAINNET_MINT_URL), fake.lastJoinedUrls)
            assertEquals(1, repo.state.value.snapshot.federations.size)
            val defaultFed = repo.state.value.snapshot.federations.first()
            assertEquals(EcashConstants.DEFAULT_MAINNET_MINT_HOST, defaultFed.displayName)

            // Subsequent auto-connect calls are no-ops
            assertEquals(false, repo.ensureDefaultMintConnected().getOrThrow())

            // Deposit (mint quote -> poll -> claim)
            val quoteRes = repo.requestMintQuote(defaultFed.federationId, 200_000L).getOrThrow()
            assertEquals("UNPAID", quoteRes.quote.state)
            val polled = repo.pollMintQuote(defaultFed.federationId, quoteRes.quote.quoteId).getOrThrow()
            assertEquals("PAID", polled.quote.state)
            val claimed = repo.claimMint(defaultFed.federationId, quoteRes.quote.quoteId).getOrThrow()
            assertEquals(200_000L, claimed.amountGrains)
            assertEquals(200_000L, repo.state.value.snapshot.totalUnspentGrains)

            // Send bearer token -> tracked in canonical snapshot.sentTokens without duplicating activity.json
            val sent = repo.send(defaultFed.federationId, 50_000L, "coffee").getOrThrow()
            assertTrue(sent.token.startsWith("scashA"))
            assertTrue(sent.sentId.isNotBlank())
            assertEquals(149_999L, repo.state.value.snapshot.totalUnspentGrains)
            assertEquals(50_000L, repo.state.value.snapshot.totalUnclaimedSentGrains)
            assertEquals(1, repo.state.value.snapshot.sentTokens.size)
            assertEquals(sent.sentId, repo.state.value.snapshot.sentTokens[0].id)
            assertEquals("UNCLAIMED", repo.state.value.snapshot.sentTokens[0].state)
            assertEquals("coffee", repo.state.value.snapshot.sentTokens[0].memo)
            assertTrue(repo.state.value.activityHistory.isEmpty())

            // Receive with mandatory swap-on-receipt -> recorded in activityHistory
            val recv = repo.receive("scruple://ecash/${sent.token}").getOrThrow()
            assertEquals(49_999L, recv.amountGrains)
            assertEquals(1, repo.state.value.activityHistory.size)
            assertEquals("RECEIVED", repo.state.value.activityHistory[0].kind)
            assertEquals(49_999L, repo.state.value.activityHistory[0].amountGrains)

            // Re-opening persists activity.json cleanly alongside sent_tokens
            repo.close()
            repo.syncWithWalletSession("primary", wallet, null, Network.MAINNET).getOrThrow()
            assertEquals(1, repo.state.value.activityHistory.size)
            assertEquals("RECEIVED", repo.state.value.activityHistory[0].kind)
            assertEquals(1, repo.state.value.snapshot.sentTokens.size)

            // Melt client-side validations on Mainnet: reject Testnet address & dust, accept Mainnet address
            val testnetAddr = AddressCodec.formatBech32m(
                Network.TESTNET,
                ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                ByteArray(32) { 0x11 },
            )
            assertTrue(repo.melt(defaultFed.federationId, testnetAddr, 50_000L).isFailure)

            val mainnetAddr = AddressCodec.formatBech32m(
                Network.MAINNET,
                ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                ByteArray(32) { 0x22 },
            )
            assertTrue(repo.melt(defaultFed.federationId, mainnetAddr, 4_999L).isFailure)

            val meltSub = repo.melt(defaultFed.federationId, mainnetAddr, 50_000L, EcashMeltSpeed.BATCHED, false).getOrThrow()
            assertEquals("PENDING", meltSub.state)
            val meltPoll = repo.pollMelt(defaultFed.federationId, meltSub.quoteId).getOrThrow()
            assertEquals("CONFIRMED", meltPoll.state)

            // Removing the default mint prevents auto-rejoining on subsequent sessions
            repo.removeFederation(defaultFed.federationId).getOrThrow()
            assertTrue(repo.state.value.snapshot.federations.isEmpty())
            assertEquals(false, repo.ensureDefaultMintConnected().getOrThrow())
            assertTrue(repo.state.value.snapshot.federations.isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun mintUrlNormalization_handlesBareHostsAndLoopback() {
        assertEquals("https://scruple.grownostr.org", EcashRepository.normalizeMintUrl("scruple.grownostr.org"))
        assertEquals("https://scruple.grownostr.org", EcashRepository.normalizeMintUrl("https://scruple.grownostr.org/"))
        assertEquals("http://127.0.0.1:3338", EcashRepository.normalizeMintUrl("127.0.0.1:3338"))
        assertEquals("http://localhost:3338", EcashRepository.normalizeMintUrl("localhost:3338/"))
    }

    @Test
    fun tokenNormalization_stripsSupportedPrefixes() {
        assertEquals("scashAxyz", EcashRepository.normalizeEcashTokenInput("scruple://ecash/scashAxyz"))
        assertEquals("scashAxyz", EcashRepository.normalizeEcashTokenInput("ecash:scashAxyz"))
        assertEquals("scashAxyz", EcashRepository.normalizeEcashTokenInput("scash:scashAxyz"))
        assertTrue(EcashRepository.looksLikeEcashToken("scruple:scashA123"))
        assertFalse(EcashRepository.looksLikeEcashToken("txsl1p123456"))
    }

    @Test
    fun walletScreen_defaultsToEcashFirstTab_onMainnet_withDefaultMintAction() {
        assertEquals(WalletLayerMode.ECASH, WalletLayerMode.entries.first())
        assertEquals(WalletLayerMode.ECASH, WalletUiState().layerMode)

        var selectedMode by mutableStateOf(WalletLayerMode.ECASH)
        var connectedDefaultMint = false

        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val actions = object : WalletActions {
            override fun onSelectLayerMode(mode: WalletLayerMode) {
                selectedMode = mode
            }
        }
        val ecashActions = object : EcashActions {
            override fun onConnectDefaultMint() {
                connectedDefaultMint = true
            }
        }

        // Default Wallet layer is eCash (first tab) with 1-tap default mint connect
        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        balance = BalanceBreakdownUi(spendableGrains = 100_000_000L, utxoCount = 2),
                        networkLabel = "MAINNET",
                        layerMode = selectedMode,
                        ecashState = EcashUiState(isAvailable = true, isReady = true, networkLabel = "MAINNET"),
                    ),
                    actions = actions,
                    ecashActions = ecashActions,
                )
            }
        }
        composeRule.onNodeWithText("eCash").assertIsDisplayed()
        composeRule.onNodeWithText("On-Chain").assertIsDisplayed()
        composeRule.onNodeWithText("Vaults").assertIsDisplayed()
        composeRule.onNodeWithText("ECASH BALANCE").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction())
            .performScrollToNode(androidx.compose.ui.test.hasText("Connect scruple.grownostr.org"))
        composeRule.onNodeWithText("Connect scruple.grownostr.org").assertIsDisplayed().performClick()
        assertTrue(connectedDefaultMint)

        // Scroll back to top and switch to On-Chain
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.onNodeWithText("On-Chain").performClick()
        assertEquals(WalletLayerMode.ON_CHAIN, selectedMode)
        composeRule.onNodeWithText("SPENDABLE BALANCE").assertIsDisplayed()

        // Switch to Vaults
        composeRule.onNodeWithText("Vaults").performClick()
        assertEquals(WalletLayerMode.VAULTS, selectedMode)

        // Switch back to eCash
        composeRule.onNodeWithText("eCash").performClick()
        assertEquals(WalletLayerMode.ECASH, selectedMode)
        composeRule.onNodeWithText("ECASH BALANCE").assertIsDisplayed()
    }

    @Test
    fun ecashHero_showsPendingReturningChangeDuringPartialWithdrawal() {
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = EcashFederationItemUi(
            federationId = FakeEcashBackend.FED_ID,
            displayName = "mint.testnet.example",
            network = "testnet",
            status = "ACTIVE",
            isMigrating = false,
            custodyMode = "federated_xsl2_tiered",
            threshold = 3,
            guardiansTotal = 4,
            guardianUrls = listOf("https://mint.testnet.example"),
            guardianNames = listOf("guardian-0"),
            activeTreeId = 0,
            retiredTreeCount = 0,
            earliestRetiredSunsetUnix = null,
            retiredUnspentNoteCount = 0,
            retiredUnspentGrains = 0L,
            swapFeeGrains = 1L,
            minMeltFeeReserveGrains = 5_000L,
            minMintGrains = 5_000L,
            maxMintGrains = 100_000_000_000L,
            minMeltGrains = 5_000L,
            maxMeltGrains = 50_000_000_000L,
            standardConfirmations = 6L,
            meltBatchIntervalSecs = 120L,
            epochId = 12L,
            unspentGrains = 0L,
            pendingMeltGrains = 1_000_000_000L,
            pendingChangeGrains = 499_995_000L,
            pendingWithdrawalGrains = 500_000_000L,
            unspentNoteCount = 0,
            softBalanceCapGrains = 10_000_000_000L,
            isSelected = true,
        )
        val broadcastWithdrawal = EcashMeltItemUi(
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            quoteId = "mlq_1",
            requestId = "melt_1",
            targetAddress = "txsl1p" + "q".repeat(58),
            amountGrains = 500_000_000L,
            feeReserveGrains = 5_000L,
            pendingChangeGrains = 499_995_000L,
            state = "BROADCAST",
            l1Txid = "aa".repeat(32),
        )
        assertEquals("Pending (mempool)", broadcastWithdrawal.displayStatus)

        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        networkLabel = "TESTNET",
                        layerMode = WalletLayerMode.ECASH,
                        ecashState = EcashUiState(
                            isAvailable = true,
                            isReady = true,
                            networkLabel = "TESTNET",
                            totalUnspentGrains = 0L,
                            totalPendingChangeGrains = 499_995_000L,
                            totalPendingWithdrawalGrains = 500_000_000L,
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            melts = listOf(broadcastWithdrawal),
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithText("PENDING").assertIsDisplayed()
        composeRule.onNodeWithText("Est. after confirm: ℈4.99995 XSL").assertIsDisplayed()
        composeRule.onNodeWithText("Returning change +℈4.99995").assertIsDisplayed()
        composeRule.onNodeWithText("Withdrawing ℈5.00").assertIsDisplayed()
    }

    @Test
    fun coinsScreen_displaysUnifiedEcashCoinsAndActivityWithoutJargon() {
        val coin = EcashNoteItemUi(
            id = "n1",
            fedId = FakeEcashBackend.FED_ID,
            fedDisplayName = "mint.testnet.example",
            treeId = 0,
            leafIndex = 7,
            amountGrains = 250_000L,
            state = "UNSPENT",
            pendingMeltQuoteId = null,
            isRetiredTree = false,
        )
        val activity = EcashActivityItemUi(
            id = "melt_1",
            title = "Withdraw to On-Chain",
            subtitle = "mint.testnet.example",
            netAmountGrains = -50_000L,
            statusLabel = "Pending (mempool)",
            statusTone = StatusTone.INFO,
            isPending = true,
            mintName = "mint.testnet.example",
        )
        composeRule.setContent {
            ScrupleTheme {
                CoinsScreen(
                    state = CoinsUiState(
                        walletOpen = true,
                        activeSegment = CoinsSegment.UTXOS,
                        ecashCoins = listOf(coin),
                        ecashActivity = listOf(activity),
                    ),
                )
            }
        }
        composeRule.onNodeWithText("Coins").assertIsDisplayed()
        composeRule.onNodeWithText("ECASH COINS (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Available").assertIsDisplayed()
    }

    @Test
    fun walletScreen_ecashTestnet_displaysBalanceAndFederationActions() {
        var openedSheet: EcashSheetMode? = null
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val fed = EcashFederationItemUi(
            federationId = FakeEcashBackend.FED_ID,
            displayName = "g0.testnet.example:3338",
            network = "testnet",
            status = "ACTIVE",
            isMigrating = false,
            custodyMode = "federated_xsl2_tiered",
            threshold = 3,
            guardiansTotal = 4,
            guardianUrls = listOf("https://g0.testnet.example:3338"),
            guardianNames = listOf("guardian-0"),
            activeTreeId = 0,
            retiredTreeCount = 0,
            earliestRetiredSunsetUnix = null,
            retiredUnspentNoteCount = 0,
            retiredUnspentGrains = 0L,
            swapFeeGrains = 1L,
            minMeltFeeReserveGrains = 5_000L,
            minMintGrains = 5_000L,
            maxMintGrains = 100_000_000_000L,
            minMeltGrains = 5_000L,
            maxMeltGrains = 50_000_000_000L,
            standardConfirmations = 6L,
            meltBatchIntervalSecs = 120L,
            epochId = 12L,
            unspentGrains = 250_000L,
            pendingMeltGrains = 0L,
            unspentNoteCount = 2,
            softBalanceCapGrains = 10_000_000_000L,
            isSelected = true,
        )

        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        networkLabel = "TESTNET",
                        layerMode = WalletLayerMode.ECASH,
                        ecashState = EcashUiState(
                            isAvailable = true,
                            isReady = true,
                            networkLabel = "TESTNET",
                            totalUnspentGrains = 250_000L,
                            totalUnspentNoteCount = 2,
                            federations = listOf(fed),
                            selectedFederationId = fed.federationId,
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onOpenSheet(mode: EcashSheetMode) {
                            openedSheet = mode
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithText("ECASH BALANCE").assertIsDisplayed()
        composeRule.onNodeWithText("Deposit").assertIsDisplayed().performClick()
        assertEquals(EcashSheetMode.MINT, openedSheet)
        composeRule.onNodeWithText("Withdraw").assertIsDisplayed().performClick()
        assertEquals(EcashSheetMode.MELT, openedSheet)
        composeRule.onNodeWithText("Receive").assertIsDisplayed().performClick()
        assertEquals(EcashSheetMode.RECEIVE, openedSheet)
        composeRule.onNodeWithText("Send").assertIsDisplayed().performClick()
        assertEquals(EcashSheetMode.SEND, openedSheet)
    }

    @Test
    fun walletScreen_showsUnconfirmedMempoolBalanceCard() {
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        balance = BalanceBreakdownUi(
                            spendableGrains = 100_000_000L,
                            unconfirmedReceivedGrains = 50_000L,
                            unconfirmedTxCount = 1,
                            utxoCount = 1,
                        ),
                        networkLabel = "TESTNET",
                        layerMode = WalletLayerMode.ON_CHAIN,
                    ),
                )
            }
        }
        composeRule.onNodeWithText("UNCONFIRMED (MEMPOOL)").assertIsDisplayed()
        composeRule.onNodeWithText("1 pending tx").assertIsDisplayed()
        composeRule.onNodeWithText("Incoming +℈0.0005 (unconfirmed)").assertIsDisplayed()
        composeRule.onNodeWithText("Est. after confirm: ℈1.0005 XSL").assertIsDisplayed()
    }

    @Test
    fun repository_backfillsEarlierSentPaymentsFromSpentNotes_skippingWithdrawals() = runTest {
        val preExistingNotes = listOf(
            // Newest-first as returned by native JNI
            EcashNoteDto(id = "note_00000004", fedId = FakeEcashBackend.FED_ID, treeId = 0, leafIndex = 3, amount = 19_994_998L, state = "UNSPENT"),
            EcashNoteDto(id = "note_00000003", fedId = FakeEcashBackend.FED_ID, treeId = 0, leafIndex = 2, amount = 69_999_998L, state = "SPENT"),
            EcashNoteDto(id = "note_00000002", fedId = FakeEcashBackend.FED_ID, treeId = 0, leafIndex = 1, amount = 89_999_999L, state = "SPENT"),
            EcashNoteDto(id = "note_00000001", fedId = FakeEcashBackend.FED_ID, treeId = 0, leafIndex = 0, amount = 100_000_000L, state = "SPENT"),
        )
        val preExistingMelt = EcashPendingMeltDto(
            fedId = FakeEcashBackend.FED_ID,
            quoteId = "mlq_prev",
            requestId = "melt_prev",
            targetAddress = "txsl1p" + "q".repeat(58),
            amountGrains = 50_000_000L,
            feeReserveGrains = 5_000L,
            state = "CONFIRMED",
        )
        val fake = FakeEcashBackend(
            initialJoined = true,
            initialBalance = 19_994_998L,
            initialNotes = preExistingNotes,
            initialMelt = preExistingMelt,
        )
        val tmpDir = Files.createTempDirectory("ecash-backfill-test").toFile()
        try {
            val repo = EcashRepository(ecashBaseDir = tmpDir, backend = fake)
            repo.syncWithWalletSession("primary", sampleWalletData(), null, Network.TESTNET).getOrThrow()

            // Should reconstruct the 2 sends (0.2 XSL and 0.1 XSL) and skip the 0.5 XSL withdrawal!
            val history = repo.state.value.activityHistory
            assertEquals(2, history.size)
            assertEquals("SENT", history[0].kind)
            assertEquals(20_000_000L, history[0].amountGrains)
            assertEquals("SENT", history[1].kind)
            assertEquals(10_000_000L, history[1].amountGrains)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun repository_removesFederationEvenWithBalancePendingTransfersAndActivity() = runTest {
        val fake = FakeEcashBackend()
        val tmpDir = Files.createTempDirectory("ecash-remove-test").toFile()
        try {
            val repo = EcashRepository(ecashBaseDir = tmpDir, backend = fake)
            val wallet = sampleWalletData()
            repo.syncWithWalletSession("primary", wallet, null, Network.TESTNET).getOrThrow()

            // Join, deposit & claim, send (records activity), then create a pending melt and pending quote
            val joined = repo.joinFederation(listOf("https://g0.testnet.example:3338")).getOrThrow()
            val q1 = repo.requestMintQuote(joined.federationId, 500_000L).getOrThrow()
            repo.pollMintQuote(joined.federationId, q1.quote.quoteId).getOrThrow()
            repo.claimMint(joined.federationId, q1.quote.quoteId).getOrThrow()
            repo.send(joined.federationId, 50_000L, "lunch").getOrThrow()

            val testnetAddr = AddressCodec.formatBech32m(
                Network.TESTNET,
                ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
                ByteArray(32) { 0x33 },
            )
            repo.melt(joined.federationId, testnetAddr, 100_000L).getOrThrow()
            repo.requestMintQuote(joined.federationId, 75_000L).getOrThrow()

            assertEquals(1, repo.state.value.snapshot.federations.size)
            assertTrue(repo.state.value.snapshot.totalUnspentGrains > 0L)
            assertEquals(1, repo.state.value.snapshot.sentTokens.size)

            // Remove mint unconditionally despite remaining unspent balance, pending withdrawal, sent tokens, and pending deposit
            val afterSnap = repo.removeFederation(joined.federationId).getOrThrow()
            assertTrue(afterSnap.federations.isEmpty())
            assertEquals(0L, afterSnap.totalUnspentGrains)
            assertTrue(afterSnap.pendingMintQuotes.isEmpty())
            assertTrue(afterSnap.pendingMelts.isEmpty())
            assertTrue(afterSnap.sentTokens.isEmpty())
            assertTrue(afterSnap.pendingSends.isEmpty())
            assertTrue(repo.state.value.activityHistory.isEmpty())
            assertEquals(null, repo.state.value.selectedFederationId)

            // Re-opening confirms cleared activity.json persists
            repo.close()
            repo.syncWithWalletSession("primary", wallet, null, Network.TESTNET).getOrThrow()
            assertTrue(repo.state.value.snapshot.federations.isEmpty())
            assertTrue(repo.state.value.activityHistory.isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun walletScreen_removeMintDialog_allowsRemovalWithBalanceAndPendingTransfers() {
        var removeTarget by mutableStateOf<String?>(null)
        var confirmedRemove = false
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = EcashFederationItemUi(
            federationId = FakeEcashBackend.FED_ID,
            displayName = "mint.testnet.example",
            network = "testnet",
            status = "ACTIVE",
            isMigrating = false,
            custodyMode = "federated_xsl2_tiered",
            threshold = 3,
            guardiansTotal = 4,
            guardianUrls = listOf("https://mint.testnet.example"),
            guardianNames = listOf("guardian-0"),
            activeTreeId = 0,
            retiredTreeCount = 0,
            earliestRetiredSunsetUnix = null,
            retiredUnspentNoteCount = 0,
            retiredUnspentGrains = 0L,
            swapFeeGrains = 1L,
            minMeltFeeReserveGrains = 5_000L,
            minMintGrains = 5_000L,
            maxMintGrains = 100_000_000_000L,
            minMeltGrains = 5_000L,
            maxMeltGrains = 50_000_000_000L,
            standardConfirmations = 6L,
            meltBatchIntervalSecs = 120L,
            epochId = 12L,
            unspentGrains = 250_000_000L,
            pendingMeltGrains = 100_000_000L,
            pendingChangeGrains = 45_000_000L,
            pendingWithdrawalGrains = 50_000_000L,
            unspentNoteCount = 2,
            softBalanceCapGrains = 10_000_000_000L,
            isSelected = true,
        )
        val pendingDeposit = EcashMintQuoteItemUi(
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            quoteId = "mq_pending",
            address = "txsl1z" + "q".repeat(58),
            amountGrains = 100_000_000L,
            creditedGrains = 0L,
            confirmations = 1L,
            requiredConfirmations = 6L,
            state = "SEEN_MEMPOOL",
            l1Txid = null,
        )
        val pendingWithdrawal = EcashMeltItemUi(
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            quoteId = "mlq_pending",
            requestId = "req_pending",
            targetAddress = "txsl1p" + "q".repeat(58),
            amountGrains = 50_000_000L,
            feeReserveGrains = 5_000L,
            pendingChangeGrains = 45_000_000L,
            state = "PENDING",
            l1Txid = null,
        )

        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        networkLabel = "TESTNET",
                        layerMode = WalletLayerMode.ECASH,
                        ecashState = EcashUiState(
                            isAvailable = true,
                            isReady = true,
                            networkLabel = "TESTNET",
                            totalUnspentGrains = mint.unspentGrains,
                            totalPendingChangeGrains = mint.pendingChangeGrains,
                            totalPendingWithdrawalGrains = mint.pendingWithdrawalGrains,
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            mintQuotes = listOf(pendingDeposit),
                            melts = listOf(pendingWithdrawal),
                            removeFederationTargetId = removeTarget,
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onRequestRemoveFederation(fedId: String) {
                            removeTarget = fedId
                        }
                        override fun onDismissRemoveFederation() {
                            removeTarget = null
                        }
                        override fun onConfirmRemoveFederation() {
                            confirmedRemove = true
                            removeTarget = null
                        }
                    },
                )
            }
        }

        // Scroll down past the Hero + Pending Transfers sections to the eCash Mints card
        composeRule.onNode(hasScrollToIndexAction())
            .performScrollToNode(hasContentDescription("Remove mint"))
        composeRule.onNodeWithContentDescription("Remove mint").assertIsDisplayed().performClick()
        assertEquals(mint.federationId, removeTarget)

        // Dialog warns about balance & pending transfers, and requires explicit checkbox confirmation
        // when active deposits/pending sends/unclaimed sent tokens are present.
        composeRule.onNodeWithText("Remove 'mint.testnet.example'?").assertIsDisplayed()
        composeRule.onNodeWithText("Available balance: ℈2.5 XSL").assertIsDisplayed()
        composeRule.onNodeWithText("1 pending withdrawal").assertIsDisplayed()
        composeRule.onNodeWithText("1 pending deposit (℈1.00 XSL)").assertIsDisplayed()
        composeRule.onNodeWithText("Remove Mint").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(
            "I understand removing this mint deletes local deposit quotes and pending send records",
        ).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Remove Mint").assertIsDisplayed().assertIsEnabled().performClick()
        assertTrue(confirmedRemove)
    }

    @Test
    fun walletScreen_singleEncryptedWallet_promptsDirectUnlockWithoutSetupClutter() {
        var unlockedSubmitted = false
        var passphrase by mutableStateOf("")
        val singleWallet = WalletSummaryUi(
            id = "primary",
            name = "Primary",
            isEncrypted = true,
            isActive = false,
        )

        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = null,
                        lockedWalletTarget = singleWallet,
                        wallets = listOf(singleWallet),
                        onboardingState = com.scruple.wallet.ui.wallet.WalletOnboardingUiState(
                            passphrase = passphrase,
                        ),
                    ),
                    actions = object : WalletActions {
                        override fun onOnboardingPassphraseChanged(value: String) {
                            passphrase = value
                        }
                        override fun onUnlockWalletSubmit() {
                            unlockedSubmitted = true
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithText("Unlock Primary").assertIsDisplayed()
        composeRule.onNodeWithText("Passphrase").assertIsDisplayed()
        composeRule.onNodeWithText("Unlock Wallet").assertIsDisplayed()
        // Setup/network selection clutter must not be shown
        composeRule.onNodeWithText("Create Wallet").assertDoesNotExist()
        composeRule.onNodeWithText("New Wallet").assertDoesNotExist()
        composeRule.onNodeWithText("Testnet").assertDoesNotExist()
        composeRule.onNodeWithText("Devnet").assertDoesNotExist()

        passphrase = "secret"
        composeRule.onNodeWithText("Unlock Wallet").assertIsEnabled().performClick()
        assertTrue(unlockedSubmitted)
    }

    @Test
    fun walletScreen_whileInitializing_showsLoadingInsteadOfSetupScreen() {
        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        isWalletInitializing = true,
                        activeWallet = null,
                        wallets = emptyList(),
                    ),
                )
            }
        }

        composeRule.onNodeWithText("Opening wallet…").assertIsDisplayed()
        composeRule.onNodeWithText("Create Wallet").assertDoesNotExist()
    }

    @Test
    fun repository_reclaimDismissRecoverPendingAndExportMnemonic() = runTest {
        val initialPendingSend = EcashPendingSendDto(
            requestId = "send_interrupted_1",
            fedId = FakeEcashBackend.FED_ID,
            amountGrains = 25_000L,
            feeGrains = 1L,
            changeGrains = 74_999L,
            memo = "interrupted",
        )
        val fake = FakeEcashBackend(
            initialJoined = true,
            initialBalance = 100_000L,
            initialPendingSends = listOf(initialPendingSend),
        )
        val tmpDir = Files.createTempDirectory("ecash-recovery-hardening-test").toFile()
        try {
            val repo = EcashRepository(ecashBaseDir = tmpDir, backend = fake)

            // Shared-seed wallet: exportMnemonic is rejected because eCash shares the main seed
            repo.syncWithWalletSession("primary", sampleWalletData(), null, Network.MAINNET).getOrThrow()
            assertTrue(repo.state.value.usesSharedWalletSeed)
            assertTrue(repo.state.value.hasPendingOperations)
            assertTrue(repo.exportMnemonic().isFailure)

            // Recover interrupted pending send -> moves into sentTokens and clears pendingSends
            val recRes = repo.recoverPending().getOrThrow()
            assertEquals(1, recRes.recoveredSends.size)
            assertEquals(1, recRes.totalRecoveredCount)
            assertFalse(repo.state.value.hasPendingOperations)
            assertEquals(1, repo.state.value.snapshot.sentTokens.size)
            val recoveredToken = repo.state.value.snapshot.sentTokens.first()
            assertEquals("send_interrupted_1", recoveredToken.id)
            assertEquals("UNCLAIMED", recoveredToken.state)

            // Cannot dismiss an UNCLAIMED sent token
            assertTrue(repo.dismissSentToken(recoveredToken.id).isFailure)

            // Reclaim unclaimed sent token -> returns balance minus fee and marks RECLAIMED
            val balBeforeReclaim = repo.state.value.snapshot.totalUnspentGrains
            val reclaimRes = repo.reclaimSentToken(recoveredToken.id).getOrThrow()
            assertEquals(recoveredToken.id, reclaimRes.sentId)
            assertEquals(24_999L, reclaimRes.amountGrains)
            assertEquals(balBeforeReclaim + 24_999L, repo.state.value.snapshot.totalUnspentGrains)
            assertEquals("RECLAIMED", repo.state.value.snapshot.sentTokens.first().state)
            assertEquals(0L, repo.state.value.snapshot.totalUnclaimedSentGrains)

            // Reclaimed (terminal) token can now be dismissed
            repo.dismissSentToken(recoveredToken.id).getOrThrow()
            assertTrue(repo.state.value.snapshot.sentTokens.isEmpty())

            // Reclaim failure when recipient already claimed still refreshes snapshot to CLAIMED
            val sent2 = repo.send(FakeEcashBackend.FED_ID, 30_000L, "dinner").getOrThrow()
            assertEquals("UNCLAIMED", repo.state.value.snapshot.sentTokens.first().state)
            fake.markClaimedOnNextReclaimId = sent2.sentId
            val failedReclaim = repo.reclaimSentToken(sent2.sentId)
            assertTrue(failedReclaim.isFailure)
            assertEquals("CLAIMED", repo.state.value.snapshot.sentTokens.first().state)
            assertEquals(0L, repo.state.value.snapshot.totalUnclaimedSentGrains)

            // Non-shared-seed wallet (mnemonicEntropyHex = null): exportMnemonic succeeds and never enters state
            repo.close()
            val nonSharedWallet = WalletData(
                masterSeedHex = "11".repeat(32),
                mnemonicEntropyHex = null,
            )
            repo.syncWithWalletSession("legacy_seed", nonSharedWallet, null, Network.MAINNET).getOrThrow()
            assertFalse(repo.state.value.usesSharedWalletSeed)
            val exported = repo.exportMnemonic().getOrThrow()
            assertEquals(fake.exportedMnemonic, exported)
            assertFalse(repo.state.value.toString().contains(exported))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun repository_deduplicatesLegacyActivityAgainstSentTokensWithoutCollapsingDistinctSends() {
        val fed = FakeEcashBackend.FED_ID
        val sentTokens = listOf(
            EcashSentTokenDto(
                id = "sent_exact",
                fedId = fed,
                treeId = 0,
                leafIndex = 10,
                amountGrains = 50_000L,
                feeGrains = 1L,
                memo = "coffee",
                token = "scashAtoken1",
                createdUnix = 1_700_000_100L,
                state = "UNCLAIMED",
            ),
            EcashSentTokenDto(
                id = "sent_legacy_match",
                fedId = fed,
                treeId = 0,
                leafIndex = 11,
                amountGrains = 20_000L,
                feeGrains = 1L,
                memo = "snacks",
                token = "scashAtoken2",
                createdUnix = 1_700_000_200L,
                state = "CLAIMED",
            ),
            EcashSentTokenDto(
                id = "sent_restored_unclaimed",
                fedId = fed,
                treeId = 0,
                leafIndex = 12,
                amountGrains = 15_000L,
                feeGrains = 0L,
                memo = "",
                token = "scashAtoken3",
                createdUnix = 0L,
                state = "UNCLAIMED",
            ),
        )
        val activity = listOf(
            // Exact sentId match -> drop
            EcashActivityRecord(
                id = "act_1",
                kind = "SENT",
                fedId = fed,
                amountGrains = 50_000L,
                memo = "coffee",
                timestampEpochMs = 1_700_000_105_000L,
                sentId = "sent_exact",
            ),
            // Legacy SENT record matching (fedId, amount, memo, timestamp within 120s) -> drop
            EcashActivityRecord(
                id = "act_2",
                kind = "SENT",
                fedId = fed,
                amountGrains = 20_000L,
                memo = "snacks",
                timestampEpochMs = 1_700_000_250_000L,
            ),
            // Legacy SENT record with same amount/memo but far older timestamp -> KEEP!
            EcashActivityRecord(
                id = "act_3_old_distinct",
                kind = "SENT",
                fedId = fed,
                amountGrains = 20_000L,
                memo = "snacks",
                timestampEpochMs = 1_699_000_000_000L,
            ),
            // Two historical 15_000 sends, only ONE restored in sentTokens -> drop 1, keep 1!
            EcashActivityRecord(
                id = "act_4_restored_dup",
                kind = "SENT",
                fedId = fed,
                amountGrains = 15_000L,
                memo = "tip",
                timestampEpochMs = 1_700_000_300_000L,
            ),
            EcashActivityRecord(
                id = "act_5_second_15k",
                kind = "SENT",
                fedId = fed,
                amountGrains = 15_000L,
                memo = "tip",
                timestampEpochMs = 1_700_000_400_000L,
            ),
            // RECEIVED record -> always keep
            EcashActivityRecord(
                id = "act_6_received",
                kind = "RECEIVED",
                fedId = fed,
                amountGrains = 50_000L,
                memo = "coffee",
                timestampEpochMs = 1_700_000_100_000L,
            ),
        )

        val filtered = EcashRepository.filterNonDuplicateActivity(activity, sentTokens)
        assertEquals(
            listOf("act_3_old_distinct", "act_5_second_15k", "act_6_received"),
            filtered.map { it.id },
        )
    }
}

private class FakeEcashBackend(
    initialJoined: Boolean = false,
    initialBalance: Long = 0L,
    private val initialNotes: List<EcashNoteDto> = emptyList(),
    initialMelt: EcashPendingMeltDto? = null,
    initialPendingSends: List<EcashPendingSendDto> = emptyList(),
    initialSentTokens: List<EcashSentTokenDto> = emptyList(),
) : EcashBackend {
    override val isAvailable: Boolean = true
    var failNextJoin: Boolean = false
    var lastJoinedUrls: List<String> = emptyList()
    var markClaimedOnNextReclaimId: String? = null
    val exportedMnemonic: String =
        "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo vote"
    private var network: String = "mainnet"
    private var balance: Long = initialBalance
    private var joined = initialJoined
    private var quotePaid = false
    private var lastQuote: EcashMintQuoteDto? = null
    private var lastMelt: EcashPendingMeltDto? = initialMelt
    private val pendingSends = initialPendingSends.toMutableList()
    private val sentTokens = initialSentTokens.toMutableList()
    private var sendSeq: Int = 1

    private fun currentSnapshot(): EcashSnapshotDto {
        val unclaimedTotal = sentTokens.filter { it.isUnclaimed }.sumOf { it.amountGrains }
        val pendingSendTotal = pendingSends.sumOf { it.amountGrains + it.feeGrains + it.changeGrains }
        val feds = if (joined) {
            val urls = if (network == "mainnet") {
                listOf(
                    "https://scruple.satoshirouter.com",
                    "https://scruple.grownostr.org",
                    "https://scruple.nostrlobby.com",
                    "https://mint.scruple.eu",
                    "https://scruple.peekbtc.com",
                )
            } else {
                listOf("https://g0.testnet.example:3338")
            }
            listOf(
                EcashFederationDto(
                    federationId = FED_ID,
                    network = network,
                    threshold = if (network == "mainnet") 4 else 3,
                    guardiansTotal = if (network == "mainnet") 5 else 4,
                    guardianUrls = urls,
                    guardianNames = if (network == "mainnet") {
                        listOf("satoshirouter", "grownostr", "nostrlobby", "scruple-eu", "peekbtc")
                    } else {
                        listOf("guardian-0")
                    },
                    unspentGrains = balance,
                    pendingSendGrains = pendingSendTotal,
                    unclaimedSentGrains = unclaimedTotal,
                    unspentNoteCount = if (balance > 0L) 1 else 0,
                ),
            )
        } else {
            emptyList()
        }
        return EcashSnapshotDto(
            network = network,
            sqisignPubkeyHex = "aa".repeat(83),
            totalUnspentGrains = balance,
            totalPendingSendGrains = pendingSendTotal,
            totalUnclaimedSentGrains = unclaimedTotal,
            federations = feds,
            notes = initialNotes,
            pendingMintQuotes = listOfNotNull(lastQuote),
            pendingMelts = listOfNotNull(lastMelt),
            pendingSends = pendingSends.toList(),
            sentTokens = sentTokens.toList(),
        )
    }

    override fun openOrInit(
        walletDir: String,
        network: String,
        mnemonic: String?,
        passphrase: String?,
        defaultSoftCapGrains: Long,
    ): EcashSnapshotDto {
        this.network = network
        return currentSnapshot()
    }

    override fun close() = Unit
    override fun getSnapshot(): EcashSnapshotDto = currentSnapshot()
    override fun rekeyPassphrase(walletDir: String, oldPassphrase: String?, newPassphrase: String?) = Unit

    override fun joinFederation(urls: List<String>, softCapGrains: Long?): EcashJoinResultDto {
        lastJoinedUrls = urls
        if (failNextJoin) {
            failNextJoin = false
            throw RuntimeException("Offline")
        }
        joined = true
        return EcashJoinResultDto(FED_ID, currentSnapshot())
    }

    override fun removeFederation(fedIdHex: String): EcashSnapshotDto {
        require(joined && fedIdHex == FED_ID) { "mint '$fedIdHex' is not connected" }
        joined = false
        balance = 0L
        quotePaid = false
        lastQuote = null
        lastMelt = null
        pendingSends.clear()
        sentTokens.clear()
        return currentSnapshot()
    }

    override fun setSoftBalanceCap(fedIdHex: String, capGrains: Long): EcashSnapshotDto = currentSnapshot()

    override fun syncFederation(fedIdHex: String): EcashSyncFederationResultDto =
        EcashSyncFederationResultDto(
            federationId = FED_ID,
            updatedNotes = 0,
            updatedSentTokens = 0,
            polledMintQuotes = 0,
            polledMelts = 0,
            recoveredPendingCount = 0,
            snapshot = currentSnapshot(),
        )

    override fun mintQuote(fedIdHex: String, amountGrains: Long): EcashMintQuoteResultDto {
        quotePaid = false
        val q = EcashMintQuoteDto(
            fedId = fedIdHex,
            quoteId = "mq_0001",
            address = "txsl1z" + "q".repeat(58),
            amountGrains = amountGrains,
            state = "UNPAID",
        )
        lastQuote = q
        return EcashMintQuoteResultDto(q, currentSnapshot())
    }

    override fun pollMintQuote(fedIdHex: String, quoteId: String): EcashMintQuoteResultDto {
        quotePaid = true
        val q = requireNotNull(lastQuote).copy(
            state = "PAID",
            creditedGrains = lastQuote!!.amountGrains,
            confirmations = 6L,
        )
        lastQuote = q
        return EcashMintQuoteResultDto(q, currentSnapshot())
    }

    override fun mintClaim(fedIdHex: String, quoteId: String): EcashMintClaimResultDto {
        check(quotePaid) { "Quote not paid" }
        val amount = requireNotNull(lastQuote).amountGrains
        balance += amount
        lastQuote = lastQuote!!.copy(state = "ISSUED")
        return EcashMintClaimResultDto(fedIdHex, quoteId, amount, 0, 0, currentSnapshot())
    }

    override fun send(fedIdHex: String, amountGrains: Long, memo: String): EcashSendResultDto {
        balance -= (amountGrains + 1L)
        val sentId = "send_${sendSeq++}"
        val token = "scashAfaketokenpayload_$sentId"
        sentTokens.add(
            0,
            EcashSentTokenDto(
                id = sentId,
                fedId = fedIdHex,
                treeId = 0,
                leafIndex = sendSeq,
                amountGrains = amountGrains,
                feeGrains = 1L,
                memo = memo,
                token = token,
                createdUnix = 1_700_000_000L + sendSeq,
                state = "UNCLAIMED",
                hasLockDescriptor = false,
            ),
        )
        return EcashSendResultDto(
            sentId = sentId,
            token = token,
            amountGrains = amountGrains,
            feeGrains = 1L,
            changeGrains = balance,
            snapshot = currentSnapshot(),
        )
    }

    override fun receive(tokenStr: String): EcashReceiveResultDto {
        val net = 49_999L
        balance += net
        return EcashReceiveResultDto(FED_ID, net, 0, 1, currentSnapshot())
    }

    override fun melt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: EcashMeltSpeed,
        useRefundNote: Boolean,
    ): EcashMeltSubmitResultDto {
        val feeReserve = 5_000L
        balance -= (amountGrains + feeReserve)
        lastMelt = EcashPendingMeltDto(
            fedId = fedIdHex,
            quoteId = "mlq_0001",
            requestId = "melt_0001",
            targetAddress = address,
            amountGrains = amountGrains,
            feeReserveGrains = feeReserve,
            state = "PENDING",
        )
        return EcashMeltSubmitResultDto(
            quoteId = "mlq_0001",
            requestId = "melt_0001",
            address = address,
            amountGrains = amountGrains,
            feeReserveGrains = feeReserve,
            changeGrains = balance,
            state = "PENDING",
            snapshot = currentSnapshot(),
        )
    }

    override fun pollMelt(fedIdHex: String, quoteId: String): EcashMeltPollResultDto {
        lastMelt = requireNotNull(lastMelt).copy(state = "CONFIRMED", l1Txid = "bb".repeat(32))
        return EcashMeltPollResultDto(
            quoteId = quoteId,
            address = lastMelt!!.targetAddress,
            amountGrains = lastMelt!!.amountGrains,
            feeReserveGrains = lastMelt!!.feeReserveGrains,
            state = "CONFIRMED",
            l1Txid = lastMelt!!.l1Txid,
            confirmations = 6L,
            requiredConfirmations = 6L,
            snapshot = currentSnapshot(),
        )
    }

    override fun restoreFederation(fedIdHex: String, gapLimit: Int): EcashRestoreResultDto =
        EcashRestoreResultDto(
            federationId = fedIdHex,
            treesScanned = listOf(0),
            totalHintsFound = 0,
            unspentNotesRestored = 0,
            restoredBalanceGrains = 0L,
            unclaimedSentTokensRestored = 0,
            unclaimedSentGrains = 0L,
            snapshot = currentSnapshot(),
        )

    override fun migrateRetiredNotes(fedIdHex: String): EcashMigrateResultDto =
        EcashMigrateResultDto(fedIdHex, 0, currentSnapshot())

    override fun decodeTokenPreview(tokenStr: String): EcashTokenPreviewDto =
        EcashTokenPreviewDto(
            version = 1,
            suiteId = 1,
            fedId = FED_ID,
            gatewayUrl = "https://g0.testnet.example:3338",
            memo = "coffee",
            noteCount = 1,
            totalAmountGrains = 50_000L,
            hasLockDescriptor = false,
        )

    override fun recoverPending(): EcashRecoverPendingResultDto {
        val recovered = pendingSends.map { ps ->
            val tok = "scashArecovered_${ps.requestId}"
            sentTokens.add(
                0,
                EcashSentTokenDto(
                    id = ps.requestId,
                    fedId = ps.fedId,
                    treeId = 0,
                    leafIndex = sendSeq++,
                    amountGrains = ps.amountGrains,
                    feeGrains = ps.feeGrains,
                    memo = ps.memo,
                    token = tok,
                    createdUnix = 1_700_000_500L,
                    state = "UNCLAIMED",
                    hasLockDescriptor = false,
                ),
            )
            EcashRecoveredSendDto(
                sentId = ps.requestId,
                token = tok,
                amountGrains = ps.amountGrains,
                feeGrains = ps.feeGrains,
                changeGrains = ps.changeGrains,
            )
        }
        pendingSends.clear()
        return EcashRecoverPendingResultDto(
            recoveredSends = recovered,
            snapshot = currentSnapshot(),
        )
    }

    override fun reclaimSentToken(sentId: String): EcashReclaimResultDto {
        val idx = sentTokens.indexOfFirst { it.id == sentId }
        require(idx >= 0) { "Sent token '$sentId' not found" }
        val rec = sentTokens[idx]
        if (markClaimedOnNextReclaimId == sentId) {
            markClaimedOnNextReclaimId = null
            sentTokens[idx] = rec.copy(state = "CLAIMED")
            throw RuntimeException("already claimed by recipient")
        }
        require(rec.isUnclaimed) { "Sent token is no longer unclaimed" }
        val net = (rec.amountGrains - 1L).coerceAtLeast(1L)
        balance += net
        sentTokens[idx] = rec.copy(state = "RECLAIMED")
        return EcashReclaimResultDto(
            fedId = rec.fedId,
            sentId = rec.id,
            amountGrains = net,
            treeId = rec.treeId,
            leafIndex = rec.leafIndex + 100,
            snapshot = currentSnapshot(),
        )
    }

    override fun dismissSentToken(sentId: String): EcashSnapshotDto {
        val idx = sentTokens.indexOfFirst { it.id == sentId }
        if (idx < 0) return currentSnapshot()
        require(sentTokens[idx].isTerminal) { "Cannot dismiss an unclaimed sent token" }
        sentTokens.removeAt(idx)
        return currentSnapshot()
    }

    override fun exportMnemonic(): String = exportedMnemonic

    companion object {
        const val FED_ID = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
