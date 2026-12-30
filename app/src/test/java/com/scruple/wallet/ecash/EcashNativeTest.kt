package com.scruple.wallet.ecash

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * Host-JVM JNI integration tests verifying `libscruple_ecash.so` (`scruple-cash-wallet`)
 * lifecycle: deterministic BIP-39 seed init, ChaCha20-Poly1305 encrypted persistence,
 * passphrase rotation, network mismatch rejection, and strict `scashA...` token validation.
 */
class EcashNativeTest {

    private val testMnemonic =
        "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon " +
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art"

    @After
    fun tearDown() {
        if (EcashNative.isAvailable()) {
            EcashNative.close()
        }
    }

    @Test
    fun openOrInit_deterministicSeed_reopenEncryptedAndRekey() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val tmpDir = Files.createTempDirectory("scruple-ecash-jni-test").toFile()
        try {
            // 1. Initialize encrypted testnet eCash wallet from 24-word mnemonic
            val snap1 = NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = "initial-passphrase",
                defaultSoftCapGrains = 5_000_000_000L,
            )
            assertEquals("testnet", snap1.network)
            assertEquals(166, snap1.sqisignPubkeyHex.length) // 83 bytes SQIsign L1 pubkey
            assertEquals(5_000_000_000L, snap1.defaultSoftBalanceCapGrains)
            assertEquals(0L, snap1.totalUnspentGrains)
            assertTrue(snap1.federations.isEmpty())

            // 2. Close & verify wrong passphrase fails
            NativeEcashBackend.close()
            val wrongPass = runCatching {
                NativeEcashBackend.openOrInit(
                    walletDir = tmpDir.absolutePath,
                    network = "testnet",
                    mnemonic = testMnemonic,
                    passphrase = "wrong-passphrase",
                )
            }
            assertTrue("Expected wrong passphrase to fail", wrongPass.isFailure)

            // 3. Network mismatch fails when reopening a testnet wallet as devnet
            val wrongNet = runCatching {
                NativeEcashBackend.openOrInit(
                    walletDir = tmpDir.absolutePath,
                    network = "devnet",
                    mnemonic = testMnemonic,
                    passphrase = "initial-passphrase",
                )
            }
            assertTrue("Expected network mismatch to fail", wrongNet.isFailure)

