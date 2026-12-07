package com.scruple.wallet.ui

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.codec.compareUnsignedBytes
import com.scruple.wallet.core.crypto.Bip39
import com.scruple.wallet.core.crypto.Blake3
import com.scruple.wallet.core.crypto.MultisigPairingCodec
import com.scruple.wallet.core.crypto.SqisignBackend
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.core.model.OutPoint
import com.scruple.wallet.core.model.TxOutput
import com.scruple.wallet.core.model.Utxo
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.core.tx.MultisigBuilder
import com.scruple.wallet.data.repository.AppContainer
import com.scruple.wallet.data.repository.MinerRepository
import com.scruple.wallet.data.repository.WalletRepository
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.data.store.FileWalletStore
import com.scruple.wallet.miner.MinerController
import com.scruple.wallet.miner.pow.RandomXHasher
import com.scruple.wallet.network.node.NodeManager
import com.scruple.wallet.network.pairing.LanPairingSender
import com.scruple.wallet.network.rpc.ScrupleRpcClient
import com.scruple.wallet.ui.coins.MultisigPairingStep
import com.scruple.wallet.ui.node.NodeConnectionBadge
import com.scruple.wallet.ui.node.NodeNetworkBadge
import com.scruple.wallet.ui.node.NodeProfileDraft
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
import kotlinx.serialization.json.Json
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class MultisigPairingFlowTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dsScope: CoroutineScope
    private val mainDispatcher = StandardTestDispatcher()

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

    private fun buildEnv(
        lanSender: LanPairingSender = object : LanPairingSender {
            override suspend fun postPairingResponse(callbackUrl: String, responsePayload: String) =
                Result.success(Unit)
        },
        walletsDir: File = File(tempFolder.root, "wallets_${System.nanoTime()}").apply { mkdirs() },
    ): Triple<AppContainer, MainViewModel, File> {
        val dsFile = tempFolder.newFile("pairing_settings_${System.nanoTime()}.preferences_pb")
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
        val walletStore = FileWalletStore(walletsDir = walletsDir, sqisignBackend = DeterministicFakeSqisign)
        val walletRepo = WalletRepository(
            walletStore = walletStore,
            nodeManager = nodeManager,
            settingsRepository = settingsRepo,
            sqisignBackend = DeterministicFakeSqisign,
        )
        val minerController = MinerController(hasherFactory = { DummyHasher })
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
            lanPairingSender = lanSender,
        )
        val vm = MainViewModel(
            container = container,
            ioDispatcher = mainDispatcher,
            defaultDispatcher = mainDispatcher,
        )
        return Triple(container, vm, walletsDir)
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            mainDispatcher.scheduler.advanceUntilIdle()
            if (predicate()) return
            delay(15)
        }
        mainDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun fullTwoOfThreePairingWithLanDeliveryPersistenceAndCosigning() = runBlocking {
        val postedUrl = AtomicReference<String?>(null)
        val postedPayload = AtomicReference<String?>(null)
        val fakeLan = object : LanPairingSender {
            override suspend fun postPairingResponse(callbackUrl: String, responsePayload: String): Result<Unit> {
                postedUrl.set(callbackUrl)
                postedPayload.set(responsePayload)
                return Result.success(Unit)
            }
        }
        val (container, vm, walletsDir) = buildEnv(lanSender = fakeLan)

        // Create encrypted wallet on phone (tests encrypted persistence of multisig_vaults)
        container.walletRepository.createWallet("my-phone", passphrase = "secret-password-2026").getOrThrow()
        awaitUntil { vm.walletUiState.value.activeWallet != null }

        // Desktop PC creates 2-of-3 Invite with private-LAN callback
        val (pcPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x11 })
        val (backupPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x33 })
        val sessionId = HexCodec.decodeStrict("0123456789abcdef")
        val invite = MultisigPairingCodec.Invite(
            network = Network.MAINNET,
            sessionId = sessionId,
            threshold = 2,
            totalKeys = 3,
            vaultName = "Savings Vault",
            initiatorRole = CosignerRole.DESKTOP,
            initiatorLabel = "Desktop PC",
            initiatorPubkey = pcPk,
            callbackUrl = "http://192.168.1.42:49152/pair",
        )
        val inviteQr = MultisigPairingCodec.encodeInvite(invite)

        // Step 1: Open pairing & scan PC Invite QR
        vm.coinsActions.onOpenMultisigPairing()
        vm.coinsActions.onMultisigScanInviteQr()
        vm.onQrCodeScanned(inviteQr)
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.REVIEW_INVITE }

        var pairing = vm.coinsUiState.value.multisig.pairing
        assertEquals(MultisigPairingStep.REVIEW_INVITE, pairing.step)
        assertEquals("Savings Vault", pairing.vaultName)
        assertTrue(pairing.hasLanCallback)

        // Step 2: Approve & Pair -> signs PoP & posts over LAN -> lanDelivered = true
        vm.coinsActions.onMultisigPhoneLabelChanged("Grandma's Phone")
        vm.coinsActions.onMultisigApprovePairing()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.SEND_RESPONSE }

        pairing = vm.coinsUiState.value.multisig.pairing
        assertEquals(MultisigPairingStep.SEND_RESPONSE, pairing.step)
        assertTrue(pairing.lanDelivered)
        assertEquals("http://192.168.1.42:49152/pair", postedUrl.get())
        val responseQr = postedPayload.get()!!
        val decodedResp = MultisigPairingCodec.decode(responseQr) as MultisigPairingCodec.Response
        assertEquals("Grandma's Phone", decodedResp.cosignerLabel)
        assertTrue(MultisigPairingCodec.verifyResponsePop(decodedResp, pcPk, DeterministicFakeSqisign))

        // Step 3: PC builds canonical Final Vault (`v`) and Android scans it
        val sortedCosigners = listOf(
            MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "Desktop PC", pcPk),
            MultisigPairingCodec.FinalCosigner(CosignerRole.PHONE, decodedResp.cosignerLabel, decodedResp.cosignerPubkey),
            MultisigPairingCodec.FinalCosigner(CosignerRole.OFFLINE_BACKUP, "Paper Backup", backupPk),
        ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) }

        val finalVault = MultisigPairingCodec.FinalVault(
            network = Network.MAINNET,
            sessionId = sessionId,
            threshold = 2,
            vaultName = "Savings Vault",
            cosigners = sortedCosigners,
        )
        val finalQr = MultisigPairingCodec.encodeFinalVault(finalVault)

        vm.coinsActions.onMultisigScanFinalVaultQr()
        vm.onQrCodeScanned(finalQr)
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.VERIFY_SECURITY_CODE }

        // Step 4: Security Code screen displays matching 8-digit code and This Phone badge
        pairing = vm.coinsUiState.value.multisig.pairing
        assertEquals(MultisigPairingStep.VERIFY_SECURITY_CODE, pairing.step)
        assertEquals(finalVault.securityCode(), pairing.securityCode)
        assertEquals(finalVault.bech32mAddress(), pairing.finalVaultAddress)
        assertEquals(1, pairing.cosigners.count { it.isThisPhone })

        // Confirm codes match -> saves permanently into encrypted wallet!
        vm.coinsActions.onMultisigConfirmSavePairedVault()
        awaitUntil { !vm.coinsUiState.value.multisig.pairing.visible && vm.coinsUiState.value.multisig.vaults.size == 1 }

        assertFalse(vm.coinsUiState.value.multisig.pairing.visible)
        assertEquals(1, vm.coinsUiState.value.multisig.vaults.size)
        assertEquals("Savings Vault", vm.coinsUiState.value.multisig.activeVault?.name)
        assertEquals(1, vm.walletUiState.value.savedMultisigVaultCount)

        // Verify persistence across app restart / wallet lock & unlock!
        val (container2, vm2, _) = buildEnv(walletsDir = walletsDir)
        container2.walletRepository.openWallet("my-phone", "secret-password-2026").getOrThrow()
        awaitUntil { vm2.coinsUiState.value.multisig.vaults.size == 1 }

        assertEquals(1, vm2.coinsUiState.value.multisig.vaults.size)
        val reloaded = vm2.coinsUiState.value.multisig.vaults.first()
        assertEquals("Savings Vault", reloaded.name)
        assertEquals(finalVault.securityCode(), reloaded.securityCode)
        assertEquals(finalVault.bech32mAddress(), reloaded.vaultAddress)

        // Verify existing PartialTx cosigning works immediately with the persisted phone key!
        val savedCfg = container2.walletRepository.state.value.activeWallet!!.multisigVaults.first().toMultisigConfig()
        val fakeUtxo = Utxo(
            txid = ByteArray(32) { 0x77 },
            output = TxOutput.v2(savedCfg.addrHash(), 500_000_000L),
            isCoinbase = false,
        )
        val partial = MultisigBuilder.propose(
            descriptor = savedCfg,
            spendable = listOf(OutPoint(10L, 0, 0) to fakeUtxo),
            recipientVersion = ScrupleConstants.ADDR_VERSION_SQISIGN_L1,
            recipientHash = ByteArray(32) { 0x99.toByte() },
            amount = 100_000_000L,
            fee = 1_000L,
        )
        val (signedPartial, addedCount) = container2.walletRepository.signPartialTx(partial).getOrThrow()
        assertEquals(1, addedCount)
        val progress = container2.walletRepository.multisigSignatureProgress(signedPartial).getOrThrow()
        assertEquals(1, progress.first().validSignatures)
        assertEquals(2, progress.first().requiredSignatures)
    }

    @Test
    fun lanUnreachableFallsBackSmoothlyToQrAndSafetyChecksBlockTampering() = runBlocking {
        val failingLan = object : LanPairingSender {
            override suspend fun postPairingResponse(callbackUrl: String, responsePayload: String): Result<Unit> =
                Result.failure(RuntimeException("Connection refused"))
        }
        val (_, vm, _) = buildEnv(lanSender = failingLan)

        // Start pairing with NO wallet -> 1-tap Create Phone Wallet MUST show 24-word backup gate first!
        vm.coinsActions.onOpenMultisigPairing()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.visible }
        assertFalse(vm.coinsUiState.value.multisig.pairing.walletReady)
        vm.coinsActions.onMultisigQuickCreatePhoneWallet()
        awaitUntil {
            vm.coinsUiState.value.multisig.pairing.walletReady &&
                vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.BACKUP_PHONE_SEED
        }
        val seedGate = vm.coinsUiState.value.multisig.pairing
        assertEquals(MultisigPairingStep.BACKUP_PHONE_SEED, seedGate.step)
        assertEquals(24, seedGate.createdPhoneMnemonicWords.size)
        assertTrue(Bip39.isValid(seedGate.createdPhoneMnemonicWords.joinToString(" ")))

        // Confirming backup clears the words from pairing UI state and proceeds to SCAN_INVITE
        vm.coinsActions.onMultisigPhoneSeedBackupConfirmed()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.SCAN_INVITE }
        assertTrue(vm.coinsUiState.value.multisig.pairing.createdPhoneMnemonicWords.isEmpty())

        // Wallet-wide "Back Up Recovery Phrase" reconstructs the exact 24 words from persisted mnemonic_entropy_hex
        vm.walletActions.onOpenRecoveryPhraseBackup()
        awaitUntil { vm.walletUiState.value.activeSheet == WalletSheetMode.VIEW_SEED_PHRASE }
        val backupState = vm.walletUiState.value.onboardingState
        assertEquals(seedGate.createdPhoneMnemonicWords, backupState.backupWords)
        assertEquals(null, backupState.backupPhraseUnavailableReason)
        vm.walletActions.onDismissSheet()
        awaitUntil { vm.walletUiState.value.activeSheet == WalletSheetMode.NONE }

        // Wrong-network invite (TESTNET while phone is MAINNET) MUST be rejected
        val (pcPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x11 })
        val (otherPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x44 })
        val sessionId = HexCodec.decodeStrict("fedcba9876543210")
        val testnetInvite = MultisigPairingCodec.encodeInvite(
            MultisigPairingCodec.Invite(
                network = Network.TESTNET,
                sessionId = sessionId,
                threshold = 2,
                totalKeys = 2,
                vaultName = "Test Vault",
                initiatorRole = CosignerRole.DESKTOP,
                initiatorLabel = "PC",
                initiatorPubkey = pcPk,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(testnetInvite)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.errorMessage != null }
        assertNotNull(vm.coinsUiState.value.multisig.pairing.errorMessage)
        assertEquals(MultisigPairingStep.SCAN_INVITE, vm.coinsUiState.value.multisig.pairing.step)

        // Valid MAINNET invite with unreachable LAN callback -> falls back to QR cleanly
        val mainnetInvite = MultisigPairingCodec.encodeInvite(
            MultisigPairingCodec.Invite(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                totalKeys = 2,
                vaultName = "Two Device",
                initiatorRole = CosignerRole.DESKTOP,
                initiatorLabel = "PC",
                initiatorPubkey = pcPk,
                callbackUrl = "http://192.168.1.99:50000/pair",
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(mainnetInvite)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.REVIEW_INVITE }
        assertEquals(MultisigPairingStep.REVIEW_INVITE, vm.coinsUiState.value.multisig.pairing.step)

        vm.coinsActions.onMultisigApprovePairing()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.SEND_RESPONSE }
        val afterApprove = vm.coinsUiState.value.multisig.pairing
        assertEquals(MultisigPairingStep.SEND_RESPONSE, afterApprove.step)
        assertFalse(afterApprove.lanDelivered)
        assertTrue(afterApprove.responsePayload.startsWith("xslms1:r:"))
        assertNotNull(afterApprove.lanStatusNote)

        // Safety check 1: Final Vault with wrong session_id MUST be rejected
        val phoneResp = MultisigPairingCodec.decode(afterApprove.responsePayload) as MultisigPairingCodec.Response
        val validCosigners = listOf(
            MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "PC", pcPk),
            MultisigPairingCodec.FinalCosigner(CosignerRole.PHONE, "My Phone", phoneResp.cosignerPubkey),
        ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) }

        val wrongSessionFinal = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = HexCodec.decodeStrict("1111111111111111"),
                threshold = 2,
                vaultName = "Two Device",
                cosigners = validCosigners,
            ),
        )
        vm.coinsActions.onMultisigAdvanceToScanFinal()
        vm.coinsActions.onMultisigManualCodeChanged(wrongSessionFinal)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.errorMessage != null }
        assertNotNull(vm.coinsUiState.value.multisig.pairing.errorMessage)
        assertEquals(MultisigPairingStep.SCAN_FINAL_VAULT, vm.coinsUiState.value.multisig.pairing.step)

        // Safety check 2: Final Vault MISSING this phone's pubkey MUST be rejected
        val missingPhoneCosigners = listOf(
            MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "PC", pcPk),
            MultisigPairingCodec.FinalCosigner(CosignerRole.OTHER, "Attacker", otherPk),
        ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) }
        val missingPhoneFinal = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Two Device",
                cosigners = missingPhoneCosigners,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(missingPhoneFinal)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.errorMessage?.contains("missing") == true }
        assertTrue(vm.coinsUiState.value.multisig.pairing.errorMessage!!.contains("missing"))
        assertEquals(MultisigPairingStep.SCAN_FINAL_VAULT, vm.coinsUiState.value.multisig.pairing.step)

        // Cancel on security code mismatch saves NOTHING
        val goodFinal = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Two Device",
                cosigners = validCosigners,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(goodFinal)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.VERIFY_SECURITY_CODE }
        assertEquals(MultisigPairingStep.VERIFY_SECURITY_CODE, vm.coinsUiState.value.multisig.pairing.step)
        vm.coinsActions.onMultisigCancelSecurityMismatch()
        awaitUntil { !vm.coinsUiState.value.multisig.pairing.visible }
        assertTrue(vm.coinsUiState.value.multisig.vaults.isEmpty())
    }

    @Test
    fun finalVaultRejectsSubstitutedRotatedPoolOrAccountMismatchAndExportChunksRotatingQr() = runBlocking {
        val failingLan = object : LanPairingSender {
            override suspend fun postPairingResponse(callbackUrl: String, responsePayload: String): Result<Unit> =
                Result.failure(RuntimeException("Connection refused"))
        }
        val (container, vm, _) = buildEnv(lanSender = failingLan)

        container.walletRepository.createWallet("phone-rot", ByteArray(32) { 0x55 }, "").getOrThrow()
        awaitUntil { vm.coinsUiState.value.walletOpen }

        val pcSeed = ByteArray(64) { 0x22 }
        val pcPool = com.scruple.wallet.core.crypto.ScrupleHd.deriveMultisigPubkeyPool(
            pcSeed,
            0L,
            0L,
            40,
            DeterministicFakeSqisign,
        )
        val sessionId = HexCodec.decodeStrict("0123456789abcdef")

        val inviteQr = MultisigPairingCodec.encodeInvite(
            MultisigPairingCodec.Invite(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                totalKeys = 2,
                vaultName = "Rotating Vault",
                initiatorRole = CosignerRole.DESKTOP,
                initiatorLabel = "PC",
                initiatorPubkey = pcPool[0],
                account = 0L,
                poolSize = 40,
            ),
        )
        vm.coinsActions.onOpenMultisigPairing()
        vm.coinsActions.onMultisigManualCodeChanged(inviteQr)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.REVIEW_INVITE }

        vm.coinsActions.onMultisigApprovePairing()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.SEND_RESPONSE }
        val respPayload = vm.coinsUiState.value.multisig.pairing.responsePayload
        val phoneResp = MultisigPairingCodec.decode(respPayload) as MultisigPairingCodec.Response
        assertEquals(39, phoneResp.extraPubkeys.size)

        vm.coinsActions.onMultisigAdvanceToScanFinal()

        // Attack 1: Same index-0 pubkeys & identical Security Code, but substituted phone key at index 1!
        val tamperedExtra = phoneResp.extraPubkeys.toMutableList()
        val (bogusPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x77 })
        tamperedExtra[0] = bogusPk
        val tamperedCosigners = listOf(
            MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "PC", pcPool[0], pcPool.drop(1)),
            MultisigPairingCodec.FinalCosigner(CosignerRole.PHONE, "My Phone", phoneResp.cosignerPubkey, tamperedExtra),
        ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) }
        val tamperedFinalQr = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Rotating Vault",
                account = 0L,
                cosigners = tamperedCosigners,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(tamperedFinalQr)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.errorMessage?.contains("keypool") == true }
        assertEquals(MultisigPairingStep.SCAN_FINAL_VAULT, vm.coinsUiState.value.multisig.pairing.step)

        // Attack 2: Same keys, but PC silently altered `account` from 0 -> 2!
        val goodCosigners = listOf(
            MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "PC", pcPool[0], pcPool.drop(1)),
            MultisigPairingCodec.FinalCosigner(CosignerRole.PHONE, "My Phone", phoneResp.cosignerPubkey, phoneResp.extraPubkeys),
        ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) }
        val wrongAccountQr = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Rotating Vault",
                account = 2L,
                cosigners = goodCosigners,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(wrongAccountQr)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.errorMessage?.contains("account") == true }
        assertEquals(MultisigPairingStep.SCAN_FINAL_VAULT, vm.coinsUiState.value.multisig.pairing.step)

        // Honest Final Vault succeeds, saves off-Main cleanly, and Export Vault QR produces valid chunks!
        val goodFinalQr = MultisigPairingCodec.encodeFinalVault(
            MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Rotating Vault",
                account = 0L,
                cosigners = goodCosigners,
            ),
        )
        vm.coinsActions.onMultisigManualCodeChanged(goodFinalQr)
        vm.coinsActions.onMultisigSubmitManualCode()
        awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.VERIFY_SECURITY_CODE }
        vm.coinsActions.onMultisigConfirmSavePairedVault()
        awaitUntil { vm.coinsUiState.value.multisig.vaults.size == 1 }

        val savedUi = vm.coinsUiState.value.multisig.vaults.first()
        vm.coinsActions.onMultisigExportVaultQr(savedUi)
        awaitUntil { vm.coinsUiState.value.multisig.exportVaultQrModal != null }
        val modal = vm.coinsUiState.value.multisig.exportVaultQrModal!!
        assertTrue(modal.qrPayload.length > MultisigPairingCodec.MAX_SINGLE_QR_CHARS)
        assertTrue("Rotating export must produce multiple animated QR frames", modal.qrFrames.size > 1)
        assertTrue(
            "Every animated export frame must fit easily inside a single QR code",
            modal.qrFrames.all { it.length <= MultisigPairingCodec.MAX_SINGLE_QR_CHARS },
        )
    }

    @Test
    fun legacyWalletWithoutStoredEntropyShowsGracefulBackupMessage() = runBlocking {
        val (container, vm, _) = buildEnv()
        val created = container.walletRepository.createWallet("legacy-check").getOrThrow()
        // Simulate an older wallet file saved before `mnemonic_entropy_hex` existed
        container.walletStore.saveWallet(
            name = created.info.name,
            wallet = created.wallet.copy(mnemonicEntropyHex = null),
            passphrase = null,
        )
        container.walletRepository.openWallet(created.info.name).getOrThrow()
        awaitUntil { vm.walletUiState.value.activeWallet?.name == created.info.name }

        vm.walletActions.onOpenRecoveryPhraseBackup()
        awaitUntil { vm.walletUiState.value.activeSheet == WalletSheetMode.VIEW_SEED_PHRASE }
        val ob = vm.walletUiState.value.onboardingState
        assertTrue(ob.backupWords.isEmpty())
        assertNotNull(ob.backupPhraseUnavailableReason)
        assertTrue(ob.backupPhraseUnavailableReason!!.contains("paper backup"))
    }

    @Test
    fun savedVaultAutoSyncsConfirmedImmatureAndPendingBalancesWithoutManualRefresh() = runBlocking {
        val vaultHashRef = AtomicReference<String?>(null)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val root = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                val method = root["method"]!!.jsonPrimitive.content
                val params = root["params"]?.jsonObject
                return when (method) {
                    "info" -> okRpc(
                        """{"height":726,"header_height":726,"tip_hash":"${"aa".repeat(32)}","genesis_hash":"d8e64c7500b36853a63af1ce775ab29f8cd748670388ce232f5894d8590da512","mempool_len":2,"mempool_bytes":700,"utxo_count":4,"pruned_below_height":0,"next_target_bits":"0x1f0fffff","peers":["vm-2294.lnvps.cloud:18333"],"connected_peers":1,"ban_count":0,"network":"mainnet","coinbase_maturity":100,"block_reward":100000000,"dust_floor":5000,"txindex":false,"clock_skew_warnings":0,"dsproof_count":0}"""
                    )
                    "utxos" -> {
                        val requested = params?.get("addr_hashes")?.jsonArray
                            ?.map { it.jsonPrimitive.content.lowercase() }
                            .orEmpty()
                        val targetHash = vaultHashRef.get()
                        if (targetHash != null && targetHash in requested) {
                            val ints = HexCodec.decodeStrict(targetHash)
                                .joinToString(",") { (it.toInt() and 0xFF).toString() }
                            val tx1 = List(32) { 11 }.joinToString(",")
                            val tx2 = List(32) { 22 }.joinToString(",")
                            val tx3 = List(32) { 33 }.joinToString(",")
                            val tx4 = List(32) { 44 }.joinToString(",")
                            // Includes:
                            // 1) Mature v2 UTXO: 1,000,000 grains (0.01 XSL, confirmed at height 721)
                            // 2) Mature v2 UTXO being spent in mempool: 300,000 grains -> pendingOutgoing
                            // 3) Immature coinbase v2 UTXO: 250,000 grains -> immatureBalance
                            // 4) Bogus v1 UTXO with identical hash: 9,999,999 grains -> MUST be filtered out!
                            okRpc(
                                """[
                                  {"outpoint":{"height":721,"tx_index":1,"out_index":0},"utxo":{"txid":[$tx1],"output":{"addr_version":2,"addr_hash":[$ints],"amount":1000000},"is_coinbase":false},"mature":true},
                                  {"outpoint":{"height":720,"tx_index":2,"out_index":0},"utxo":{"txid":[$tx2],"output":{"addr_version":2,"addr_hash":[$ints],"amount":300000},"is_coinbase":false},"mature":true},
                                  {"outpoint":{"height":725,"tx_index":0,"out_index":0},"utxo":{"txid":[$tx3],"output":{"addr_version":2,"addr_hash":[$ints],"amount":250000},"is_coinbase":true},"mature":false},
                                  {"outpoint":{"height":719,"tx_index":0,"out_index":0},"utxo":{"txid":[$tx4],"output":{"addr_version":1,"addr_hash":[$ints],"amount":9999999},"is_coinbase":false},"mature":true}
                                ]"""
                            )
                        } else {
                            okRpc("[]")
                        }
                    }
                    "address_history" -> {
                        val requested = params?.get("addr_hashes")?.jsonArray
                            ?.map { it.jsonPrimitive.content.lowercase() }
                            .orEmpty()
                        val targetHash = vaultHashRef.get()
                        if (targetHash != null && targetHash in requested) {
                            okRpc(
                                """[
                                  {
                                    "txid":"${"55".repeat(32)}",
                                    "direction":"received",
                                    "amount":500000,
                                    "fee":500,
                                    "block_height":null,
                                    "timestamp":null,
                                    "confirmations":0,
                                    "coinbase":false,
                                    "wallet_outputs":[{"out_index":0,"addr_hash":"$targetHash","amount":500000}],
                                    "wallet_inputs":[],
                                    "external_outputs":[],
                                    "raw_hex":""
                                  },
                                  {
                                    "txid":"${"66".repeat(32)}",
                                    "direction":"sent",
                                    "amount":-300000,
                                    "fee":600,
                                    "block_height":null,
                                    "timestamp":null,
                                    "confirmations":0,
                                    "coinbase":false,
                                    "wallet_outputs":[],
                                    "wallet_inputs":[{"outpoint":{"height":720,"tx_index":2,"out_index":0},"addr_hash":"$targetHash","amount":300000}],
                                    "external_outputs":[{"out_index":0,"addr_hash":"${"99".repeat(32)}","amount":299400}],
                                    "raw_hex":""
                                  }
                                ]"""
                            )
                        } else {
                            okRpc("[]")
                        }
                    }
                    "mempool" -> okRpc("""{"count":0,"bytes":0,"txs":[]}""")
                    "seen_addresses", "peers", "ban_list", "dsproofs" -> okRpc("[]")
                    "get_headers" -> okRpc("""{"tip_height":726,"headers":[]}""")
                    else -> okRpc("{}")
                }
            }
        }
        server.start()
        try {
            val (container, vm, _) = buildEnv()
            container.initialize(seedDefaultNodeIfEmpty = false)
            vm.nodeActions.onSaveProfile(
                NodeProfileDraft(
                    name = "Mock Mainnet",
                    rpcUrl = server.url("/").toString(),
                    cookieToken = "cookie",
                    network = NodeNetworkBadge.MAINNET,
                ),
            )
            awaitUntil {
                vm.nodeUiState.value.connectionStatus == NodeConnectionBadge.CONNECTED &&
                    vm.nodeUiState.value.chainHeight == 726L
            }

            // Create wallet and pair a 2-of-3 vault
            container.walletRepository.createWallet("phone-sync-test").getOrThrow()
            awaitUntil { vm.walletUiState.value.activeWallet?.name == "phone-sync-test" }

            val (pcPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x12 })
            val (backupPk, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x34 })
            val sessionId = HexCodec.decodeStrict("1122334455667788")
            val invite = MultisigPairingCodec.Invite(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                totalKeys = 3,
                vaultName = "Family Vault",
                initiatorRole = CosignerRole.DESKTOP,
                initiatorLabel = "Desktop PC",
                initiatorPubkey = pcPk,
            )
            vm.coinsActions.onOpenMultisigPairing()
            awaitUntil { vm.coinsUiState.value.multisig.pairing.visible }
            vm.coinsActions.onMultisigManualCodeChanged(MultisigPairingCodec.encodeInvite(invite))
            vm.coinsActions.onMultisigSubmitManualCode()
            awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.REVIEW_INVITE }
            vm.coinsActions.onMultisigApprovePairing()
            awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.SEND_RESPONSE }
            val resp = MultisigPairingCodec.decode(vm.coinsUiState.value.multisig.pairing.responsePayload)
                as MultisigPairingCodec.Response

            val finalVault = MultisigPairingCodec.FinalVault(
                network = Network.MAINNET,
                sessionId = sessionId,
                threshold = 2,
                vaultName = "Family Vault",
                cosigners = listOf(
                    MultisigPairingCodec.FinalCosigner(CosignerRole.DESKTOP, "Desktop PC", pcPk),
                    MultisigPairingCodec.FinalCosigner(CosignerRole.PHONE, "My Phone", resp.cosignerPubkey),
                    MultisigPairingCodec.FinalCosigner(CosignerRole.OFFLINE_BACKUP, "Paper Backup", backupPk),
                ).sortedWith { a, b -> compareUnsignedBytes(a.pubkey, b.pubkey) },
            )
            vaultHashRef.set(HexCodec.encode(finalVault.addrHash()).lowercase())

            vm.coinsActions.onMultisigAdvanceToScanFinal()
            vm.coinsActions.onMultisigManualCodeChanged(MultisigPairingCodec.encodeFinalVault(finalVault))
            vm.coinsActions.onMultisigSubmitManualCode()
            awaitUntil { vm.coinsUiState.value.multisig.pairing.step == MultisigPairingStep.VERIFY_SECURITY_CODE }

            // Saving vault MUST auto-sync balance immediately without tapping manual refresh!
            vm.coinsActions.onMultisigConfirmSavePairedVault()
            awaitUntil {
                val active = vm.coinsUiState.value.multisig.activeVault
                active != null && active.matureBalanceGrains == 1_000_000L
            }

            val multisigState = vm.coinsUiState.value.multisig
            assertTrue(multisigState.nodeConnected)
            assertEquals(726L, multisigState.nodeHeight)
            val active = multisigState.activeVault!!
            assertEquals(1_000_000L, active.matureBalanceGrains)
            assertEquals(250_000L, active.immatureBalanceGrains)
            assertEquals(500_000L, active.unconfirmedIncomingGrains)
            assertEquals(300_000L, active.pendingOutgoingGrains)
            // 2 unspent v2 UTXOs (mempool-spent UTXO and bogus v1 UTXO with same hash are excluded)
            assertEquals(2, active.utxoCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun vaultBalanceFallsBackToMempoolGetTxWhenAddressHistoryErrors() = runBlocking {
        val (pkA, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x51 })
        val (pkB, _) = DeterministicFakeSqisign.keypairFromSeed32(ByteArray(32) { 0x62 })
        val cfg = com.scruple.wallet.core.model.MultisigConfig.create(2, listOf(pkA, pkB))
        val vaultHashHex = HexCodec.encode(cfg.addrHash()).lowercase()
        val mempoolTxid = "ab".repeat(32)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = Json.parseToJsonElement(request.body.readUtf8())
                    .jsonObject["method"]!!.jsonPrimitive.content
                return when (method) {
                    "info" -> okRpc(
                        """{"height":726,"header_height":726,"tip_hash":"${"aa".repeat(32)}","genesis_hash":"d8e64c7500b36853a63af1ce775ab29f8cd748670388ce232f5894d8590da512","mempool_len":1,"mempool_bytes":320,"utxo_count":0,"pruned_below_height":0,"next_target_bits":"0x1f0fffff","peers":[],"connected_peers":1,"ban_count":0,"network":"mainnet","coinbase_maturity":100,"block_reward":100000000,"dust_floor":5000,"txindex":false,"clock_skew_warnings":0,"dsproof_count":0}"""
                    )
                    "utxos" -> okRpc("[]")
                    "address_history" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"ok":false,"error":"address_history unavailable"}""")
                    "mempool" -> okRpc(
                        """{"count":1,"bytes":320,"txs":[{"txid":"$mempoolTxid","fee":400,"bytes":320,"fee_per_byte":1.25,"inputs":1,"outputs":1}]}"""
                    )
                    "get_tx" -> okRpc(
                        """{"txid":"$mempoolTxid","wtxid":"$mempoolTxid","status":"mempool","confirmations":0,"block_height":null,"block_hash":null,"tx_index":null,"timestamp":null,"is_coinbase":false,"bytes":320,"fee":400,"fee_per_byte":1.25,"double_spend_detected":false,"inputs":[{"height":700,"tx_index":0,"out_index":0,"addr_hash":"${"77".repeat(32)}","amount":1000400}],"outputs":[{"index":0,"addr_version":2,"addr_hash":"$vaultHashHex","address":"xsl2:$vaultHashHex","amount":1000000}],"raw_hex":""}"""
                    )
                    "seen_addresses", "peers", "ban_list", "dsproofs" -> okRpc("[]")
                    "get_headers" -> okRpc("""{"tip_height":726,"headers":[]}""")
                    else -> okRpc("{}")
                }
            }
        }
        server.start()
        try {
            val (container, vm, _) = buildEnv()
            container.initialize(seedDefaultNodeIfEmpty = false)
            vm.nodeActions.onSaveProfile(
                NodeProfileDraft(
                    name = "Fallback Node",
                    rpcUrl = server.url("/").toString(),
                    cookieToken = "cookie",
                    network = NodeNetworkBadge.MAINNET,
                ),
            )
            awaitUntil { vm.nodeUiState.value.connectionStatus == NodeConnectionBadge.CONNECTED }

            val snap = container.walletRepository.fetchMultisigVaultBalance(cfg).getOrThrow()
            assertEquals(0L, snap.matureGrains)
            assertEquals(0L, snap.immatureGrains)
            assertEquals(1_000_000L, snap.unconfirmedIncomingGrains)
            assertEquals(0L, snap.pendingOutgoingGrains)
        } finally {
            server.shutdown()
        }
    }

    private fun okRpc(resultJson: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .addHeader("Content-Type", "application/json")
        .setBody("""{"ok":true,"result":$resultJson}""")

    private object DeterministicFakeSqisign : SqisignBackend {
        override fun isAvailable(): Boolean = true

        override fun keypairFromSeed32(seed32: ByteArray): Pair<ByteArray, ByteArray> {
            val pk = ByteArray(ScrupleConstants.PK_LEN)
            val sk = ByteArray(ScrupleConstants.SK_LEN)
            var h = Blake3.domainHash("fake-pk", seed32)
            for (i in pk.indices) {
                if (i % 32 == 0 && i > 0) h = Blake3.domainHash("fake-pk-$i", h)
                pk[i] = h[i % 32]
            }
            System.arraycopy(seed32, 0, sk, 0, 32)
            System.arraycopy(pk, 0, sk, 32, pk.size)
            return pk to sk
        }

        override fun sign(secretKey: ByteArray, message: ByteArray): ByteArray {
            val pk = secretKey.copyOfRange(32, 32 + ScrupleConstants.PK_LEN)
            val digest = Blake3.domainHash("fake-sig", pk, message)
            val sig = ByteArray(ScrupleConstants.SIG_LEN)
            for (i in sig.indices) sig[i] = digest[i % digest.size]
            return sig
        }

        override fun verify(pubkey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
            if (pubkey.size != ScrupleConstants.PK_LEN || signature.size != ScrupleConstants.SIG_LEN) return false
            val digest = Blake3.domainHash("fake-sig", pubkey, message)
            for (i in signature.indices) {
                if (signature[i] != digest[i % digest.size]) return false
            }
            return true
        }
    }

    private object DummyHasher : RandomXHasher {
        override val isFullMemory: Boolean = false
        override val isJitActive: Boolean = false
        override val currentSeedHash: ByteArray? = null
        override fun initForSeed(seedHash: ByteArray, fullMemory: Boolean) = Unit
        override fun hash(input: ByteArray): ByteArray = Blake3.hash(input)
        override fun close() = Unit
    }
}
