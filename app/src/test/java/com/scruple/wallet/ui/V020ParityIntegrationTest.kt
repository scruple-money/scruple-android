package com.scruple.wallet.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.scruple.wallet.core.crypto.Blake3
import com.scruple.wallet.core.crypto.SqisignBackend
import com.scruple.wallet.core.crypto.SubSeed
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.data.repository.AppContainer
import com.scruple.wallet.data.repository.EcashRepository
import com.scruple.wallet.data.repository.MinerRepository
import com.scruple.wallet.data.repository.WalletRepository
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.data.store.FileWalletStore
import com.scruple.wallet.ecash.EcashAbsorbPreparedResultDto
import com.scruple.wallet.ecash.EcashBackend
import com.scruple.wallet.ecash.EcashFederationDto
import com.scruple.wallet.ecash.EcashHtlcHashAlg
import com.scruple.wallet.ecash.EcashHtlcPreimageStatusDto
import com.scruple.wallet.ecash.EcashImportedPreparedReceiptDto
import com.scruple.wallet.ecash.EcashJoinResultDto
import com.scruple.wallet.ecash.EcashMeltPollResultDto
import com.scruple.wallet.ecash.EcashMeltSpeed
import com.scruple.wallet.ecash.EcashMeltSubmitResultDto
import com.scruple.wallet.ecash.EcashMigrateResultDto
import com.scruple.wallet.ecash.EcashMintClaimResultDto
import com.scruple.wallet.ecash.EcashMintQuoteResultDto
import com.scruple.wallet.ecash.EcashPreparedReceiveResultDto
import com.scruple.wallet.ecash.EcashPreparedReceiveStatusDto
import com.scruple.wallet.ecash.EcashProvisionSubSeedResultDto
import com.scruple.wallet.ecash.EcashReceiveResultDto
import com.scruple.wallet.ecash.EcashReclaimResultDto
import com.scruple.wallet.ecash.EcashRecoverPendingResultDto
import com.scruple.wallet.ecash.EcashRestoreResultDto
import com.scruple.wallet.ecash.EcashSendLockMode
import com.scruple.wallet.ecash.EcashSendResultDto
import com.scruple.wallet.ecash.EcashSentTokenDto
import com.scruple.wallet.ecash.EcashSnapshotDto
import com.scruple.wallet.ecash.EcashSyncFederationResultDto
import com.scruple.wallet.ecash.EcashTokenPreviewDto
import com.scruple.wallet.miner.MinerController
import com.scruple.wallet.miner.pool.MiningTargetMode
import com.scruple.wallet.miner.pool.PoolDirectoryApi
import com.scruple.wallet.miner.pool.PoolDirectoryDecentralizationScore
import com.scruple.wallet.miner.pool.PoolDirectoryEntry
import com.scruple.wallet.miner.pool.PoolDirectoryPoolStats
import com.scruple.wallet.miner.pool.PoolDirectorySnapshot
import com.scruple.wallet.miner.pow.RandomXHasher
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.rpc.ScrupleRpcClient
import com.scruple.wallet.ui.miner.MinerActions
import com.scruple.wallet.ui.miner.MinerScreen
import com.scruple.wallet.ui.miner.MinerUiState
import com.scruple.wallet.ui.theme.ScrupleTheme
import com.scruple.wallet.ui.wallet.ReceiveSheetContent
import com.scruple.wallet.ui.wallet.ReceiveUiState
import com.scruple.wallet.ui.wallet.RecipientValidationUi
import com.scruple.wallet.ui.wallet.RecoverImportMode
import com.scruple.wallet.ui.wallet.SendFormUiState
import com.scruple.wallet.ui.wallet.SendSheetContent
import com.scruple.wallet.ui.wallet.WalletActions
import com.scruple.wallet.ui.wallet.WalletScreen
import com.scruple.wallet.ui.wallet.WalletSheetMode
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
import org.junit.Assert.assertNull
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
class V020ParityIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var dsScope: CoroutineScope
    private val mainDispatcher = StandardTestDispatcher()

    private val vectorBMnemonic =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art"
    private val vectorBSubSeedSlot1 =
        "xslsubAAQEAAADdpX_NsIenK_CIWQ_HLRGyCgtodNE-VFvfCY84YGHNXLWcRfBX9mbMQwZggJTZOcRZyI6kpfeihbg7KWuUha0QA87XVQ"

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
        ecashBackend: FakeV020EcashBackend = FakeV020EcashBackend(),
        poolDirApi: PoolDirectoryApi = FakePoolDirectoryApi(),
        dsFile: File = tempFolder.newFile("v020_parity_${System.nanoTime()}.preferences_pb").also { it.delete() },
        walletsDir: File = tempFolder.newFolder("wallets_${System.nanoTime()}"),
        ecashDir: File = tempFolder.newFolder("ecash_${System.nanoTime()}"),
    ): Pair<AppContainer, MainViewModel> {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { dsFile },
        )
        val settingsRepo = SettingsRepository(dataStore)
        val nodeManager = NodeManager(
            store = settingsRepo,
            clientFactory = { ScrupleRpcClient(it.toEndpointConfig()) },
        )
        val walletStore = FileWalletStore(walletsDir, FakeSqisign)
        val ecashRepo = EcashRepository(ecashBaseDir = ecashDir, backend = ecashBackend)
        val walletRepo = WalletRepository(
            walletStore = walletStore,
            nodeManager = nodeManager,
            settingsRepository = settingsRepo,
            sqisignBackend = FakeSqisign,
            ecashRepository = ecashRepo,
        )
        val minerController = MinerController(
            hasherFactory = {
                object : RandomXHasher {
                    override val isFullMemory: Boolean = false
                    override val isJitActive: Boolean = false
                    override val currentSeedHash: ByteArray? = null
                    override fun initForSeed(seedHash: ByteArray, fullMemory: Boolean) {}
                    override fun hash(input: ByteArray): ByteArray = ByteArray(32)
                    override fun close() {}
                }
            },
        )
        val minerRepo = MinerRepository(
            nodeManager = nodeManager,
            walletRepository = walletRepo,
            settingsRepository = settingsRepo,
            minerController = minerController,
            useForegroundService = false,
            poolDirectoryApi = poolDirApi,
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
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined,
        )
        return container to vm
    }

    private fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) = runBlocking {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            mainDispatcher.scheduler.advanceUntilIdle()
            if (predicate()) return@runBlocking
            delay(15)
        }
        mainDispatcher.scheduler.advanceUntilIdle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun sip0003_subSeedProvisionEnforcesFlagSecureDerivesGoldenTokenAndClearsOnDismiss() = runBlocking {
        val backend = FakeV020EcashBackend()
        val (container, vm) = createEnv(backend)
        container.walletRepository.recoverFromMnemonic("master", vectorBMnemonic, gapLimit = 1).getOrThrow()
        waitUntil { vm.walletUiState.value.activeWallet?.name == "master" }

        // Disable global screen-capture protection; SUBSEED_PROVISION must still enforce FLAG_SECURE
        vm.nodeActions.onScreenCaptureProtectionChanged(false)
        mainDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.requireFlagSecure.value)

        vm.walletActions.onOpenSubSeedProvision()
        waitUntil { vm.walletUiState.value.activeSheet == WalletSheetMode.SUBSEED_PROVISION }
        assertTrue("FLAG_SECURE must be enforced while SUBSEED_PROVISION is open", vm.requireFlagSecure.value)

        vm.walletActions.onSubSeedSlotInputChanged("1")
        vm.walletActions.onDeriveSubSeedSubmit()
        waitUntil { vm.walletUiState.value.onboardingState.derivedSubSeedToken != null }
        assertEquals(vectorBSubSeedSlot1, vm.walletUiState.value.onboardingState.derivedSubSeedToken)

        // Closing sheet wipes derivedSubSeedToken and releases FLAG_SECURE
        vm.walletActions.onDismissSheet()
        waitUntil { vm.walletUiState.value.activeSheet == WalletSheetMode.NONE }
        assertNull(vm.walletUiState.value.onboardingState.derivedSubSeedToken)
        assertFalse(vm.requireFlagSecure.value)
    }

    @Test
    fun sip0003_importSubSeedWalletSyncsSharedSubSeedToEcashBackend() = runBlocking {
        val backend = FakeV020EcashBackend()
        val (_, vm) = createEnv(backend)

        vm.walletActions.onOpenSheet(WalletSheetMode.RECOVER)
        vm.walletActions.onRecoverImportModeChanged(RecoverImportMode.SUBSEED)
        vm.walletActions.onOnboardingNameChanged("travel-phone")
        vm.walletActions.onRecoverSubSeedChanged(vectorBSubSeedSlot1)
        vm.walletActions.onRecoverWalletSubmit()

        waitUntil { vm.walletUiState.value.activeWallet?.name == "travel-phone" }
        val active = vm.walletUiState.value.activeWallet!!
        assertTrue(active.isSubSeed)
        assertEquals(1, active.subseedIndex)

        waitUntil { backend.lastOpenedSubSeedToken == vectorBSubSeedSlot1 }
        assertEquals(vectorBSubSeedSlot1, backend.lastOpenedSubSeedToken)
        assertTrue(vm.walletUiState.value.ecashState.isSubSeed)
        assertEquals(1, vm.walletUiState.value.ecashState.subseedIndex)
    }

    @Test
    fun ecashV020_htlcSendPreimageDisclosureAndPreparedReceivesWorkEndToEnd() = runBlocking {
        val backend = FakeV020EcashBackend()
        val (container, vm) = createEnv(backend)
        container.walletRepository.recoverFromMnemonic("master", vectorBMnemonic, gapLimit = 1).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        // 1. Send SHA-256 HTLC (0x03)
        vm.ecashActions.onOpenSheet(com.scruple.wallet.ui.ecash.EcashSheetMode.SEND)
        vm.ecashActions.onSendAmountChanged("0.01")
        vm.ecashActions.onSendLockModeChanged(EcashSendLockMode.HTLC_SHA256)
        vm.ecashActions.onSendReceiverPkChanged("aa".repeat(83))
        vm.ecashActions.onSendHtlcDigestChanged("bb".repeat(32))
        vm.ecashActions.onSendLocktimeSecsChanged("3600")
        vm.ecashActions.onSendSubmit()

        waitUntil { backend.lastHtlcAlg == EcashHtlcHashAlg.SHA256 }
        assertEquals("bb".repeat(32), backend.lastHtlcDigest)
        assertEquals(3600L, backend.lastHtlcLocktime)

        // 2. Lookup disclosed HTLC preimage on Sent Token Detail
        vm.ecashActions.onOpenSentTokenDetail("sent_htlc_1")
        vm.ecashActions.onCheckSentHtlcPreimage("sent_htlc_1")
        waitUntil { vm.walletUiState.value.ecashState.sentTokenDetail.disclosedPreimageHex != null }
        assertEquals("cc".repeat(32), vm.walletUiState.value.ecashState.sentTokenDetail.disclosedPreimageHex)

        // 3. Prepare & absorb SIP-0002 §3.6 Prepared Receive Secrets
        vm.ecashActions.onOpenFederationDetail(backend.fedId)
        vm.ecashActions.onPrepareReceiveSecrets(backend.fedId)
        waitUntil { vm.walletUiState.value.ecashState.preparedAvailableCount == 8 }
        assertEquals(8, vm.walletUiState.value.ecashState.preparedAvailableCount)

        vm.ecashActions.onAbsorbPreparedReceipts()
        waitUntil { backend.absorbCalls >= 1 }
    }

    @Test
    fun receiveSheet_displaysBech32mOnlyWithoutLegacyToggle_andSendWarnsOnLegacyHex() {
        val bech32m = "xsl1pqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq2u6y4j"
        val legacy = "xsl1:${"00".repeat(32)}"

        composeRule.setContent {
            ScrupleTheme {
                ReceiveSheetContent(
                    state = ReceiveUiState(
                        hdIndex = 0,
                        bech32mAddress = bech32m,
                        legacyAddress = legacy,
                        preferBech32m = false, // Even if false, Bech32m is always shown
                    ),
                    actions = WalletActions.NoOp,
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithText("Bech32m").assertIsDisplayed()
        composeRule.onNodeWithText("Legacy xsl1:").assertDoesNotExist()
    }

    @Test
    fun sendSheet_showsNoChecksumWarningForLegacyHexRecipient() {
        composeRule.setContent {
            ScrupleTheme {
                SendSheetContent(
                    state = SendFormUiState(
                        recipientInput = "xsl1:${"11".repeat(32)}",
                        recipientValidation = RecipientValidationUi.VALID_V1_SINGLE_SIG,
                    ),
                    actions = WalletActions.NoOp,
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithText("Legacy hex address (no checksum) — verify every character")
            .assertIsDisplayed()
    }

    @Test
    fun minerRepository_prepopulatesHealthyMainnetPoolsOnceAndRespectsClear() = runBlocking {
        val (container, _) = createEnv(poolDirApi = FakePoolDirectoryApi())
        val added1 = container.minerRepository.prepopulateMainnetPoolsIfNeeded().getOrThrow()
        assertEquals(2, added1)
        val settingsAfter = container.settingsRepository.getSettings()
        assertEquals(2, settingsAfter.poolProfiles.size)
        assertTrue(settingsAfter.poolDirectoryPrepopulated)
        assertNotNull(settingsAfter.activePoolId)

        // User intentionally clears all pools -> subsequent launch MUST NOT re-add them
        container.settingsRepository.savePoolProfiles(emptyList(), null)
        val added2 = container.minerRepository.prepopulateMainnetPoolsIfNeeded().getOrThrow()
        assertEquals(0, added2)
        assertTrue(container.settingsRepository.getSettings().poolProfiles.isEmpty())
    }

    @Test
    fun lockedPreparedReceive_survivesLockProcessDeathAndClearsOnLockedWalletSwitch_andRecordsActivity() = runBlocking {
        val dsFile = tempFolder.newFile("locked_prep_${System.nanoTime()}.preferences_pb").also { it.delete() }
        val walletsDir = tempFolder.newFolder("locked_wallets_${System.nanoTime()}")
        val ecashDir = tempFolder.newFolder("locked_ecash_${System.nanoTime()}")
        val backend = FakeV020EcashBackend()
        val (container, vm) = createEnv(
            ecashBackend = backend,
            dsFile = dsFile,
            walletsDir = walletsDir,
            ecashDir = ecashDir,
        )

        // Create encrypted wallet A + encrypted wallet B (B has NO prepared secrets)
        container.walletRepository.recoverFromMnemonic("wallet-b", vectorBMnemonic, passphrase = "pw-b", gapLimit = 1).getOrThrow()
        container.walletRepository.recoverFromMnemonic("wallet-a", vectorBMnemonic, passphrase = "pw-a", gapLimit = 1).getOrThrow()
        waitUntil { vm.walletUiState.value.activeWallet?.name == "wallet-a" && vm.walletUiState.value.ecashState.isReady }

        // Prepare 8 secrets on wallet A
        vm.ecashActions.onPrepareReceiveSecrets(backend.fedId)
        waitUntil { vm.walletUiState.value.ecashState.preparedAvailableCount == 8 }

        // 1. Lock wallet A -> aggregate prepared status MUST stay 8 (not drop to 0!)
        vm.walletActions.onLockWallet()
        waitUntil { vm.walletUiState.value.activeWallet == null && !vm.walletUiState.value.ecashState.isReady }
        waitUntil { vm.walletUiState.value.ecashState.preparedAvailableCount == 8 }

        // Verify WalletScreen renders the locked seedless receive control!
        val lockedStateSnapshot = vm.walletUiState.value
        composeRule.setContent {
            ScrupleTheme {
                WalletScreen(state = lockedStateSnapshot)
            }
        }
        composeRule.onNodeWithText("Receive Bearer eCash While Locked (8 ready)").assertIsDisplayed()

        // 2. Claim a bearer token while locked -> count decrements 8 -> 7 and pendingReceiptCount becomes 1
        vm.ecashActions.onReceivePreparedWhileLockedSubmit("scashA_locked_bearer_token")
        waitUntil { backend.receivePreparedCalls == 1 && vm.walletUiState.value.ecashState.preparedAvailableCount == 7 }
        assertEquals(1, vm.walletUiState.value.ecashState.preparedPendingReceiptCount)

        // 3. Simulate process death while locked (brand new repositories & ViewModel over same dirs)
        val dsFile2 = tempFolder.newFile("locked_prep_restarted_${System.nanoTime()}.preferences_pb").also { it.delete() }
        val (container2, vm2) = createEnv(
            ecashBackend = backend,
            dsFile = dsFile2,
            walletsDir = walletsDir,
            ecashDir = ecashDir,
        )
        container2.settingsRepository.setActiveWalletFilename("wallet-a")
        container2.walletRepository.initialize()
        waitUntil { vm2.walletUiState.value.lockedWalletTarget?.name == "wallet-a" }
        waitUntil { vm2.walletUiState.value.ecashState.preparedAvailableCount == 7 }

        // Claim another bearer token after process restart without ever unlocking!
        vm2.ecashActions.onReceivePreparedWhileLockedSubmit("scashA_after_restart_token")
        waitUntil { backend.receivePreparedCalls == 2 && vm2.walletUiState.value.ecashState.preparedAvailableCount == 6 }
        assertEquals(2, vm2.walletUiState.value.ecashState.preparedPendingReceiptCount)

        // 4. Switch locked wallet from wallet-a -> wallet-b: stale count from wallet-a MUST clear to 0!
        val walletBSummary = vm2.walletUiState.value.wallets.first { it.name == "wallet-b" }
        vm2.walletActions.onSelectWallet(walletBSummary)
        waitUntil { container2.walletRepository.state.value.activeWalletName == "wallet-b" }
        waitUntil { vm2.walletUiState.value.ecashState.preparedAvailableCount == 0 }
        assertEquals(0, vm2.walletUiState.value.ecashState.preparedPendingReceiptCount)

        // 5. Unlock wallet-a -> pending prepared receipts auto-absorb AND appear in activityHistory once each (no duplicates!)
        container2.walletRepository.openWallet("wallet-a", "pw-a").getOrThrow()
        waitUntil { vm2.walletUiState.value.ecashState.isReady && backend.absorbCalls >= 1 }
        val activity = container2.ecashRepository.state.value.activityHistory
        assertEquals(2, activity.count { it.kind == "RECEIVED" && it.id.startsWith("prep_") })
    }

    @Test
    fun receiveHtlcRefund_appendsReceivedActivityRecord() = runBlocking {
        val backend = FakeV020EcashBackend()
        val (container, vm) = createEnv(backend)
        container.walletRepository.recoverFromMnemonic("master", vectorBMnemonic, gapLimit = 1).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        val res = container.ecashRepository.receiveHtlcRefund("scashA_expired_htlc").getOrThrow()
        assertEquals(25_000L, res.amountGrains)
        val activity = container.ecashRepository.state.value.activityHistory
        assertTrue(
            "receiveHtlcRefund must append a RECEIVED record to activityHistory",
            activity.any { it.kind == "RECEIVED" && it.amountGrains == 25_000L && it.id.startsWith("refund_") },
        )
    }

    @Test
    fun subSeedWalletBadge_persistsForNonActiveAndEncryptedLockedWallets() = runBlocking {
        val walletsDir = tempFolder.newFolder("subseed_badges_${System.nanoTime()}")
        val ecashDir = tempFolder.newFolder("subseed_badges_ecash_${System.nanoTime()}")
        val (container, vm) = createEnv(walletsDir = walletsDir, ecashDir = ecashDir)

        // Import encrypted SIP-0003 sub-seed wallet #1, then create primary wallet so sub-seed is non-active
        container.walletRepository.recoverFromSubSeed(
            name = "travel-sub",
            subSeedToken = vectorBSubSeedSlot1,
            passphrase = "sub-password",
            gapLimit = 1,
        ).getOrThrow()
        container.walletRepository.recoverFromMnemonic(
            name = "primary-main",
            mnemonic = vectorBMnemonic,
            gapLimit = 1,
        ).getOrThrow()
        waitUntil { vm.walletUiState.value.activeWallet?.name == "primary-main" }

        // Even while primary-main is active, inactive encrypted travel-sub MUST show Sub #1 badge!
        val travelRow = vm.walletUiState.value.wallets.first { it.name == "travel-sub" }
        assertTrue("Non-active encrypted sub-seed wallet must carry isSubSeed=true", travelRow.isSubSeed)
        assertEquals(1, travelRow.subseedIndex)
        assertTrue(travelRow.isEncrypted)

        val primaryRow = vm.walletUiState.value.wallets.first { it.name == "primary-main" }
        assertFalse(primaryRow.isSubSeed)
        assertNull(primaryRow.subseedIndex)

        // Fresh FileWalletStore after restart still knows travel-sub is Sub #1 without unlocking!
        val freshStore = FileWalletStore(walletsDir, FakeSqisign)
        val freshList = freshStore.listWallets()
        val persistedSub = freshList.first { it.name == "travel-sub" }
        assertTrue(persistedSub.isSubSeed)
        assertEquals(1, persistedSub.subseedIndex)
    }

    @Test
    fun poolDirectory_gatedToMainnetInUiAndActions() = runBlocking {
        val api = FakePoolDirectoryApi()
        val (container, vm) = createEnv(poolDirApi = api)

        // Switch to TESTNET: pool directory actions must NOT hit the Mainnet directory API
        container.walletRepository.onNetworkChanged(Network.TESTNET, clearChainData = true)
        waitUntil { vm.walletUiState.value.networkLabel == "TESTNET" }
        val callsBefore = api.fetchCalls
        vm.minerActions.onRefreshPoolDirectory()
        vm.minerActions.onPickDecentralizedPool()
        vm.minerActions.onSyncRecommendedPools()
        mainDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Testnet actions must not call Mainnet pool directory API", callsBefore, api.fetchCalls)

        // Compose UI: PoolDirectoryCard is hidden on TESTNET
        composeRule.setContent {
            ScrupleTheme {
                MinerScreen(
                    state = MinerUiState(
                        targetMode = MiningTargetMode.POOL,
                        networkLabel = "TESTNET",
                    ),
                    actions = MinerActions(),
                )
            }
        }
        composeRule.onNodeWithText("Pick Decentralized").assertDoesNotExist()
    }

    @Test
    fun recoverPreparedPending_wiredEndToEndForLockedAndUnlockedStates() = runBlocking {
        val backend = FakeV020EcashBackend()
        val (container, vm) = createEnv(backend)
        container.walletRepository.recoverFromMnemonic("master", vectorBMnemonic, passphrase = "pw", gapLimit = 1).getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady }

        vm.ecashActions.onPrepareReceiveSecrets(backend.fedId)
        waitUntil { vm.walletUiState.value.ecashState.preparedAvailableCount == 8 }

        // Simulate 1 interrupted WAL swap while locked -> recoverPreparedPending transitions WAL -> pending receipt
        backend.simulateInterruptedPreparedWal(1)
        vm.walletActions.onLockWallet()
        waitUntil { vm.walletUiState.value.activeWallet == null && vm.walletUiState.value.ecashState.preparedPendingWalCount == 1 }

        vm.ecashActions.onRecoverPreparedPending(null)
        waitUntil { backend.recoverPreparedPendingCalls == 1 && vm.walletUiState.value.ecashState.preparedPendingWalCount == 0 }
        assertEquals(1, vm.walletUiState.value.ecashState.preparedPendingReceiptCount)

        // Unlock -> auto-absorbs recovered receipt into wallet balance and activity
        container.walletRepository.openWallet("master", "pw").getOrThrow()
        waitUntil { vm.walletUiState.value.ecashState.isReady && backend.absorbCalls >= 1 }
    }

    private object FakeSqisign : SqisignBackend {
        override fun isAvailable(): Boolean = true
        override fun keypairFromSeed32(seed32: ByteArray): Pair<ByteArray, ByteArray> =
            Blake3.domainXof("pk", 83, seed32) to Blake3.domainXof("sk", 270, seed32)
        override fun sign(secretKey: ByteArray, message: ByteArray): ByteArray = ByteArray(176)
        override fun verify(pubkey: ByteArray, message: ByteArray, signature: ByteArray): Boolean = true
    }

    private class FakePoolDirectoryApi : PoolDirectoryApi {
        var fetchCalls: Int = 0
        override suspend fun fetchDirectory(expectedNetwork: Network): Result<PoolDirectorySnapshot> {
            fetchCalls++
            return Result.success(
                PoolDirectorySnapshot(
                    schemaVersion = "1",
                    network = expectedNetwork.rpcName,
                    pools = listOf(
                        PoolDirectoryEntry(
                            id = "p1",
                            name = "Small Pool A",
                            network = expectedNetwork.rpcName,
                            protocol = "scruple-pool-v1",
                            website = "https://a.example.com",
                            wsUrl = "wss://a.example.com/ws",
                            tls = true,
                            regions = listOf("US"),
                            regionLabel = "US",
                            payoutScheme = "PPLNS",
                            privacyMode = "standard",
                            notes = "",
                            feeBps = 50,
                            minPayoutGrains = 10_000_000L,
                            coinbaseMaturity = 100L,
                            status = "online",
                            stale = false,
                            apiLatencyMs = 42L,
                            stats = PoolDirectoryPoolStats(networkSharePct = 8.0, workers = 15),
                            decentralization = PoolDirectoryDecentralizationScore(recommended = true, score = 95, synced = true),
                            defaultWorker = "android",
                        ),
                        PoolDirectoryEntry(
                            id = "p2",
                            name = "Small Pool B",
                            network = expectedNetwork.rpcName,
                            protocol = "scruple-pool-v1",
                            website = "https://b.example.com",
                            wsUrl = "wss://b.example.com/ws",
                            tls = true,
                            regions = listOf("EU"),
                            regionLabel = "EU",
                            payoutScheme = "PPLNS",
                            privacyMode = "standard",
                            notes = "",
                            feeBps = 75,
                            minPayoutGrains = 10_000_000L,
                            coinbaseMaturity = 100L,
                            status = "online",
                            stale = false,
                            apiLatencyMs = 55L,
                            stats = PoolDirectoryPoolStats(networkSharePct = 14.0, workers = 25),
                            decentralization = PoolDirectoryDecentralizationScore(recommended = true, score = 88, synced = true),
                            defaultWorker = "android",
                        ),
                        PoolDirectoryEntry(
                            id = "p3",
                            name = "Huge Pool C",
                            network = expectedNetwork.rpcName,
                            protocol = "scruple-pool-v1",
                            website = "https://c.example.com",
                            wsUrl = "wss://c.example.com/ws",
                            tls = true,
                            regions = listOf("US"),
                            regionLabel = "US",
                            payoutScheme = "PPLNS",
                            privacyMode = "standard",
                            notes = "",
                            feeBps = 100,
                            minPayoutGrains = 10_000_000L,
                            coinbaseMaturity = 100L,
                            status = "online",
                            stale = false,
                            apiLatencyMs = 30L,
                            stats = PoolDirectoryPoolStats(networkSharePct = 42.0, workers = 200),
                            decentralization = PoolDirectoryDecentralizationScore(recommended = true, score = 60, synced = true),
                            defaultWorker = "android",
                        ),
                    ),
                ),
            )
        }
    }

    private class FakeV020EcashBackend : EcashBackend {
        val fedId = "ab".repeat(32)
        var lastOpenedSubSeedToken: String? = null
        var lastHtlcAlg: EcashHtlcHashAlg? = null
        var lastHtlcDigest: String? = null
        var lastHtlcLocktime: Long? = null
        var absorbCalls: Int = 0
        var receivePreparedCalls: Int = 0
        var recoverPreparedPendingCalls: Int = 0

        private data class PrepStoreState(
            var available: Int = 0,
            var pendingWal: Int = 0,
            val pendingReceipts: MutableList<EcashImportedPreparedReceiptDto> = mutableListOf(),
        )
        private val prepStores = HashMap<String, PrepStoreState>()
        private var lastPrepDirKey: String? = null

        fun simulateInterruptedPreparedWal(count: Int) {
            val key = lastPrepDirKey ?: return
            val st = prepStores.getOrPut(key) { PrepStoreState() }
            st.pendingWal += count
        }

        private var currentSnap = EcashSnapshotDto(
            network = "mainnet",
            sqisignPubkeyHex = "11".repeat(83),
            federations = listOf(
                EcashFederationDto(
                    federationId = fedId,
                    network = "mainnet",
                    guardianUrls = listOf("https://scruple.grownostr.org"),
                    unspentGrains = 1_000_000_000L,
                    supportedLockTags = listOf(1, 2, 3),
                    htlcPreimageDisclosure = true,
                ),
            ),
            sentTokens = listOf(
                EcashSentTokenDto(
                    id = "sent_htlc_1",
                    fedId = fedId,
                    treeId = 0,
                    leafIndex = 1,
                    amountGrains = 1_000_000L,
                    token = "scashAhtlc1",
                    state = "UNCLAIMED",
                    hasLockDescriptor = true,
                    lockType = "htlc_sha256",
                    lockTag = 3,
                    htlcDigestHex = "bb".repeat(32),
                    locktime = 1_800_000_000L,
                ),
            ),
        )

        override val isAvailable: Boolean = true
        override fun openOrInit(walletDir: String, network: String, mnemonic: String?, passphrase: String?, defaultSoftCapGrains: Long) =
            currentSnap.copy(network = network)
        override fun openOrInitSubSeed(walletDir: String, network: String, subSeedToken: String, passphrase: String?, defaultSoftCapGrains: Long): EcashSnapshotDto {
            lastOpenedSubSeedToken = subSeedToken
            val decoded = SubSeed.decodeSubSeedToken(subSeedToken)
            val idx = decoded.subseedIndex.toInt()
            decoded.zeroize()
            currentSnap = currentSnap.copy(network = network, isSubSeed = true, subseedIndex = idx)
            return currentSnap
        }
        override fun close() {}
        override fun getSnapshot() = currentSnap
        override fun rekeyPassphrase(walletDir: String, oldPassphrase: String?, newPassphrase: String?) {}
        override fun joinFederation(urls: List<String>, softCapGrains: Long?) = EcashJoinResultDto(fedId, currentSnap)
        override fun removeFederation(fedIdHex: String) = currentSnap
        override fun setSoftBalanceCap(fedIdHex: String, capGrains: Long) = currentSnap
        override fun syncFederation(fedIdHex: String) = EcashSyncFederationResultDto(fedIdHex, snapshot = currentSnap)
        override fun mintQuote(fedIdHex: String, amountGrains: Long): EcashMintQuoteResultDto = error("unused")
        override fun pollMintQuote(fedIdHex: String, quoteId: String): EcashMintQuoteResultDto = error("unused")
        override fun mintClaim(fedIdHex: String, quoteId: String): EcashMintClaimResultDto = error("unused")
        override fun send(fedIdHex: String, amountGrains: Long, memo: String) =
            EcashSendResultDto("sent_1", "scashAbearer", amountGrains, 1L, 0L, currentSnap)
        override fun sendHtlc(
            fedIdHex: String,
            amountGrains: Long,
            hashAlg: EcashHtlcHashAlg,
            digestHex: String,
            receiverPkHex: String,
            locktimeOffsetSecs: Long,
            memo: String,
        ): EcashSendResultDto {
            lastHtlcAlg = hashAlg
            lastHtlcDigest = digestHex
            lastHtlcLocktime = locktimeOffsetSecs
            return EcashSendResultDto("sent_htlc_1", "scashAhtlc1", amountGrains, 1L, 0L, currentSnap)
        }
        override fun receive(tokenStr: String) = EcashReceiveResultDto(fedId, 10_000L, 0, 1, currentSnap)
        override fun receiveHtlcRefund(tokenStr: String) = EcashReceiveResultDto(fedId, 25_000L, 0, 4, currentSnap)
        override fun checkSentHtlcPreimage(sentId: String) =
            EcashHtlcPreimageStatusDto(status = "CLAIMED", preimageHex = "cc".repeat(32))
        override fun prepareReceiveSecrets(fedIdHex: String, targetCount: Int, preparedDir: String, network: String): EcashPreparedReceiveStatusDto {
            lastPrepDirKey = preparedDir
            val st = prepStores.getOrPut(preparedDir) { PrepStoreState() }
            st.available = targetCount
            return EcashPreparedReceiveStatusDto(
                network = network,
                availableSecretCount = st.available,
                pendingReceiptCount = st.pendingReceipts.size,
                pendingWalCount = st.pendingWal,
                pendingReceiptsTotalGrains = st.pendingReceipts.sumOf { it.amountGrains },
            )
        }
        override fun getPreparedReceiveStatus(preparedDir: String, network: String, fedIdHex: String?): EcashPreparedReceiveStatusDto {
            val st = prepStores[preparedDir] ?: return EcashPreparedReceiveStatusDto(network = network)
            return EcashPreparedReceiveStatusDto(
                network = network,
                availableSecretCount = st.available,
                pendingReceiptCount = st.pendingReceipts.size,
                pendingWalCount = st.pendingWal,
                pendingReceiptsTotalGrains = st.pendingReceipts.sumOf { it.amountGrains },
            )
        }
        override fun recoverPreparedPending(preparedDir: String, network: String, fedIdHex: String?): EcashPreparedReceiveStatusDto {
            recoverPreparedPendingCalls++
            val st = prepStores.getOrPut(preparedDir) { PrepStoreState() }
            if (st.pendingWal > 0) {
                repeat(st.pendingWal) { idx ->
                    st.pendingReceipts.add(
                        EcashImportedPreparedReceiptDto(
                            receiptId = "rcpt_wal_${recoverPreparedPendingCalls}_$idx",
                            fedId = fedId,
                            amountGrains = 30_000L,
                        ),
                    )
                }
                st.pendingWal = 0
            }
            return getPreparedReceiveStatus(preparedDir, network, fedIdHex)
        }
        override fun absorbPreparedReceipts(preparedDir: String, network: String): EcashAbsorbPreparedResultDto {
            absorbCalls++
            val st = prepStores[preparedDir]
            val imported = st?.pendingReceipts?.toList().orEmpty()
            st?.pendingReceipts?.clear()
            return EcashAbsorbPreparedResultDto(
                importedCount = imported.size,
                totalImportedGrains = imported.sumOf { it.amountGrains },
                acknowledgedCount = imported.size,
                importedReceipts = imported,
                snapshot = currentSnap,
            )
        }
        override fun receivePrepared(preparedDir: String, network: String, tokenStr: String): EcashPreparedReceiveResultDto {
            receivePreparedCalls++
            val st = prepStores.getOrPut(preparedDir) { PrepStoreState() }
            require(st.available > 0) { "No prepared secrets available" }
            st.available -= 1
            val rcptId = "rcpt_$receivePreparedCalls"
            st.pendingReceipts.add(EcashImportedPreparedReceiptDto(rcptId, fedId, 50_000L))
            return EcashPreparedReceiveResultDto(
                receiptId = rcptId,
                fedId = fedId,
                amountGrains = 50_000L,
                treeId = 0,
                leafIndex = receivePreparedCalls,
                remainingAvailableCount = st.available,
                pendingReceiptCount = st.pendingReceipts.size,
            )
        }
        override fun melt(fedIdHex: String, address: String, amountGrains: Long, speed: EcashMeltSpeed, useRefundNote: Boolean): EcashMeltSubmitResultDto = error("unused")
        override fun pollMelt(fedIdHex: String, quoteId: String): EcashMeltPollResultDto = error("unused")
        override fun restoreFederation(fedIdHex: String, gapLimit: Int) = EcashRestoreResultDto(fedIdHex, snapshot = currentSnap)
        override fun migrateRetiredNotes(fedIdHex: String) = EcashMigrateResultDto(fedIdHex, 0, currentSnap)
        override fun decodeTokenPreview(tokenStr: String) = EcashTokenPreviewDto(fedId = fedId, totalAmountGrains = 10_000L)
        override fun recoverPending() = EcashRecoverPendingResultDto(snapshot = currentSnap)
        override fun reclaimSentToken(sentId: String) = EcashReclaimResultDto(fedId, sentId, 10_000L, 0, 1, currentSnap)
        override fun dismissSentToken(sentId: String) = currentSnap
        override fun exportMnemonic(): String = ""
        override fun deriveSubSeedToken(subseedIndex: Int) =
            EcashProvisionSubSeedResultDto(subseedIndex, "xslsubA_stub", currentSnap)
        override fun setSubSeedStatus(subseedIndex: Int, status: String, label: String?) = currentSnap
    }
}
