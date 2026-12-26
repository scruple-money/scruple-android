package com.scruple.wallet.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.scruple.wallet.core.model.WalletData
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.tx.FakeSqisignBackend
import com.scruple.wallet.data.settings.PendingWalletRename
import com.scruple.wallet.data.settings.SettingsRepository
import com.scruple.wallet.data.store.FileWalletStore
import com.scruple.wallet.ecash.EcashActivityRecord
import com.scruple.wallet.ecash.EcashBackend
import com.scruple.wallet.ecash.EcashSnapshotDto
import com.scruple.wallet.ecash.NativeEcashBackend
import com.scruple.wallet.network.node.NodeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WalletRenameIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    private class FaultingStore(private val delegate: DataStore<Preferences>) : DataStore<Preferences> by delegate {
        var editsBeforeFailure: Int? = null
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            if (editsBeforeFailure == 0) {
                editsBeforeFailure = null
                throw IOException("Injected settings write failure")
            }
            editsBeforeFailure = editsBeforeFailure?.minus(1)
            return delegate.updateData(transform)
        }
    }

    private class FakeEcash : EcashBackend by NativeEcashBackend {
        override val isAvailable = true
        var opened: File? = null
        var openedPassphrase: String? = null
        var failClose = false
        override fun openOrInit(walletDir: String, network: String, mnemonic: String?, passphrase: String?,
            defaultSoftCapGrains: Long): EcashSnapshotDto {
            opened = File(walletDir)
            openedPassphrase = passphrase
            return EcashSnapshotDto()
        }

        override fun close() {
            if (failClose) throw IOException("Injected close failure")
            opened = null
        }
    }

    private inner class Fixture : AutoCloseable {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val wallets = temp.newFolder()
        val ecashDir = temp.newFolder()
        val datastore = FaultingStore(PreferenceDataStoreFactory.create(scope = scope) {
            File(temp.root, "${wallets.name}.preferences_pb")
        })
        val settings = SettingsRepository(datastore)
        val crypto = FakeSqisignBackend()
        val store = FileWalletStore(wallets, crypto)
        val backend = FakeEcash()
        val ecash = EcashRepository(ecashDir, backend)
        val repo = repository()
        fun repository() = WalletRepository(store, NodeManager(store = settings), settings, crypto,
            ecashRepository = ecash)
        override fun close() { scope.cancel() }

        suspend fun seedEcash(name: String, wallet: WalletData, passphrase: String?): File {
            for (network in Network.entries) {
                ecash.syncWithWalletSession(name, wallet, passphrase, network).getOrThrow()
                val dir = checkNotNull(backend.opened)
                File(dir, "wallet.json").writeText("native data ${network.rpcName}")
                File(dir, "default_mint.marker").writeText("marker")
                File(dir, "activity.json").writeText(Json.encodeToString(listOf(activity)))
            }
            ecash.syncWithWalletSession(name, wallet, passphrase, Network.MAINNET).getOrThrow()
            assertEquals(listOf(activity), ecash.state.value.activityHistory)
            return checkNotNull(backend.opened).parentFile!!
        }
    }

    private val activity = EcashActivityRecord("id", "SENT", "fed", 42, memo = "preserved")

    @Test fun activePlaintext() = verifyRename(active = true, encrypted = false)
    @Test fun activeEncrypted() = verifyRename(active = true, encrypted = true)
    @Test fun inactivePlaintext() = verifyRename(active = false, encrypted = false)
    @Test fun inactiveEncrypted() = verifyRename(active = false, encrypted = true)
    @Test fun lockedEncrypted() = verifyRename(active = true, encrypted = true, locked = true)

    private fun verifyRename(active: Boolean, encrypted: Boolean, locked: Boolean = false) = runBlocking {
        Fixture().use { f ->
            val pass = if (encrypted) "correct passphrase" else null
            val created = f.repo.createWallet("Original", ByteArray(32) { 1 }, pass).getOrThrow()
            val oldBytes = created.info.file.readBytes()
            val oldCash = f.seedEcash(created.info.name, created.wallet, pass)
            val snapshot = oldCash.walkTopDown().filter { it.isFile }.associate {
                it.relativeTo(oldCash).path to it.readBytes().toList()
            }
            if (!active) {
                f.repo.createWallet("Other", ByteArray(32) { 2 }, null).getOrThrow()
                f.ecash.syncWithWalletSession("other", f.repo.state.value.activeWallet, null, Network.MAINNET).getOrThrow()
            } else if (locked) {
                f.repo.lockWallet()
                f.ecash.close()
            }
            val stateBefore = f.repo.state.value
            val renamed = f.repo.renameWallet("original", " New   Name.JSON ", if (active && !locked) null else pass)
                .getOrThrow()
            assertEquals("new-name", renamed.name)
            assertEquals(encrypted, renamed.encrypted)
            assertFalse(created.info.file.exists())
            assertArrayEquals(oldBytes, renamed.file.readBytes())
            assertFalse(oldCash.exists())
            val newCash = File(f.ecashDir, oldCash.name.replaceFirst("original_", "new-name_"))
            assertEquals(snapshot, newCash.walkTopDown().filter { it.isFile }.associate {
                it.relativeTo(newCash).path to it.readBytes().toList()
            })
            assertEquals(if (active) "new-name" else "other", f.repo.state.value.activeWalletName)
            assertEquals(f.repo.state.value.activeWalletName, f.settings.getSettings().activeWalletFilename)
            assertEquals(stateBefore.activeWallet, f.repo.state.value.activeWallet)
            assertEquals(stateBefore.isLocked, f.repo.state.value.isLocked)
            assertEquals(stateBefore.balance, f.repo.state.value.balance)
            assertEquals(stateBefore.history, f.repo.state.value.history)
            assertNull(f.settings.pendingWalletRename())
            if (active && !locked) {
                assertEquals(pass, f.repo.currentSessionPassphraseOrNull())
                assertEquals("new-name", f.store.currentSession()?.name)
                assertEquals(newCash, f.backend.opened?.parentFile)
                assertEquals(listOf(activity), f.ecash.state.value.activityHistory)
                assertEquals(pass, f.backend.openedPassphrase)
                // A later save must update the renamed encrypted/plaintext file, not recreate the old one.
                f.repo.generateNextReceiveAddress(skipUsed = false).getOrThrow()
                assertFalse(created.info.file.exists())
                assertEquals(encrypted, f.store.isEncrypted("new-name"))
            }
            if (!active) assertEquals("other", f.backend.opened?.parentFile?.name?.substringBefore('_'))
            // Verify restart restores the renamed selection and cryptographic material.
            val restarted = f.repository()
            restarted.initialize()
            assertEquals(if (active) "new-name" else "other", restarted.state.value.activeWalletName)
            val reopened = restarted.openWallet("new-name", pass).getOrThrow()
            assertEquals(created.wallet.keys.first(), reopened.keys.first())
            assertEquals(created.wallet.mnemonicEntropyHex, reopened.mnemonicEntropyHex)
        }
    }

    @Test fun collisionsAndWrongPassphrasePreserveAllData() = runBlocking {
        Fixture().use { f ->
            val original = f.repo.createWallet("old", ByteArray(32) { 3 }, "secret").getOrThrow()
            val bytes = original.info.file.readBytes()
            val oldCash = f.seedEcash("old", original.wallet, "secret")
            val other = f.repo.createWallet("other", ByteArray(32) { 4 }, null).getOrThrow()
            val otherBytes = other.info.file.readBytes()
            assertTrue(f.repo.renameWallet("old", "other", "secret").isFailure)
            assertTrue(f.repo.renameWallet("old", "new", "wrong").isFailure)
            val occupiedCash = File(f.ecashDir, oldCash.name.replaceFirst("old_", "new_")).apply { mkdir() }
            val marker = File(occupiedCash, "do-not-overwrite").apply { writeText("keep") }
            assertTrue(f.repo.renameWallet("old", "new", "secret").isFailure)
            assertArrayEquals(bytes, original.info.file.readBytes())
            assertArrayEquals(otherBytes, other.info.file.readBytes())
            assertEquals("keep", marker.readText())
            assertTrue(oldCash.isDirectory)
            assertEquals("other", f.repo.state.value.activeWalletName)
            assertNull(f.settings.pendingWalletRename())
        }
    }

    @Test fun settingsCommitFailureRollsBackWalletAndAllEcashData() = runBlocking {
        Fixture().use { f ->
            val created = f.repo.createWallet("old", ByteArray(32) { 5 }, "secret").getOrThrow()
            val before = created.info.file.readBytes()
            val oldCash = f.seedEcash("old", created.wallet, "secret")
            f.datastore.editsBeforeFailure = 1 // intent succeeds; final settings edit fails
            assertTrue(f.repo.renameWallet("old", "new").isFailure)
            assertArrayEquals(before, created.info.file.readBytes())
            assertFalse(File(f.wallets, "new.json").exists())
            assertTrue(oldCash.isDirectory)
            assertFalse(File(f.ecashDir, oldCash.name.replaceFirst("old_", "new_")).exists())
            assertEquals("old", f.repo.state.value.activeWalletName)
            assertEquals("old", f.settings.getSettings().activeWalletFilename)
            assertEquals("secret", f.repo.currentSessionPassphraseOrNull())
            assertEquals(listOf(activity), f.ecash.state.value.activityHistory)
            assertNull(f.settings.pendingWalletRename())
        }
    }

    @Test fun failedNativeCloseDoesNotMoveFiles() = runBlocking {
        Fixture().use { f ->
            val created = f.repo.createWallet("old", ByteArray(32) { 6 }, null).getOrThrow()
            val bytes = created.info.file.readBytes()
            val oldCash = f.seedEcash("old", created.wallet, null)
            f.backend.failClose = true
            assertTrue(f.repo.renameWallet("old", "new").isFailure)
            assertArrayEquals(bytes, created.info.file.readBytes())
            assertTrue(oldCash.isDirectory)
            assertNull(f.settings.pendingWalletRename())
        }
    }

    @Test fun interruptedBeforeWalletMoveRecoversOriginal() = verifyRecovery(walletMoved = false)
    @Test fun interruptedAfterWalletMoveCompletesRename() = verifyRecovery(walletMoved = true)

    private fun verifyRecovery(walletMoved: Boolean) = runBlocking {
        Fixture().use { f ->
            val created = f.repo.createWallet("old", ByteArray(32) { 7 }, "secret").getOrThrow()
            val bytes = created.info.file.readBytes()
            val oldCash = f.seedEcash("old", created.wallet, "secret")
            f.repo.lockWallet()
            f.ecash.close()
            val newCash = File(f.ecashDir, oldCash.name.replaceFirst("old_", "new_"))
            f.settings.beginWalletRename(PendingWalletRename("old.json", "new.json", oldCash.name, newCash.name, true))
            f.ecash.moveRenameDirectory(oldCash, newCash)
            if (walletMoved) f.store.moveWalletFile(created.info.file, File(f.wallets, "new.json"))
            val restarted = f.repository()
            restarted.initialize()
            val expected = if (walletMoved) "new" else "old"
            assertEquals(expected, restarted.state.value.activeWalletName)
            assertEquals(expected, f.settings.getSettings().activeWalletFilename)
            assertTrue(restarted.state.value.isLocked)
            assertArrayEquals(bytes, File(f.wallets, "$expected.json").readBytes())
            assertTrue((if (walletMoved) newCash else oldCash).isDirectory)
            assertFalse((if (walletMoved) oldCash else newCash).exists())
            assertNull(f.settings.pendingWalletRename())
        }
    }

    @Test fun staleEcashSyncCannotRecreateOldStorage() = runBlocking {
        Fixture().use { f ->
            val created = f.repo.createWallet("old", ByteArray(32) { 8 }, null).getOrThrow()
            val oldCash = f.seedEcash("old", created.wallet, null)
            f.repo.renameWallet("old", "new").getOrThrow()
            f.ecash.syncWithWalletSession("old", created.wallet, null, Network.MAINNET,
                isCurrent = { f.repo.state.value.activeWalletName == "old" }).getOrThrow()
            assertFalse(oldCash.exists())
            assertEquals("new", f.ecash.state.value.walletName)
        }
    }
}