            // 4. Rekey passphrase and verify reopen works with new passphrase & same SQIsign key
            NativeEcashBackend.rekeyPassphrase(
                walletDir = tmpDir.absolutePath,
                oldPassphrase = "initial-passphrase",
                newPassphrase = "rotated-passphrase",
            )
            val snap2 = NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = "rotated-passphrase",
            )
            assertEquals(snap1.sqisignPubkeyHex, snap2.sqisignPubkeyHex)
            assertEquals("testnet", snap2.network)
        } finally {
            NativeEcashBackend.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun decodeTokenPreview_rejectsInvalidTokensAndBadPrefix() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val badPrefix = runCatching { NativeEcashBackend.decodeTokenPreview("cashuA123456") }
        assertTrue(badPrefix.isFailure)

        val badChecksum = runCatching { NativeEcashBackend.decodeTokenPreview("scashAinvalidpayload") }
        assertTrue(badChecksum.isFailure)
        assertNotEquals("", badChecksum.exceptionOrNull()?.message.orEmpty())
    }

    @Test
    fun openOrInit_mainnet_deterministicSeed_reopenEncryptedAndRekey() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val tmpDir = Files.createTempDirectory("scruple-ecash-mainnet-jni-test").toFile()
        try {
            val snap1 = NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "mainnet",
                mnemonic = testMnemonic,
                passphrase = "mainnet-passphrase",
                defaultSoftCapGrains = EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS,
            )
            assertEquals("mainnet", snap1.network)
            assertEquals(166, snap1.sqisignPubkeyHex.length)
            assertEquals(EcashConstants.DEFAULT_SOFT_BALANCE_CAP_GRAINS, snap1.defaultSoftBalanceCapGrains)
            assertTrue(snap1.federations.isEmpty())

            // Reopening a mainnet wallet as testnet must fail
            NativeEcashBackend.close()
            val wrongNet = runCatching {
                NativeEcashBackend.openOrInit(
                    walletDir = tmpDir.absolutePath,
                    network = "testnet",
                    mnemonic = testMnemonic,
                    passphrase = "mainnet-passphrase",
                )
            }
            assertTrue("Expected mainnet/testnet mismatch to fail", wrongNet.isFailure)

            // Rekey mainnet passphrase and verify deterministic SQIsign pubkey is preserved
            NativeEcashBackend.rekeyPassphrase(
                walletDir = tmpDir.absolutePath,
                oldPassphrase = "mainnet-passphrase",
                newPassphrase = "rotated-mainnet-passphrase",
            )
            val snap2 = NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "mainnet",
                mnemonic = testMnemonic,
                passphrase = "rotated-mainnet-passphrase",
            )
            assertEquals("mainnet", snap2.network)
            assertEquals(snap1.sqisignPubkeyHex, snap2.sqisignPubkeyHex)
        } finally {
            NativeEcashBackend.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun removeFederation_nativeJniSymbolLinkedAndRejectsUnknownMint() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val tmpDir = Files.createTempDirectory("scruple-ecash-remove-jni-test").toFile()
        try {
            NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = null,
            )
            val missingFedId = "aa".repeat(32)
            val res = runCatching { NativeEcashBackend.removeFederation(missingFedId) }
            assertTrue("Expected removing an unknown mint to return error", res.isFailure)
            assertTrue(
                "Expected clear message from nativeRemoveFederation",
                res.exceptionOrNull()?.message.orEmpty().contains("not connected", ignoreCase = true),
            )
        } finally {
            NativeEcashBackend.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun exportMnemonic_returnsExactPhraseAndNeverAppearsInSnapshot() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val tmpDir = Files.createTempDirectory("scruple-ecash-export-mnemonic-test").toFile()
        val tmpDirRandom = Files.createTempDirectory("scruple-ecash-export-random-test").toFile()
        try {
            // 1. Deterministic mnemonic wallet
            NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = "secret",
            )
            val exported = NativeEcashBackend.exportMnemonic()
            assertEquals(testMnemonic, exported)
            val rawSnapJson = EcashNative.getSnapshot()
            assertTrue("Snapshot JSON must not contain mnemonic", !rawSnapJson.contains(testMnemonic))
            assertTrue("Snapshot JSON must not contain 'mnemonic' key", !rawSnapJson.contains("\"mnemonic\""))

            // 2. Auto-generated independent mnemonic wallet (non-shared-seed flow)
            NativeEcashBackend.close()
            NativeEcashBackend.openOrInit(
                walletDir = tmpDirRandom.absolutePath,
                network = "testnet",
                mnemonic = null,
                passphrase = null,
            )
            val generated = NativeEcashBackend.exportMnemonic()
            assertEquals(24, generated.trim().split(Regex("\\s+")).size)
            val randomSnapJson = EcashNative.getSnapshot()
            assertTrue("Snapshot JSON must not contain generated mnemonic", !randomSnapJson.contains(generated))
        } finally {
            NativeEcashBackend.close()
            tmpDir.deleteRecursively()
            tmpDirRandom.deleteRecursively()
        }
    }

    @Test
    fun recoverPending_reclaimAndDismissSentToken_nativeJniSymbolsLinked() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val tmpDir = Files.createTempDirectory("scruple-ecash-recovery-jni-test").toFile()
        try {
            val snap = NativeEcashBackend.openOrInit(
                walletDir = tmpDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = null,
            )
            assertEquals(0L, snap.totalPendingSendGrains)
            assertEquals(0L, snap.totalUnclaimedSentGrains)
            assertEquals(0, snap.pendingReceiveCount)
            assertTrue(snap.pendingSends.isEmpty())
            assertTrue(snap.sentTokens.isEmpty())

            // recoverPending on clean wallet succeeds with empty lists
            val recovered = NativeEcashBackend.recoverPending()
            assertEquals(0, recovered.totalRecoveredCount)
            assertTrue(recovered.errors.isEmpty())

            // reclaimSentToken on missing id fails cleanly via JNI exception
            val reclaimRes = runCatching { NativeEcashBackend.reclaimSentToken("nonexistent_send") }
            assertTrue("Expected reclaiming unknown sentId to fail", reclaimRes.isFailure)
            assertNotEquals("", reclaimRes.exceptionOrNull()?.message.orEmpty())

            // dismissSentToken on missing id returns cleanly with current snapshot
            val dismissSnap = NativeEcashBackend.dismissSentToken("nonexistent_send")
            assertTrue(dismissSnap.sentTokens.isEmpty())
        } finally {
            NativeEcashBackend.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun v020_subseedProvisioning_preparedReceives_andHtlcJniSymbolsLinked() {
        assumeTrue("Host libscruple_ecash.so must be available", NativeEcashBackend.isAvailable)
        val rootDir = Files.createTempDirectory("scruple-ecash-v020-jni-test").toFile()
        val primaryDir = java.io.File(rootDir, "primary")
        val subDir = java.io.File(rootDir, "sub1")
        val prepDir = java.io.File(rootDir, "prepared")
        try {
            // 1. Primary mnemonic wallet: confirm starting slot index & provision SIP-0003 slot #1
            val snap0 = NativeEcashBackend.openOrInit(
                walletDir = primaryDir.absolutePath,
                network = "testnet",
                mnemonic = testMnemonic,
                passphrase = null,
            )
            assertEquals(false, snap0.isSubSeed)
            assertEquals(null, snap0.subseedIndex)
            assertEquals(false, snap0.subseedAllocationConfirmed)

            val confirmedSnap = NativeEcashBackend.confirmNextSubSeedIndex(1)
            assertEquals(true, confirmedSnap.subseedAllocationConfirmed)
            assertEquals(1, confirmedSnap.nextSubseedIndex)

            val provisioned = NativeEcashBackend.provisionNextSubSeed("Android Phone")
            assertEquals(1, provisioned.subseedIndex)
            assertEquals(
                "xslsubAAQEAAADdpX_NsIenK_CIWQ_HLRGyCgtodNE-VFvfCY84YGHNXLWcRfBX9mbMQwZggJTZOcRZyI6kpfeihbg7KWuUha0QA87XVQ",
                provisioned.token,
            )
            assertEquals(2, provisioned.snapshot.nextSubseedIndex)
            assertEquals(1, provisioned.snapshot.provisionedSubseeds.size)
            assertEquals("ACTIVE", provisioned.snapshot.provisionedSubseeds[0].status)

            // Snapshot JSON must NEVER leak the sub-seed token
            val rawSnapJson = EcashNative.getSnapshot()
            assertTrue("Snapshot JSON leaked sub-seed token", !rawSnapJson.contains(provisioned.token))

            // Monotonic status transition: ACTIVE -> RETIRED succeeds, RETIRED -> ACTIVE fails
            val retiredSnap = NativeEcashBackend.setSubSeedStatus(1, "RETIRED", null)
            assertEquals("RETIRED", retiredSnap.provisionedSubseeds[0].status)
            assertTrue(runCatching { NativeEcashBackend.setSubSeedStatus(1, "ACTIVE", null) }.isFailure)

            // 2. Open isolated SIP-0003 sub-seed wallet from the exact xslsubA... token
            val slot2Token = NativeEcashBackend.deriveSubSeedToken(2).token
            NativeEcashBackend.close()
            val subSnap = NativeEcashBackend.openOrInitSubSeed(
                walletDir = subDir.absolutePath,
                network = "testnet",
                subSeedToken = provisioned.token,
                passphrase = "sub-pass",
            )
            assertEquals(true, subSnap.isSubSeed)
            assertEquals(1, subSnap.subseedIndex)
            assertEquals(166, subSnap.sqisignPubkeyHex.length)
            assertNotEquals(snap0.sqisignPubkeyHex, subSnap.sqisignPubkeyHex)
            // exportMnemonic refuses sub-seed wallets cleanly
            assertTrue(runCatching { NativeEcashBackend.exportMnemonic() }.isFailure)

            // Re-opening existing sub-seed dir with matching token succeeds; mismatched slot or primary dir fails!
            NativeEcashBackend.close()
            assertTrue(
                "Must reject opening primary mnemonic dir via openOrInitSubSeed",
                runCatching {
                    NativeEcashBackend.openOrInitSubSeed(primaryDir.absolutePath, "testnet", provisioned.token, null)
                }.isFailure,
            )
            assertTrue(
                "Must reject opening slot #1 dir with slot #2 token",
                runCatching {
                    NativeEcashBackend.openOrInitSubSeed(subDir.absolutePath, "testnet", slot2Token, "sub-pass")
                }.isFailure,
            )
            val reopenedSub = NativeEcashBackend.openOrInitSubSeed(
                walletDir = subDir.absolutePath,
                network = "testnet",
                subSeedToken = provisioned.token,
                passphrase = "sub-pass",
            )
            assertEquals(1, reopenedSub.subseedIndex)

            // 3. Verify HTLC/P2PK/Preimage JNI symbols link and validate arguments cleanly
            assertTrue(
                runCatching {
                    NativeEcashBackend.sendP2pk("aa".repeat(32), 10_000L, "bb".repeat(83), -1L, "")
                }.isFailure,
            )
            assertTrue(
                runCatching {
                    NativeEcashBackend.sendHtlc("aa".repeat(32), 10_000L, EcashHtlcHashAlg.SHA256, "cc".repeat(32), "bb".repeat(83), 0L, "")
                }.isFailure,
            )
            assertTrue(runCatching { NativeEcashBackend.receiveHtlcClaim("invalid", "dd".repeat(32)) }.isFailure)
            assertTrue(runCatching { NativeEcashBackend.receiveHtlcRefund("invalid") }.isFailure)
            assertTrue(runCatching { NativeEcashBackend.checkHtlcPreimage("invalid") }.isFailure)
            assertTrue(runCatching { NativeEcashBackend.checkSentHtlcPreimage("missing_id") }.isFailure)

            // 4. Verify Prepared Receive Secrets JNI symbols link & work even while wallet is closed
            NativeEcashBackend.close()
            val prepStatus = NativeEcashBackend.getPreparedReceiveStatus(prepDir.absolutePath, "testnet", null)
            assertEquals("testnet", prepStatus.network)
            assertEquals(0, prepStatus.availableSecretCount)
            assertEquals(0, prepStatus.pendingReceiptCount)
            val recoveredPrep = NativeEcashBackend.recoverPreparedPending(prepDir.absolutePath, "testnet", null)
            assertEquals(0, recoveredPrep.pendingWalCount)
            assertTrue(runCatching { NativeEcashBackend.receivePrepared(prepDir.absolutePath, "testnet", "invalid") }.isFailure)
        } finally {
            NativeEcashBackend.close()
            rootDir.deleteRecursively()
        }
    }
}
