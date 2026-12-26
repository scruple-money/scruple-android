package com.scruple.wallet.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.crypto.Blake3
import com.scruple.wallet.core.crypto.SqisignBackend
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.data.repository.AppContainer
import com.scruple.wallet.data.repository.EcashRepository
import com.scruple.wallet.data.repository.MinerRepository
import com.scruple.wallet.data.repository.WalletRepository
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.data.store.FileWalletStore
import com.scruple.wallet.ecash.EcashBackend
import com.scruple.wallet.ecash.EcashFederationDto
import com.scruple.wallet.ecash.EcashJoinResultDto
import com.scruple.wallet.ecash.EcashMeltPollResultDto
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashMeltSubmitResultDto
import com.scruple.wallet.ecash.EcashMigrateResultDto
import com.scruple.wallet.ecash.EcashMintClaimResultDto
import com.scruple.wallet.ecash.EcashMintQuoteDto
import com.scruple.wallet.ecash.EcashMintQuoteResultDto
import com.scruple.wallet.ecash.EcashPendingSendDto
import com.scruple.wallet.ecash.EcashReceiveResultDto
import com.scruple.wallet.ecash.EcashReclaimResultDto
import com.scruple.wallet.ecash.EcashRecoverPendingResultDto
import com.scruple.wallet.ecash.EcashRecoveredSendDto
import com.scruple.wallet.ecash.EcashRestoreResultDto
import com.scruple.wallet.ecash.EcashSendResultDto
import com.scruple.wallet.ecash.EcashSentTokenDto
import com.scruple.wallet.ecash.EcashSnapshotDto
import com.scruple.wallet.ecash.EcashSyncFederationResultDto
import com.scruple.wallet.ecash.EcashTokenPreviewDto
import com.scruple.wallet.miner.MinerController
import com.scruple.wallet.miner.pow.RandomXHasher
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.rpc.ScrupleRpcClient
import com.scruple.wallet.ui.coins.CoinsActions
import com.scruple.wallet.ui.coins.CoinsScreen
import com.scruple.wallet.ui.coins.CoinsSegment
import com.scruple.wallet.ui.coins.CoinsUiState
import com.scruple.wallet.ui.coins.EcashActivityItemUi
import com.scruple.wallet.ui.components.StatusTone
import com.scruple.wallet.ui.ecash.EcashActions
import com.scruple.wallet.ui.ecash.EcashBackupMnemonicUiState
import com.scruple.wallet.ui.ecash.EcashFederationItemUi
import com.scruple.wallet.ui.ecash.EcashMintQuoteItemUi
import com.scruple.wallet.ui.ecash.EcashPendingSendItemUi
import com.scruple.wallet.ui.ecash.EcashSendFormUiState
import com.scruple.wallet.ui.ecash.EcashSentTokenDetailUiState
import com.scruple.wallet.ui.ecash.EcashSentTokenItemUi
import com.scruple.wallet.ui.ecash.EcashSheetMode
import com.scruple.wallet.ui.ecash.EcashUiState
import com.scruple.wallet.ui.ecash.WalletLayerMode
import com.scruple.wallet.ui.theme.ScrupleTheme
import com.scruple.wallet.ui.wallet.WalletScreen
import com.scruple.wallet.ui.wallet.WalletSummaryUi
import com.scruple.wallet.ui.wallet.WalletUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EcashRecoveryHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var dsScope: CoroutineScope
    private val mainDispatcher = StandardTestDispatcher()

    private val separateMnemonic =
        "legal winner thank year wave sausage worth useful legal winner thank year " +
            "wave sausage worth useful legal winner thank year wave sausage worth title"

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        dsScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    }

    @After
    fun tearDown() {
        dsScope.cancel()
        Dispatchers.resetMain()
    }

    private fun createEnv(
        ecashBackend: StubEcashBackend,
    ): Pair<AppContainer, MainViewModel> {
        val dsFile = tempFolder.newFile("ecash_vm_${System.nanoTime()}.preferences_pb")
        dsFile.delete()
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { dsFile },
        )
        val settingsRepo = SettingsRepository(dataStore)
        val nodeManager = NodeManager(
            store = settingsRepo,
            clientFactory = { profile -> ScrupleRpcClient(profile.toEndpointConfig()) },
        )
        val walletsDir = File(tempFolder.root, "wallets_${System.nanoTime()}").apply { mkdirs() }
        val ecashDir = File(tempFolder.root, "ecash_${System.nanoTime()}").apply { mkdirs() }
        val walletStore = FileWalletStore(walletsDir = walletsDir, sqisignBackend = TestSqisignBackend)
        val walletRepo = WalletRepository(
            walletStore = walletStore,
            nodeManager = nodeManager,
            settingsRepository = settingsRepo,
            sqisignBackend = TestSqisignBackend,
        )
        val ecashRepo = EcashRepository(
            ecashBaseDir = ecashDir,
            backend = ecashBackend,
            ioDispatcher = Dispatchers.IO,
        )
        val minerController = MinerController(hasherFactory = { DummyHasher() })
        val minerRepo = MinerRepository(
            nodeManager = nodeManager,
            walletRepository = walletRepo,
            settingsRepository = settingsRepo,
            minerController = minerController,
            appContext = null,
            useForegroundService = false,
        )
        val container = AppContainer(
            settingsRepository = settingsRepo,
            nodeManager = nodeManager,
            walletStore = walletStore,
            walletRepository = walletRepo,
            minerController = minerController,
            minerRepository = minerRepo,
            ecashRepository = ecashRepo,
        )
        val vm = MainViewModel(
            container = container,
            ioDispatcher = Dispatchers.IO,
            defaultDispatcher = Dispatchers.Default,
        )
        return container to vm
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            mainDispatcher.scheduler.runCurrent()
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
            }
            delay(15L)
        }
        mainDispatcher.scheduler.runCurrent()
    }

    // -----------------------------------------------------------------------
    // 1. Auto-recovery on session unlock & interrupted send recovery
    // -----------------------------------------------------------------------

    @Test
    fun autoRecovery_triggersOnSessionOpen_andRecoversInterruptedSendIntoOutbox() = runBlocking {
        val pendingSend = EcashPendingSendDto(
            requestId = "req_interrupted_1",
            fedId = FED_ID,
            amountGrains = 250_000L,
            feeGrains = 1L,
            changeGrains = 749_999L,
            memo = "bus ticket",
        )
        val backend = StubEcashBackend(
            initialBalance = 749_999L,
            initialPendingSends = mutableListOf(pendingSend),
        )
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)

        container.walletRepository.createWallet(name = "auto-rec", passphrase = null).getOrThrow()

        waitUntil {
            backend.recoverPendingCalls >= 1 &&
                vm.walletUiState.value.ecashState.pendingSends.isEmpty() &&
                vm.walletUiState.value.ecashState.sentTokens.any { it.id == "req_interrupted_1" }
        }

        val ecash = vm.walletUiState.value.ecashState
        assertEquals(1, ecash.sentTokens.size)
        assertTrue(ecash.sentTokens.first().isUnclaimed)
        assertEquals(250_000L, ecash.sentTokens.first().amountGrains)
        assertTrue(
            "Expected banner to mention recovered interrupted send, got: ${ecash.bannerMessage}",
            ecash.bannerMessage?.contains("interrupted send", ignoreCase = true) == true,
        )
        assertFalse(ecash.bannerIsError)
    }

    // -----------------------------------------------------------------------
    // 2. Reclaim flow, already-claimed fallback, check status, dismiss, deduplication
    // -----------------------------------------------------------------------

    @Test
    fun sentToken_reclaimCheckStatusDismissAndDeduplication_workThroughViewModel() = runBlocking {
        val backend = StubEcashBackend(initialBalance = 1_000_000L)
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)
        container.walletRepository.createWallet(name = "sent-flow", passphrase = null).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        // 1. Send eCash -> creates sent_tokens entry without duplicating activity.json
        vm.ecashActions.onOpenSheet(EcashSheetMode.SEND)
        vm.ecashActions.onSendAmountChanged("0.002")
        vm.ecashActions.onSendMemoChanged("espresso")
        vm.ecashActions.onSendSubmit()

        waitUntil { !vm.walletUiState.value.ecashState.sendForm.generatedToken.isNullOrBlank() }
        val sentId = vm.walletUiState.value.ecashState.sendForm.generatedSentId
        assertNotNull(sentId)
        assertEquals(1, vm.walletUiState.value.ecashState.sentTokens.size)
        assertEquals(
            "Sent eCash should appear exactly once in activity (no duplicate with activity.json)",
            1,
            vm.walletUiState.value.ecashState.activity.count { it.title == "Sent eCash" },
        )
        // Coins tab mirrors the exact same tappable sentTokenId
        val coinsSentRow = vm.coinsUiState.value.ecashActivity.single { it.title == "Sent eCash" }
        assertEquals(sentId, coinsSentRow.sentTokenId)
        assertEquals("Unclaimed", coinsSentRow.statusLabel)

        // 2. Open Sent Token Detail from CoinsScreen action
        vm.ecashActions.onDismissSheet()
        vm.coinsActions.onOpenEcashSentToken(sentId!!)
        waitUntil {
            vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.SENT_TOKEN_DETAIL &&
                vm.coinsUiState.value.selectedEcashSentToken?.id == sentId
        }

        // 3. Check Status -> still unclaimed
        vm.coinsActions.onCheckEcashSentTokenStatus(FED_ID)
        waitUntil {
            vm.coinsUiState.value.ecashSentTokenDetail.statusMessage?.contains("Still unclaimed", ignoreCase = true) == true
        }

        // 4. Reclaim to Balance -> balance increases & token state flips to RECLAIMED
        val balanceBeforeReclaim = vm.walletUiState.value.ecashState.totalUnspentGrains
        vm.coinsActions.onReclaimEcashSentToken(sentId)
        waitUntil {
            vm.walletUiState.value.ecashState.sentTokens.first().isReclaimed &&
                vm.walletUiState.value.ecashState.totalUnspentGrains > balanceBeforeReclaim
        }
        assertEquals("Reclaimed", vm.coinsUiState.value.selectedEcashSentToken?.displayStatus)

        // 5. Remove from History (dismissSentToken) -> closes detail sheet & removes record
        vm.coinsActions.onDismissEcashSentTokenHistory(sentId)
        waitUntil {
            vm.walletUiState.value.ecashState.sentTokens.isEmpty() &&
                vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.NONE &&
                vm.coinsUiState.value.selectedEcashSentToken == null
        }

        // 6. Reclaim failure when recipient already claimed -> refreshes state to CLAIMED
        val claimedByOther = EcashSentTokenDto(
            id = "sent_claimed_other",
            fedId = FED_ID,
            treeId = 0,
            leafIndex = 9,
            amountGrains = 100_000L,
            feeGrains = 1L,
            memo = "lunch",
            token = "scashAclaimedbyrecipient",
            createdUnix = 1_750_000_000L,
            state = "UNCLAIMED",
        )
        backend.sentTokens.add(0, claimedByOther)
        backend.reclaimFailsAsAlreadyClaimed = true
        vm.ecashActions.onSyncAll()
        waitUntil { vm.walletUiState.value.ecashState.sentTokens.any { it.id == "sent_claimed_other" } }

        vm.ecashActions.onOpenSentTokenDetail("sent_claimed_other")
        vm.ecashActions.onReclaimSentToken("sent_claimed_other")
        waitUntil {
            vm.walletUiState.value.ecashState.sentTokens.first { it.id == "sent_claimed_other" }.isClaimed &&
                vm.walletUiState.value.ecashState.sentTokenDetail.errorMessage?.contains("already claimed", ignoreCase = true) == true
        }
    }

    // -----------------------------------------------------------------------
    // 3. Send sheet dismiss guard while isProving == true
    // -----------------------------------------------------------------------

    @Test
    fun sendSheet_blocksDismissalWhileProving_andAllowsDismissalAfter() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val backend = StubEcashBackend(
            initialBalance = 1_000_000L,
            sendGate = gate,
        )
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)
        container.walletRepository.createWallet(name = "send-guard", passphrase = null).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        vm.ecashActions.onOpenSheet(EcashSheetMode.SEND)
        vm.ecashActions.onSendAmountChanged("0.001")
        vm.ecashActions.onSendSubmit()

        waitUntil { vm.walletUiState.value.ecashState.sendForm.isProving }

        // While proving, onDismissSheet and onOpenSheet MUST be ignored!
        vm.ecashActions.onDismissSheet()
        vm.ecashActions.onOpenSheet(EcashSheetMode.RECEIVE)
        mainDispatcher.scheduler.runCurrent()
        assertEquals(EcashSheetMode.SEND, vm.walletUiState.value.ecashState.activeSheet)
        assertTrue(vm.walletUiState.value.ecashState.sendForm.isProving)

        // Release proof -> generated token ready, dismissal works again
        gate.complete(Unit)
        waitUntil {
            !vm.walletUiState.value.ecashState.sendForm.isProving &&
                !vm.walletUiState.value.ecashState.sendForm.generatedToken.isNullOrBlank()
        }
        vm.ecashActions.onDismissSheet()
        waitUntil { vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.NONE }
    }

    @Test
    fun sendSheet_composeUi_disablesCloseWhileProving_andShowsReclaimWhenGenerated() {
        var dismissed = false
        var reclaimedId: String? = null
        var proving by mutableStateOf(true)
        var generatedToken by mutableStateOf<String?>(null)
        var generatedSentId by mutableStateOf<String?>(null)

        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = sampleMintUi()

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
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            activeSheet = EcashSheetMode.SEND,
                            sendForm = EcashSendFormUiState(
                                selectedFedId = mint.federationId,
                                amountInput = "0.01",
                                isProving = proving,
                                generatedSentId = generatedSentId,
                                generatedToken = generatedToken,
                                generatedAmountGrains = 1_000_000L,
                                generatedFeeGrains = 1L,
                                generatedChangeGrains = 9_000_000L,
                            ),
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onDismissSheet() {
                            dismissed = true
                        }
                        override fun onReclaimSentToken(sentId: String) {
                            reclaimedId = sentId
                        }
                    },
                )
            }
        }

        // While proving: Close button is disabled and proof wait hint is visible
        composeRule.onNodeWithText("Preparing Payment…").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Close").performClick()
        assertFalse("Close button must not dismiss Send sheet while proving", dismissed)

        // After proving finishes: generated token displays Unclaimed note & Reclaim to Balance button
        proving = false
        generatedSentId = "sent_42"
        generatedToken = "scashAtestgeneratedtokenpayload"
        composeRule.onNodeWithText(
            "Saved under Unclaimed Payments until claimed — you can view or reclaim anytime.",
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Reclaim to Balance")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals("sent_42", reclaimedId)
    }

    // -----------------------------------------------------------------------
    // 4. Non-shared-seed backup warning & FLAG_SECURE enforcement
    // -----------------------------------------------------------------------

    @Test
    fun separateEcashSeed_enforcesFlagSecureAndExportsMnemonicAndClearsOnDismiss() = runBlocking {
        val backend = StubEcashBackend(
            initialBalance = 500_000L,
            exportedMnemonic = separateMnemonic,
        )
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)

        // Create a non-HD legacy wallet (no mnemonicEntropyHex -> usesSharedWalletSeed = false)
        val legacyWallet = WalletData(
            masterSeedHex = "11".repeat(64),
            mnemonicEntropyHex = null,
        )
        container.walletStore.saveWallet("legacy-no-seed", legacyWallet, passphrase = null)
        container.walletRepository.openWallet("legacy-no-seed", passphrase = null).getOrThrow()

        waitUntil {
            vm.walletUiState.value.ecashState.isReady &&
                !vm.walletUiState.value.ecashState.usesSharedWalletSeed
        }

        // Disable global FLAG_SECURE setting first
        vm.nodeActions.onScreenCaptureProtectionChanged(false)
        waitUntil { !vm.requireFlagSecure.value }

        // Opening eCash backup sheet MUST immediately enforce FLAG_SECURE and export 24 words
        vm.ecashActions.onOpenBackupMnemonic()
        waitUntil {
            vm.requireFlagSecure.value &&
                vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.BACKUP_MNEMONIC &&
                vm.walletUiState.value.ecashState.backupMnemonic.words.size == 24
        }
        assertEquals("legal", vm.walletUiState.value.ecashState.backupMnemonic.words.first())
        assertEquals("title", vm.walletUiState.value.ecashState.backupMnemonic.words.last())

        // Dismissing clears words from memory and releases FLAG_SECURE
        vm.ecashActions.onDismissSheet()
        waitUntil {
            !vm.requireFlagSecure.value &&
                vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.NONE &&
                vm.walletUiState.value.ecashState.backupMnemonic.words.isEmpty()
        }
    }

    @Test
    fun separateSeedWarningCard_andBackupSheetReveal_renderCleanly() {
        var openedBackup = false
        var activeSheet by mutableStateOf(EcashSheetMode.NONE)
        val walletSummary = WalletSummaryUi(id = "legacy", name = "Legacy", isActive = true)

        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(
                    state = WalletUiState(
                        activeWallet = walletSummary,
                        wallets = listOf(walletSummary),
                        networkLabel = "MAINNET",
                        layerMode = WalletLayerMode.ECASH,
                        ecashState = EcashUiState(
                            isAvailable = true,
                            isReady = true,
                            usesSharedWalletSeed = false,
                            networkLabel = "MAINNET",
                            activeSheet = activeSheet,
                            backupMnemonic = EcashBackupMnemonicUiState(
                                words = separateMnemonic.split(' '),
                                isLoading = false,
                            ),
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onOpenBackupMnemonic() {
                            openedBackup = true
                            activeSheet = EcashSheetMode.BACKUP_MNEMONIC
                        }
                        override fun onDismissSheet() {
                            activeSheet = EcashSheetMode.NONE
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithText("Separate eCash Backup Phrase").assertIsDisplayed()
        composeRule.onNodeWithText("Back Up eCash Phrase").assertIsDisplayed().performClick()
        assertTrue(openedBackup)

        // Hidden by default until user explicitly reveals
        composeRule.onNodeWithText("Phrase hidden for privacy").assertIsDisplayed()
        composeRule.onNodeWithText("Reveal 24-Word Phrase").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("title").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Hide Phrase").performScrollTo().assertIsDisplayed()
    }

    // -----------------------------------------------------------------------
    // 5. Seed restore feedback with unclaimed outgoing sent tokens
    // -----------------------------------------------------------------------

    @Test
    fun seedRestore_includesUnclaimedSentTokensInStatusAndBanner() = runBlocking {
        val backend = StubEcashBackend(
            initialBalance = 0L,
            restoreUnspentCount = 2,
            restoreUnspentGrains = 300_000L,
            restoreUnclaimedSentCount = 1,
            restoreUnclaimedSentGrains = 150_000L,
        )
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)
        container.walletRepository.createWallet(name = "restore-msg", passphrase = null).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        vm.ecashActions.onOpenFederationDetail(FED_ID)
        vm.ecashActions.onFedDetailRestoreFromSeed()

        waitUntil {
            val status = vm.walletUiState.value.ecashState.fedDetail.statusMessage
            status != null && status.contains("unclaimed sent payment", ignoreCase = true)
        }
        val status = vm.walletUiState.value.ecashState.fedDetail.statusMessage!!
        assertTrue("Should mention restored notes: $status", status.contains("2 note(s)"))
        assertTrue("Should mention unclaimed sent count: $status", status.contains("1 unclaimed sent payment"))
        assertTrue("Should mention Pending Transfers reclaim hint: $status", status.contains("Pending Transfers"))

        // Join + Restore flow also surfaces unclaimed sent tokens in banner
        vm.ecashActions.onOpenSheet(EcashSheetMode.JOIN_FEDERATION)
        vm.ecashActions.onJoinUrlsChanged("https://mint.testnet.example")
        vm.ecashActions.onJoinRestoreToggled(true)
        vm.ecashActions.onJoinFederationSubmit()
        waitUntil {
            vm.walletUiState.value.ecashState.activeSheet == EcashSheetMode.NONE &&
                vm.walletUiState.value.ecashState.bannerMessage?.contains("Joined & restored") == true
        }
        val joinBanner = vm.walletUiState.value.ecashState.bannerMessage!!
        assertTrue("Join+restore banner should mention unclaimed sent payment: $joinBanner", joinBanner.contains("1 unclaimed sent payment"))
    }

    @Test
    fun activityDeduplication_keepsLegacyAndReceivedWhileDroppingDuplicateSent() = runBlocking {
        val trackedSent = EcashSentTokenDto(
            id = "sent_canonical_1",
            fedId = FED_ID,
            treeId = 0,
            leafIndex = 4,
            amountGrains = 200_000L,
            feeGrains = 1L,
            memo = "coffee",
            token = "scashAcanonical1",
            createdUnix = 1_750_000_000L,
            state = "CLAIMED",
        )
        val backend = StubEcashBackend(
            initialBalance = 800_000L,
            sentTokens = mutableListOf(trackedSent),
        )
        val (container, vm) = createEnv(backend)
        container.initialize(seedDefaultNodeIfEmpty = false)
        container.walletRepository.createWallet(name = "dedup-wallet", passphrase = null).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        // Seed activity.json with: 1 duplicate SENT (matches sent_canonical_1), 1 older legacy SENT, and 1 RECEIVED
        val wallet = container.walletRepository.state.value.activeWallet!!
        val seedSource = wallet.mnemonicEntropyHex ?: wallet.masterSeedHex
        val fp = HexCodec.encode(Blake3.hash("scruple-android-ecash-dir-v1:$seedSource".toByteArray(Charsets.UTF_8))).take(12)
        val ecashBaseDir = tempFolder.root.listFiles()!!.first { it.isDirectory && it.name.startsWith("ecash_") }
        val actFile = File(File(File(ecashBaseDir, "dedup-wallet_$fp"), "mainnet"), "activity.json")
        actFile.parentFile?.mkdirs()
        actFile.writeText(
            """[
              {"id":"dup_sent","kind":"SENT","fed_id":"$FED_ID","amount_grains":200000,"fee_grains":1,"memo":"coffee","timestamp_ms":1750000000000,"sent_id":"sent_canonical_1"},
              {"id":"legacy_sent","kind":"SENT","fed_id":"$FED_ID","amount_grains":99000,"fee_grains":1,"memo":"old tx","timestamp_ms":1740000000000},
              {"id":"recv_1","kind":"RECEIVED","fed_id":"$FED_ID","amount_grains":500000,"fee_grains":0,"memo":"refund","timestamp_ms":1750000100000}
            ]""",
        )
        // Re-open eCash session so activity.json is loaded
        container.ecashRepository.close()
        container.ecashRepository.syncWithWalletSession("dedup-wallet", wallet, null, Network.MAINNET).getOrThrow()

        waitUntil { vm.walletUiState.value.ecashState.activity.size == 3 }
        val activity = vm.walletUiState.value.ecashState.activity
        assertEquals(3, activity.size)
        assertEquals(2, activity.count { it.title == "Sent eCash" })
        assertEquals(1, activity.count { it.sentTokenId == "sent_canonical_1" })
        assertEquals(1, activity.count { it.id == "legacy_sent" && it.sentTokenId == null })
        assertEquals(1, activity.count { it.id == "recv_1" && it.title == "Received eCash" })
    }

    // -----------------------------------------------------------------------
    // 6. RemoveMintConfirmDialog hardening & explicit confirmation checkbox
    // -----------------------------------------------------------------------

    @Test
    fun removeMintDialog_showsUnclaimedSendsAndPendingSends_andRequiresExplicitCheckbox() {
        var confirmedRemove = false
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = sampleMintUi(
            pendingSendGrains = 40_000_000L,
            unclaimedSentGrains = 75_000_000L,
        )
        val pendingDeposit = EcashMintQuoteItemUi(
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            quoteId = "mq_1",
            address = "txsl1z" + "q".repeat(58),
            amountGrains = 100_000_000L,
            creditedGrains = 0L,
            confirmations = 2L,
            requiredConfirmations = 6L,
            state = "SEEN_MEMPOOL",
            l1Txid = null,
        )
        val pendingSend = EcashPendingSendItemUi(
            requestId = "ps_1",
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            amountGrains = 40_000_000L,
            feeGrains = 1L,
            changeGrains = 10_000_000L,
            memo = "stuck send",
        )
        val unclaimedSent = EcashSentTokenItemUi(
            id = "st_1",
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            treeId = 0,
            leafIndex = 3,
            amountGrains = 75_000_000L,
            feeGrains = 1L,
            memo = "dinner",
            token = "scashAunclaimedtoken",
            createdUnix = 1_750_000_000L,
            createdLabel = "Today",
            state = "UNCLAIMED",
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
                            totalPendingSendGrains = mint.pendingSendGrains,
                            totalUnclaimedSentGrains = mint.unclaimedSentGrains,
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            mintQuotes = listOf(pendingDeposit),
                            pendingSends = listOf(pendingSend),
                            sentTokens = listOf(unclaimedSent),
                            removeFederationTargetId = mint.federationId,
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onConfirmRemoveFederation() {
                            confirmedRemove = true
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithText("Remove 'mint.testnet.example'?").assertIsDisplayed()
        composeRule.onNodeWithText("1 pending deposit (℈1.00 XSL)").assertIsDisplayed()
        composeRule.onNodeWithText("1 interrupted pending send (℈0.4 XSL)").assertIsDisplayed()
        composeRule.onNodeWithText("1 unclaimed sent payment (℈0.75 XSL)").assertIsDisplayed()
        composeRule.onNodeWithText(
            "require the quote ID and are NOT automatically discovered from your 24-word backup phrase alone",
            substring = true,
        ).assertIsDisplayed()

        // Destructive button MUST stay disabled until checkbox is checked
        composeRule.onNodeWithText("Remove Mint").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(
            "I understand removing this mint deletes local deposit quotes and pending send records",
        ).assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Remove Mint").assertIsEnabled().performClick()
        assertTrue(confirmedRemove)
    }

    @Test
    fun removeMintDialog_withoutUnclaimedDepositsOrSends_enablesRemoveWithoutCheckbox() {
        var confirmedRemove = false
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = sampleMintUi()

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
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            removeFederationTargetId = mint.federationId,
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onConfirmRemoveFederation() {
                            confirmedRemove = true
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithText("Available balance: ℈2.5 XSL").assertIsDisplayed()
        composeRule.onNodeWithText(
            "I understand removing this mint deletes local deposit quotes and pending send records",
        ).assertDoesNotExist()
        composeRule.onNodeWithText("Remove Mint").assertIsDisplayed().assertIsEnabled().performClick()
        assertTrue(confirmedRemove)
    }

    // -----------------------------------------------------------------------
    // 7. Pending Transfers UI & CoinsScreen tappable Sent eCash row
    // -----------------------------------------------------------------------

    @Test
    fun ecashTab_showsPendingSendRecoverAndUnclaimedSentOutbox_andCoinsTabOpensDetailSheet() {
        var recoverClicked = false
        var openedFromEcash: String? = null
        val walletSummary = WalletSummaryUi(id = "primary", name = "Primary", isActive = true)
        val mint = sampleMintUi(
            pendingSendGrains = 25_000_000L,
            unclaimedSentGrains = 50_000_000L,
        )
        val pendingSend = EcashPendingSendItemUi(
            requestId = "ps_row",
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            amountGrains = 25_000_000L,
            memo = "interrupted coffee",
        )
        val unclaimedSent = EcashSentTokenItemUi(
            id = "st_row",
            fedId = mint.federationId,
            fedDisplayName = mint.displayName,
            treeId = 0,
            leafIndex = 2,
            amountGrains = 50_000_000L,
            memo = "tea",
            token = "scashAoutboxtoken",
            createdUnix = 1_750_000_000L,
            createdLabel = "Today",
            state = "UNCLAIMED",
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
                            totalPendingSendGrains = mint.pendingSendGrains,
                            totalUnclaimedSentGrains = mint.unclaimedSentGrains,
                            federations = listOf(mint),
                            selectedFederationId = mint.federationId,
                            pendingSends = listOf(pendingSend),
                            sentTokens = listOf(unclaimedSent),
                        ),
                    ),
                    ecashActions = object : EcashActions {
                        override fun onRecoverPending() {
                            recoverClicked = true
                        }
                        override fun onOpenSentTokenDetail(sentId: String) {
                            openedFromEcash = sentId
                        }
                    },
                )
            }
        }

        // Pending card pills show pending_send_grains & unclaimed_sent_grains
        composeRule.onNodeWithText("Interrupted send ℈0.25").assertIsDisplayed()
        composeRule.onNodeWithText("Unclaimed sent ℈0.5").assertIsDisplayed()

        // Scroll to Pending Transfers rows
        composeRule.onNode(hasScrollToIndexAction())
            .performScrollToNode(hasText("Resume / Recover Pending"))
        composeRule.onNodeWithText("Resume / Recover Pending").assertIsDisplayed().performClick()
        assertTrue(recoverClicked)

        composeRule.onNode(hasScrollToIndexAction())
            .performScrollToNode(hasText("View Code"))
        composeRule.onNodeWithText("View Code").assertIsDisplayed().performClick()
        assertEquals("st_row", openedFromEcash)
    }

    @Test
    fun coinsScreen_tappableSentEcashRow_opensSentTokenDetailModal() {
        var selectedToken by mutableStateOf<EcashSentTokenItemUi?>(null)
        var reclaimedId: String? = null
        val sentToken = EcashSentTokenItemUi(
            id = "sent_from_coins",
            fedId = FED_ID,
            fedDisplayName = "mint.testnet.example",
            treeId = 0,
            leafIndex = 5,
            amountGrains = 100_000_000L,
            feeGrains = 1L,
            memo = "lunch",
            token = "scashAcoinssenttoken123",
            createdUnix = 1_750_000_000L,
            createdLabel = "Today",
            state = "UNCLAIMED",
        )
        val activityItem = EcashActivityItemUi(
            id = "sent_sent_from_coins",
            title = "Sent eCash",
            subtitle = "lunch · mint.testnet.example · Today",
            netAmountGrains = -100_000_000L,
            statusLabel = "Unclaimed",
            statusTone = StatusTone.WARNING,
            isPending = true,
            mintName = "mint.testnet.example",
            sentTokenId = sentToken.id,
        )

        composeRule.setContent {
            ScrupleTheme {
                CoinsScreen(
                    state = CoinsUiState(
                        walletOpen = true,
                        activeSegment = CoinsSegment.ACTIVITY,
                        ecashActivity = listOf(activityItem),
                        selectedEcashSentToken = selectedToken,
                        ecashSentTokenDetail = EcashSentTokenDetailUiState(sentId = selectedToken?.id),
                    ),
                    actions = object : CoinsActions {
                        override fun onOpenEcashSentToken(sentId: String) {
                            if (sentId == sentToken.id) selectedToken = sentToken
                        }
                        override fun onDismissEcashSentToken() {
                            selectedToken = null
                        }
                        override fun onReclaimEcashSentToken(sentId: String) {
                            reclaimedId = sentId
                        }
                    },
                )
            }
        }

        // Tap the Sent eCash row in Coins -> Activity
        composeRule.onNodeWithText("Sent eCash").assertIsDisplayed().performClick()
        assertEquals(sentToken.id, selectedToken?.id)

        // Modal displays QR code, monospace scashA token, Copy, Share, Check Status, Reclaim
        composeRule.onNodeWithText("scashAcoinssenttoken123").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Copy Code").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Share").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Check Status").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Reclaim to Balance").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(sentToken.id, reclaimedId)
    }

    // -----------------------------------------------------------------------
    // Helpers & Stubs
    // -----------------------------------------------------------------------

    private fun sampleMintUi(
        pendingSendGrains: Long = 0L,
        unclaimedSentGrains: Long = 0L,
    ): EcashFederationItemUi = EcashFederationItemUi(
        federationId = FED_ID,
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
        pendingSendGrains = pendingSendGrains,
        pendingMeltGrains = 0L,
        pendingChangeGrains = 0L,
        pendingWithdrawalGrains = 0L,
        unclaimedSentGrains = unclaimedSentGrains,
        unspentNoteCount = 2,
        softBalanceCapGrains = 10_000_000_000L,
        isSelected = true,
    )

    companion object {
        private const val FED_ID = "aa11bb22cc33dd44ee55ff6677889900aa11bb22cc33dd44ee55ff6677889900"
    }

    private class StubEcashBackend(
        initialBalance: Long = 0L,
        val initialPendingSends: MutableList<EcashPendingSendDto> = mutableListOf(),
        val sentTokens: MutableList<EcashSentTokenDto> = mutableListOf(),
        private val exportedMnemonic: String = "",
        private val sendGate: CompletableDeferred<Unit>? = null,
        private val restoreUnspentCount: Int = 0,
        private val restoreUnspentGrains: Long = 0L,
        private val restoreUnclaimedSentCount: Int = 0,
        private val restoreUnclaimedSentGrains: Long = 0L,
    ) : EcashBackend {
        override val isAvailable: Boolean = true
        var balance: Long = initialBalance
        var recoverPendingCalls: Int = 0
        var reclaimFailsAsAlreadyClaimed: Boolean = false
        private var network: String = "mainnet"
        private var sendSeq: Int = 0

        private fun snapshot(): EcashSnapshotDto {
            val pendingSendSum = initialPendingSends.sumOf { it.amountGrains }
            val unclaimedSum = sentTokens.filter { it.isUnclaimed }.sumOf { it.amountGrains }
            val fed = EcashFederationDto(
                federationId = FED_ID,
                network = network,
                guardianUrls = listOf("https://mint.testnet.example"),
                guardianNames = listOf("guardian-0"),
                unspentGrains = balance,
                pendingSendGrains = pendingSendSum,
                unclaimedSentGrains = unclaimedSum,
                unspentNoteCount = if (balance > 0L) 1 else 0,
            )
            return EcashSnapshotDto(
                network = network,
                sqisignPubkeyHex = "aa".repeat(83),
                totalUnspentGrains = balance,
                totalPendingSendGrains = pendingSendSum,
                totalUnclaimedSentGrains = unclaimedSum,
                federations = listOf(fed),
                pendingSends = initialPendingSends.toList(),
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
            return snapshot()
        }

        override fun close() {}
        override fun getSnapshot(): EcashSnapshotDto = snapshot()
        override fun rekeyPassphrase(walletDir: String, oldPassphrase: String?, newPassphrase: String?) {}
        override fun joinFederation(urls: List<String>, softCapGrains: Long?): EcashJoinResultDto =
            EcashJoinResultDto(FED_ID, snapshot())
        override fun removeFederation(fedIdHex: String): EcashSnapshotDto = EcashSnapshotDto(network = network)
        override fun setSoftBalanceCap(fedIdHex: String, capGrains: Long): EcashSnapshotDto = snapshot()
        override fun syncFederation(fedIdHex: String): EcashSyncFederationResultDto =
            EcashSyncFederationResultDto(federationId = fedIdHex, snapshot = snapshot())
        override fun mintQuote(fedIdHex: String, amountGrains: Long): EcashMintQuoteResultDto =
            EcashMintQuoteResultDto(
                EcashMintQuoteDto(fedIdHex, "q1", "xsl1p" + "q".repeat(58), amountGrains),
                snapshot(),
            )
        override fun pollMintQuote(fedIdHex: String, quoteId: String): EcashMintQuoteResultDto =
            mintQuote(fedIdHex, 10_000L)
        override fun mintClaim(fedIdHex: String, quoteId: String): EcashMintClaimResultDto =
            EcashMintClaimResultDto(fedIdHex, quoteId, 10_000L, 0, 1, snapshot())

        override fun send(fedIdHex: String, amountGrains: Long, memo: String): EcashSendResultDto {
            sendGate?.let { gate -> runBlocking { gate.await() } }
            sendSeq++
            val sentId = "sent_$sendSeq"
            val fee = 1L
            balance = (balance - amountGrains - fee).coerceAtLeast(0L)
            val token = "scashAstubtoken$sentId"
            sentTokens.add(
                0,
                EcashSentTokenDto(
                    id = sentId,
                    fedId = fedIdHex,
                    treeId = 0,
                    leafIndex = sendSeq,
                    amountGrains = amountGrains,
                    feeGrains = fee,
                    memo = memo,
                    token = token,
                    createdUnix = 1_750_000_000L + sendSeq,
                    state = "UNCLAIMED",
                ),
            )
            return EcashSendResultDto(
                sentId = sentId,
                token = token,
                amountGrains = amountGrains,
                feeGrains = fee,
                changeGrains = balance,
                snapshot = snapshot(),
            )
        }

        override fun receive(tokenStr: String): EcashReceiveResultDto =
            EcashReceiveResultDto(FED_ID, 50_000L, 0, 1, snapshot())

        override fun melt(
            fedIdHex: String,
            address: String,
            amountGrains: Long,
            speed: EcashMeltSpeed,
            useRefundNote: Boolean,
        ): EcashMeltSubmitResultDto = EcashMeltSubmitResultDto(
            quoteId = "m1",
            requestId = "mr1",
            address = address,
            amountGrains = amountGrains,
            feeReserveGrains = 5_000L,
            changeGrains = 0L,
            state = "PENDING",
            snapshot = snapshot(),
        )

        override fun pollMelt(fedIdHex: String, quoteId: String): EcashMeltPollResultDto =
            EcashMeltPollResultDto(quoteId, "xsl1p" + "q".repeat(58), 50_000L, 5_000L, "CONFIRMED", snapshot = snapshot())

        override fun restoreFederation(fedIdHex: String, gapLimit: Int): EcashRestoreResultDto {
            balance += restoreUnspentGrains
            return EcashRestoreResultDto(
                federationId = fedIdHex,
                treesScanned = listOf(0),
                totalHintsFound = restoreUnspentCount + restoreUnclaimedSentCount,
                unspentNotesRestored = restoreUnspentCount,
                restoredBalanceGrains = restoreUnspentGrains,
                unclaimedSentTokensRestored = restoreUnclaimedSentCount,
                unclaimedSentGrains = restoreUnclaimedSentGrains,
                snapshot = snapshot(),
            )
        }

        override fun migrateRetiredNotes(fedIdHex: String): EcashMigrateResultDto =
            EcashMigrateResultDto(fedIdHex, 0, snapshot())

        override fun decodeTokenPreview(tokenStr: String): EcashTokenPreviewDto =
            EcashTokenPreviewDto(fedId = FED_ID, totalAmountGrains = 50_000L)

        override fun recoverPending(): EcashRecoverPendingResultDto {
            recoverPendingCalls++
            val recovered = initialPendingSends.map { ps ->
                val tok = "scashArecovered_${ps.requestId}"
                sentTokens.add(
                    0,
                    EcashSentTokenDto(
                        id = ps.requestId,
                        fedId = ps.fedId,
                        treeId = 0,
                        leafIndex = 7,
                        amountGrains = ps.amountGrains,
                        feeGrains = ps.feeGrains,
                        memo = ps.memo,
                        token = tok,
                        createdUnix = 1_750_000_100L,
                        state = "UNCLAIMED",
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
            initialPendingSends.clear()
            return EcashRecoverPendingResultDto(
                recoveredSends = recovered,
                snapshot = snapshot(),
            )
        }

        override fun reclaimSentToken(sentId: String): EcashReclaimResultDto {
            val idx = sentTokens.indexOfFirst { it.id == sentId }
            require(idx >= 0) { "Sent payment not found" }
            val current = sentTokens[idx]
            if (reclaimFailsAsAlreadyClaimed) {
                sentTokens[idx] = current.copy(state = "CLAIMED")
                throw IllegalStateException("Payment was already claimed by recipient")
            }
            val reclaimedGrains = (current.amountGrains - 1L).coerceAtLeast(1L)
            balance += reclaimedGrains
            sentTokens[idx] = current.copy(state = "RECLAIMED")
            return EcashReclaimResultDto(
                fedId = current.fedId,
                sentId = sentId,
                amountGrains = reclaimedGrains,
                treeId = 0,
                leafIndex = 99,
                snapshot = snapshot(),
            )
        }

        override fun dismissSentToken(sentId: String): EcashSnapshotDto {
            val idx = sentTokens.indexOfFirst { it.id == sentId }
            if (idx >= 0) {
                require(sentTokens[idx].isTerminal) { "Cannot dismiss unclaimed sent token" }
                sentTokens.removeAt(idx)
            }
            return snapshot()
        }

        override fun exportMnemonic(): String = exportedMnemonic
    }

    private object TestSqisignBackend : SqisignBackend {
        override fun isAvailable(): Boolean = true

        override fun keypairFromSeed32(seed32: ByteArray): Pair<ByteArray, ByteArray> {
            val pk = ByteArray(ScrupleConstants.PK_LEN)
            val sk = ByteArray(ScrupleConstants.SK_LEN)
            val h1 = Blake3.domainHash("fake-pk-1", seed32)
            val h2 = Blake3.domainHash("fake-pk-2", seed32)
            val h3 = Blake3.domainHash("fake-pk-3", seed32)
            System.arraycopy(h1, 0, pk, 0, 32)
            System.arraycopy(h2, 0, pk, 32, 32)
            System.arraycopy(h3, 0, pk, 64, 19)
            System.arraycopy(pk, 0, sk, 0, pk.size)
            System.arraycopy(seed32, 0, sk, pk.size, 32)
            return pk to sk
        }

        override fun sign(secretKey: ByteArray, message: ByteArray): ByteArray {
            val pk = secretKey.copyOfRange(0, ScrupleConstants.PK_LEN)
            val tag = Blake3.domainHash("fake-sig", pk, message)
            return ByteArray(ScrupleConstants.SIG_LEN).also { sig ->
                System.arraycopy(tag, 0, sig, 0, 32)
            }
        }

        override fun verify(pubkey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
            if (pubkey.size != ScrupleConstants.PK_LEN || signature.size != ScrupleConstants.SIG_LEN) return false
            val expected = Blake3.domainHash("fake-sig", pubkey, message)
            return signature.copyOfRange(0, 32).contentEquals(expected)
        }
    }

    private class DummyHasher : RandomXHasher {
        override var isFullMemory: Boolean = false
            private set
        override val isJitActive: Boolean = true
        override var currentSeedHash: ByteArray? = null
            private set

        override fun initForSeed(seedHash: ByteArray, fullMemory: Boolean) {
            currentSeedHash = seedHash.copyOf()
            isFullMemory = fullMemory
        }

        override fun hash(input: ByteArray): ByteArray = ByteArray(32)
        override fun close() {}
    }
}
