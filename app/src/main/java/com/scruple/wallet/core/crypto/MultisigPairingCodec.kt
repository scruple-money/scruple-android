package com.scruple.wallet.core.crypto

import com.scruple.wallet.core.codec.BinaryDecoder
import com.scruple.wallet.core.codec.BinaryEncoder
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.codec.compareUnsignedBytes
import com.scruple.wallet.core.model.CosignerRole
import com.scruple.wallet.core.model.MultisigConfig
import com.scruple.wallet.core.model.OutPoint
import com.scruple.wallet.core.model.PartialInput
import com.scruple.wallet.core.model.PartialSig
import com.scruple.wallet.core.model.PartialTx
import com.scruple.wallet.core.model.SavedMultisigVault
import com.scruple.wallet.core.model.TxOutput
import com.scruple.wallet.core.model.Utxo
import com.scruple.wallet.core.model.VaultCosigner
import com.scruple.wallet.core.params.Network
import com.scruple.wallet.core.params.ScrupleConstants
import com.scruple.wallet.core.tx.MultisigBuilder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Byte-exact cross-platform Scruple multisig QR handshake codec (`xslms1:`).
 *
 * Wire format: `xslms1:<type>:<base64url>` where `<type>` in `{i, r, v, k}` and `<base64url>`
 * is unpadded RFC 4648 §5 base64url of `body_bytes || tag[8]`, with
 * `tag[0..8] = BLAKE3("scruple-ms-qr-v1" || type_ascii_byte || body_bytes)[0..8]`.
 *
 * Private keys, seeds, and mnemonics are NEVER encoded in any `xslms1:` payload.
 */
object MultisigPairingCodec {
    const val SCHEME = "xslms1"
    const val VERSION = 1
    const val VERSION_POOL = 2
    const val SESSION_ID_LEN = 8
    const val TAG_LEN = 8
    const val MAX_LABEL_BYTES = 32
    const val MAX_CALLBACK_URL_BYTES = 64
    /** Maximum byte-mode capacity of a Version 40 Error-Correction-L QR code. */
    const val MAX_SINGLE_QR_CHARS = 2953
    /** Default payload chars per chunk for animated QR (`xslms1:c:`) — QR v12 (65x65) for crisp webcam scanning. */
    const val DEFAULT_QR_CHUNK_CHARS = 360
    const val MAX_QR_CHUNKS = 2048

    private const val DOMAIN_QR_TAG = "scruple-ms-qr-v1"
    private const val DOMAIN_POP_RESPONSE = "scruple-ms-pop-v1"
    private const val DOMAIN_POP_RESPONSE_V2 = "scruple-ms-pop-v2"
    private const val DOMAIN_POP_KEY_SHARE = "scruple-ms-key-v1"
    private const val DOMAIN_FINGERPRINT = "scruple-ms-fingerprint-v1"
    private const val DOMAIN_CHUNK_ID = "scruple-ms-chunk-v1"

    private const val BASE64URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val BASE64URL_DECODE_TABLE = IntArray(128) { -1 }.apply {
        for (i in BASE64URL_ALPHABET.indices) {
            this[BASE64URL_ALPHABET[i].code] = i
        }
    }

    sealed class PairingMessage {
        abstract val typeChar: Char
        abstract val network: Network
    }

    /** Type `i` — Initiator PC -> Cosigner Phone invite. */
    data class Invite(
        override val network: Network,
        val sessionId: ByteArray,
        val threshold: Int,
        val totalKeys: Int,
        val vaultName: String,
        val initiatorRole: CosignerRole,
        val initiatorLabel: String,
        val initiatorPubkey: ByteArray,
        val callbackUrl: String? = null,
        val account: Long = 0L,
        val poolSize: Int = 1,
    ) : PairingMessage() {
        override val typeChar: Char = 'i'
        val effectivePoolSize: Int get() = poolSize.coerceAtLeast(1)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Invite) return false
            return network == other.network &&
                sessionId.contentEquals(other.sessionId) &&
                threshold == other.threshold &&
                totalKeys == other.totalKeys &&
                vaultName == other.vaultName &&
                initiatorRole == other.initiatorRole &&
                initiatorLabel == other.initiatorLabel &&
                initiatorPubkey.contentEquals(other.initiatorPubkey) &&
                callbackUrl == other.callbackUrl &&
                account == other.account &&
                effectivePoolSize == other.effectivePoolSize
        }

        override fun hashCode(): Int {
            var r = network.hashCode()
            r = 31 * r + sessionId.contentHashCode()
            r = 31 * r + threshold
            r = 31 * r + totalKeys
            r = 31 * r + vaultName.hashCode()
            r = 31 * r + initiatorRole.hashCode()
            r = 31 * r + initiatorLabel.hashCode()
            r = 31 * r + initiatorPubkey.contentHashCode()
            r = 31 * r + (callbackUrl?.hashCode() ?: 0)
            r = 31 * r + account.hashCode()
            r = 31 * r + effectivePoolSize
            return r
        }
    }

    /** Type `r` — Cosigner Phone -> Initiator PC signed pairing response. */
    data class Response(
        override val network: Network,
        val sessionId: ByteArray,
        val cosignerRole: CosignerRole,
        val cosignerLabel: String,
        val cosignerPubkey: ByteArray,
        val popSig: ByteArray,
        val extraPubkeys: List<ByteArray> = emptyList(),
    ) : PairingMessage() {
        override val typeChar: Char = 'r'
        val poolSize: Int get() = 1 + extraPubkeys.size

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Response) return false
            return network == other.network &&
                sessionId.contentEquals(other.sessionId) &&
                cosignerRole == other.cosignerRole &&
                cosignerLabel == other.cosignerLabel &&
                cosignerPubkey.contentEquals(other.cosignerPubkey) &&
                popSig.contentEquals(other.popSig) &&
                extraPubkeys.size == other.extraPubkeys.size &&
                extraPubkeys.indices.all { extraPubkeys[it].contentEquals(other.extraPubkeys[it]) }
        }

        override fun hashCode(): Int {
            var r = network.hashCode()
            r = 31 * r + sessionId.contentHashCode()
            r = 31 * r + cosignerRole.hashCode()
            r = 31 * r + cosignerLabel.hashCode()
            r = 31 * r + cosignerPubkey.contentHashCode()
            r = 31 * r + popSig.contentHashCode()
            for (pk in extraPubkeys) r = 31 * r + pk.contentHashCode()
            return r
        }
    }

    /** Cosigner entry carried in a Final Vault (`v`) payload. */
    data class FinalCosigner(
        val role: CosignerRole,
        val label: String,
        val pubkey: ByteArray,
        val extraPubkeys: List<ByteArray> = emptyList(),
        val backupReserve: List<ByteArray> = emptyList(),
    ) {
        fun fullPool(): List<ByteArray> = listOf(pubkey) + extraPubkeys

        fun toVaultCosigner(): VaultCosigner {
            val poolB64 = if (extraPubkeys.isNotEmpty()) {
                VaultCosigner.packPubkeyPoolB64(fullPool())
            } else {
                null
            }
            val reserveB64 = if (backupReserve.isNotEmpty()) {
                VaultCosigner.packPubkeyPoolB64(backupReserve)
            } else {
                null
            }
            return VaultCosigner(
                label = label,
                role = role,
                pubkeyHex = HexCodec.encode(pubkey),
                pubkeyPoolB64 = poolB64,
                backupReserveB64 = reserveB64,
            )
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is FinalCosigner) return false
            return role == other.role &&
                label == other.label &&
                pubkey.contentEquals(other.pubkey) &&
                extraPubkeys.size == other.extraPubkeys.size &&
                extraPubkeys.indices.all { extraPubkeys[it].contentEquals(other.extraPubkeys[it]) } &&
                backupReserve.size == other.backupReserve.size &&
                backupReserve.indices.all { backupReserve[it].contentEquals(other.backupReserve[it]) }
        }

        override fun hashCode(): Int {
            var r = role.hashCode()
            r = 31 * r + label.hashCode()
            r = 31 * r + pubkey.contentHashCode()
            for (pk in extraPubkeys) r = 31 * r + pk.contentHashCode()
            for (pk in backupReserve) r = 31 * r + pk.contentHashCode()
            return r
        }
    }

    /** Type `v` — Final Vault descriptor from Initiator PC -> Cosigner(s), or standalone vault export. */
    data class FinalVault(
        override val network: Network,
        val sessionId: ByteArray,
        val threshold: Int,
        val vaultName: String,
        val cosigners: List<FinalCosigner>,
        val account: Long = 0L,
    ) : PairingMessage() {
        override val typeChar: Char = 'v'
        val totalKeys: Int get() = cosigners.size
        val poolSize: Int get() = 1 + (cosigners.firstOrNull()?.extraPubkeys?.size ?: 0)
        val isStandaloneExport: Boolean get() = sessionId.all { it == 0.toByte() }

        fun addrHash(): ByteArray = AddressCodec.multisigAddressHash(threshold, cosigners.map { it.pubkey })

        fun bech32mAddress(): String =
            AddressCodec.formatBech32m(network, ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1, addrHash())

        fun securityCode(): String =
            computeSecurityCode(network, threshold, cosigners.map { it.pubkey })

        fun toSavedVault(createdAt: Long = System.currentTimeMillis() / 1_000L): SavedMultisigVault =
            SavedMultisigVault.create(
                name = vaultName,
                threshold = threshold,
                cosigners = cosigners.map { it.toVaultCosigner() },
                createdAt = createdAt,
                account = account,
            )

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is FinalVault) return false
            return network == other.network &&
                sessionId.contentEquals(other.sessionId) &&
                threshold == other.threshold &&
                vaultName == other.vaultName &&
                cosigners == other.cosigners &&
                account == other.account
        }

        override fun hashCode(): Int {
            var r = network.hashCode()
            r = 31 * r + sessionId.contentHashCode()
            r = 31 * r + threshold
            r = 31 * r + vaultName.hashCode()
            r = 31 * r + cosigners.hashCode()
            r = 31 * r + account.hashCode()
            return r
        }
    }

    /** Type `k` — Standalone key share with PoP signature (for 3/5 remote cosigners or imports). */
    data class KeyShare(
        override val network: Network,
        val cosignerRole: CosignerRole,
        val cosignerLabel: String,
        val cosignerPubkey: ByteArray,
        val popSig: ByteArray,
    ) : PairingMessage() {
        override val typeChar: Char = 'k'

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is KeyShare) return false
            return network == other.network &&
                cosignerRole == other.cosignerRole &&
                cosignerLabel == other.cosignerLabel &&
                cosignerPubkey.contentEquals(other.cosignerPubkey) &&
                popSig.contentEquals(other.popSig)
        }

        override fun hashCode(): Int {
            var r = network.hashCode()
            r = 31 * r + cosignerRole.hashCode()
            r = 31 * r + cosignerLabel.hashCode()
            r = 31 * r + cosignerPubkey.contentHashCode()
            r = 31 * r + popSig.contentHashCode()
            return r
        }
    }

    /** Type `p` — Compact binary `PartialTx` cosign request / partially-signed vault spend. */
    data class CosignRequest(
        override val network: Network,
        val partialTx: PartialTx,
    ) : PairingMessage() {
        override val typeChar: Char = 'p'
    }

    // -----------------------------------------------------------------------
    // Network & Security Code & Proof-of-Possession Helpers
    // -----------------------------------------------------------------------

    fun networkToWireByte(network: Network): Int = when (network) {
        Network.MAINNET -> 0
        Network.TESTNET -> 1
        Network.DEVNET -> 2
    }

    fun networkFromWireByte(b: Int): Network = when (b) {
        0 -> Network.MAINNET
        1 -> Network.TESTNET
        2 -> Network.DEVNET
        else -> throw IllegalArgumentException("Unsupported network wire id: $b")
    }

    /** Compute 32-byte PoP message for a pairing Response (`r`) v1. */
    fun computeResponsePopMessage(
        network: Network,
        sessionId: ByteArray,
        initiatorPubkey: ByteArray,
        cosignerPubkey: ByteArray,
    ): ByteArray {
        require(sessionId.size == SESSION_ID_LEN && !isAllZero(sessionId)) { "session_id must be 8 non-zero bytes" }
        require(initiatorPubkey.size == ScrupleConstants.PK_LEN) { "initiatorPubkey must be 83 bytes" }
        require(cosignerPubkey.size == ScrupleConstants.PK_LEN) { "cosignerPubkey must be 83 bytes" }
        return Blake3.domainHash(
            DOMAIN_POP_RESPONSE,
            byteArrayOf(networkToWireByte(network).toByte()),
            sessionId,
            initiatorPubkey,
            cosignerPubkey,
        )
    }

    /** Compute 32-byte PoP message for a v2 keypool pairing Response (`r`), binding `extraPubkeys`. */
    fun computeResponsePopMessageV2(
        network: Network,
        sessionId: ByteArray,
        initiatorPubkey: ByteArray,
        cosignerPubkey: ByteArray,
        extraPubkeys: List<ByteArray>,
    ): ByteArray {
        require(sessionId.size == SESSION_ID_LEN && !isAllZero(sessionId)) { "session_id must be 8 non-zero bytes" }
        require(initiatorPubkey.size == ScrupleConstants.PK_LEN) { "initiatorPubkey must be 83 bytes" }
        require(cosignerPubkey.size == ScrupleConstants.PK_LEN) { "cosignerPubkey must be 83 bytes" }
        val poolBytes = ByteArray(extraPubkeys.size * ScrupleConstants.PK_LEN)
        for (i in extraPubkeys.indices) {
            require(extraPubkeys[i].size == ScrupleConstants.PK_LEN) { "extraPubkeys[$i] must be 83 bytes" }
            System.arraycopy(extraPubkeys[i], 0, poolBytes, i * ScrupleConstants.PK_LEN, ScrupleConstants.PK_LEN)
        }
        val poolDigest = Blake3.hash(poolBytes)
        val poolSize = 1 + extraPubkeys.size
        val poolSizeLe = byteArrayOf((poolSize and 0xFF).toByte(), ((poolSize ushr 8) and 0xFF).toByte())
        return Blake3.domainHash(
            DOMAIN_POP_RESPONSE_V2,
            byteArrayOf(networkToWireByte(network).toByte()),
            sessionId,
            initiatorPubkey,
            cosignerPubkey,
            poolSizeLe,
            poolDigest,
        )
    }

    /** Compute 32-byte PoP message for a standalone KeyShare (`k`). */
    fun computeKeySharePopMessage(
        network: Network,
        cosignerPubkey: ByteArray,
    ): ByteArray {
        require(cosignerPubkey.size == ScrupleConstants.PK_LEN) { "cosignerPubkey must be 83 bytes" }
        return Blake3.domainHash(
            DOMAIN_POP_KEY_SHARE,
            byteArrayOf(networkToWireByte(network).toByte()),
            cosignerPubkey,
        )
    }

    fun verifyResponsePop(
        response: Response,
        initiatorPubkey: ByteArray,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Boolean {
        val msg = if (response.extraPubkeys.isEmpty()) {
            computeResponsePopMessage(
                network = response.network,
                sessionId = response.sessionId,
                initiatorPubkey = initiatorPubkey,
                cosignerPubkey = response.cosignerPubkey,
            )
        } else {
            computeResponsePopMessageV2(
                network = response.network,
                sessionId = response.sessionId,
                initiatorPubkey = initiatorPubkey,
                cosignerPubkey = response.cosignerPubkey,
                extraPubkeys = response.extraPubkeys,
            )
        }
        return backend.verify(response.cosignerPubkey, msg, response.popSig)
    }

    fun verifyKeySharePop(
        keyShare: KeyShare,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Boolean {
        val msg = computeKeySharePopMessage(
            network = keyShare.network,
            cosignerPubkey = keyShare.cosignerPubkey,
        )
        return backend.verify(keyShare.cosignerPubkey, msg, keyShare.popSig)
    }

    /**
     * Human-verifiable 8-digit Vault Security Code (`XXXX-XXXX`), derived from:
     * `fp = BLAKE3("scruple-ms-fingerprint-v1" || network(1) || threshold(1) || total_keys(1) || addr_hash(32))`
     * `hi = u32_be(fp[0..4]) % 10_000`, `lo = u32_be(fp[4..8]) % 10_000`.
     */
    fun computeSecurityCode(
        network: Network,
        threshold: Int,
        sortedPubkeys: List<ByteArray>,
    ): String {
        val addrHash = AddressCodec.multisigAddressHash(threshold, sortedPubkeys)
        return computeSecurityCodeFromHash(network, threshold, sortedPubkeys.size, addrHash)
    }

    fun computeSecurityCodeFromHash(
        network: Network,
        threshold: Int,
        totalKeys: Int,
        addrHash: ByteArray,
    ): String {
        require(totalKeys in 1..ScrupleConstants.MAX_MULTISIG_KEYS) { "totalKeys out of range" }
        require(threshold in 1..totalKeys) { "threshold out of range" }
        require(addrHash.size == ScrupleConstants.HASH_LEN) { "addrHash must be 32 bytes" }
        val fp = Blake3.domainHash(
            DOMAIN_FINGERPRINT,
            byteArrayOf(
                networkToWireByte(network).toByte(),
                threshold.toByte(),
                totalKeys.toByte(),
            ),
            addrHash,
        )
        val hi = readU32BeUnsigned(fp, 0) % 10_000L
        val lo = readU32BeUnsigned(fp, 4) % 10_000L
        return String.format(Locale.US, "%04d-%04d", hi, lo)
    }

    // -----------------------------------------------------------------------
    // Private-LAN Callback URL Validation (RFC1918 + port 1024..65535 + /pair)
    // -----------------------------------------------------------------------

    fun isValidPrivateLanCallbackUrl(url: String): Boolean {
        if (url.isEmpty() || url.length > MAX_CALLBACK_URL_BYTES) return false
        for (ch in url) {
            if (ch.code !in 0x21..0x7E) return false
        }
        if (!url.startsWith("http://")) return false
        val rest = url.removePrefix("http://")
        if (!rest.endsWith("/pair")) return false
        val hostPort = rest.removeSuffix("/pair")
        if (hostPort.contains('/') || hostPort.contains('@') || hostPort.contains('?') || hostPort.contains('#')) {
            return false
        }
        val colonIdx = hostPort.indexOf(':')
        if (colonIdx <= 0 || colonIdx != hostPort.lastIndexOf(':')) return false
        val host = hostPort.substring(0, colonIdx)
        val portStr = hostPort.substring(colonIdx + 1)
        if (portStr.isEmpty() || portStr.startsWith("0") || !portStr.all { it in '0'..'9' }) return false
        val port = portStr.toIntOrNull() ?: return false
        if (port !in 1024..65535) return false

        val octets = host.split('.')
        if (octets.size != 4) return false
        val nums = IntArray(4)
        for (i in 0 until 4) {
            val part = octets[i]
            if (part.isEmpty() || (part.length > 1 && part[0] == '0') || !part.all { it in '0'..'9' }) {
                return false
            }
            val n = part.toIntOrNull() ?: return false
            if (n !in 0..255) return false
            nums[i] = n
        }
        return when {
            nums[0] == 10 -> true
            nums[0] == 172 && nums[1] in 16..31 -> true
            nums[0] == 192 && nums[1] == 168 -> true
            else -> false
        }
    }

    /** Quick prefix check to route QR scans (`xslms1:...`) vs payment addresses. */
    fun isPairingPayload(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.length > SCHEME.length + 3 &&
            trimmed.substring(0, SCHEME.length + 1).equals("$SCHEME:", ignoreCase = true)
    }

    // -----------------------------------------------------------------------
    // Encoding
    // -----------------------------------------------------------------------

    fun encode(message: PairingMessage): String = when (message) {
        is Invite -> encodeInvite(message)
        is Response -> encodeResponse(message)
        is FinalVault -> encodeFinalVault(message)
        is KeyShare -> encodeKeyShare(message)
        is CosignRequest -> encodeCosignRequest(message)
    }

    fun encodeInvite(invite: Invite): String {
        require(invite.sessionId.size == SESSION_ID_LEN && !isAllZero(invite.sessionId)) {
            "Invite session_id must be 8 non-zero bytes"
        }
        require(invite.totalKeys in 1..ScrupleConstants.MAX_MULTISIG_KEYS) {
            "Invite total_keys ${invite.totalKeys} out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
        }
        require(invite.threshold in 1..invite.totalKeys) {
            "Invite threshold ${invite.threshold} out of range 1..=${invite.totalKeys}"
        }
        require(invite.initiatorPubkey.size == ScrupleConstants.PK_LEN) {
            "Invite initiator_pubkey must be ${ScrupleConstants.PK_LEN} bytes"
        }
        val cb = invite.callbackUrl.orEmpty()
        if (cb.isNotEmpty()) {
            require(isValidPrivateLanCallbackUrl(cb)) {
                "Invalid private-LAN callback_url '$cb'"
            }
        }
        val isV2 = invite.account != 0L || invite.effectivePoolSize > 1
        val enc = BinaryEncoder(204)
        enc.writeU8(if (isV2) VERSION_POOL else VERSION)
        enc.writeU8(networkToWireByte(invite.network))
        enc.writeBytes(invite.sessionId)
        enc.writeU8(invite.threshold)
        enc.writeU8(invite.totalKeys)
        writeLabel(enc, invite.vaultName)
        enc.writeU8(invite.initiatorRole.wireId)
        writeLabel(enc, invite.initiatorLabel)
        enc.writeBytes(invite.initiatorPubkey)
        val cbBytes = cb.toByteArray(Charsets.US_ASCII)
        enc.writeU8(cbBytes.size)
        enc.writeBytes(cbBytes)
        if (isV2) {
            enc.writeU32Le(invite.account)
            val ps = invite.effectivePoolSize
            enc.writeU8(ps and 0xFF)
            enc.writeU8((ps ushr 8) and 0xFF)
        }
        return framePayload('i', enc.toByteArray())
    }

    fun encodeResponse(response: Response): String {
        require(response.sessionId.size == SESSION_ID_LEN && !isAllZero(response.sessionId)) {
            "Response session_id must be 8 non-zero bytes"
        }
        require(response.cosignerPubkey.size == ScrupleConstants.PK_LEN) {
            "Response cosigner_pubkey must be ${ScrupleConstants.PK_LEN} bytes"
        }
        require(response.popSig.size == ScrupleConstants.SIG_LEN) {
            "Response pop_sig must be ${ScrupleConstants.SIG_LEN} bytes"
        }
        val isV2 = response.extraPubkeys.isNotEmpty()
        require(response.poolSize <= VaultCosigner.MAX_VAULT_POOL_SIZE) {
            "Response pool_size ${response.poolSize} exceeds max ${VaultCosigner.MAX_VAULT_POOL_SIZE}"
        }
        val enc = BinaryEncoder(320 + response.extraPubkeys.size * ScrupleConstants.PK_LEN)
        enc.writeU8(if (isV2) VERSION_POOL else VERSION)
        enc.writeU8(networkToWireByte(response.network))
        enc.writeBytes(response.sessionId)
        enc.writeU8(response.cosignerRole.wireId)
        writeLabel(enc, response.cosignerLabel)
        enc.writeBytes(response.cosignerPubkey)
        enc.writeBytes(response.popSig)
        if (isV2) {
            val extraCount = response.extraPubkeys.size
            enc.writeU8(extraCount and 0xFF)
            enc.writeU8((extraCount ushr 8) and 0xFF)
            for (pk in response.extraPubkeys) {
                require(pk.size == ScrupleConstants.PK_LEN) { "extra pubkey must be 83 bytes" }
                enc.writeBytes(pk)
            }
        }
        return framePayload('r', enc.toByteArray())
    }

    fun encodeFinalVault(vault: FinalVault): String {
        require(vault.sessionId.size == SESSION_ID_LEN) {
            "FinalVault session_id must be 8 bytes"
        }
        validateCosignersCanonical(vault.threshold, vault.cosigners)
        val isV2 = vault.account != 0L ||
            vault.cosigners.any { it.extraPubkeys.isNotEmpty() || it.backupReserve.isNotEmpty() }
        val extraCount = vault.cosigners[0].extraPubkeys.size
        val reserveTotal = vault.cosigners.sumOf { it.backupReserve.size }
        val enc = BinaryEncoder(
            128 + vault.cosigners.size * ((1 + extraCount) * ScrupleConstants.PK_LEN + 32) +
                reserveTotal * ScrupleConstants.PK_LEN,
        )
        enc.writeU8(if (isV2) VERSION_POOL else VERSION)
        enc.writeU8(networkToWireByte(vault.network))
        enc.writeBytes(vault.sessionId)
        enc.writeU8(vault.threshold)
        enc.writeU8(vault.cosigners.size)
        writeLabel(enc, vault.vaultName)
        if (isV2) {
            enc.writeU32Le(vault.account)
            val ps = 1 + extraCount
            enc.writeU8(ps and 0xFF)
            enc.writeU8((ps ushr 8) and 0xFF)
            for (c in vault.cosigners) {
                enc.writeU8(c.role.wireId)
                writeLabel(enc, c.label)
                enc.writeBytes(c.pubkey)
                for (pk in c.extraPubkeys) enc.writeBytes(pk)
                val resLen = c.backupReserve.size
                enc.writeU8(resLen and 0xFF)
                enc.writeU8((resLen ushr 8) and 0xFF)
                for (pk in c.backupReserve) enc.writeBytes(pk)
            }
        } else {
            for (c in vault.cosigners) {
                enc.writeU8(c.role.wireId)
                writeLabel(enc, c.label)
                enc.writeBytes(c.pubkey)
            }
        }
        return framePayload('v', enc.toByteArray())
    }

    fun encodeKeyShare(keyShare: KeyShare): String {
        require(keyShare.cosignerPubkey.size == ScrupleConstants.PK_LEN) {
            "KeyShare cosigner_pubkey must be ${ScrupleConstants.PK_LEN} bytes"
        }
        require(keyShare.popSig.size == ScrupleConstants.SIG_LEN) {
            "KeyShare pop_sig must be ${ScrupleConstants.SIG_LEN} bytes"
        }
        val enc = BinaryEncoder(300)
        enc.writeU8(VERSION)
        enc.writeU8(networkToWireByte(keyShare.network))
        enc.writeU8(keyShare.cosignerRole.wireId)
        writeLabel(enc, keyShare.cosignerLabel)
        enc.writeBytes(keyShare.cosignerPubkey)
        enc.writeBytes(keyShare.popSig)
        return framePayload('k', enc.toByteArray())
    }

    fun encodeCosignRequest(req: CosignRequest): String {
        val partial = req.partialTx
        MultisigBuilder.validate(partial)

        val enc = BinaryEncoder(640)
        enc.writeU8(VERSION)
        enc.writeU8(networkToWireByte(req.network))

        // 1. Multisig descriptors table (placed first so inputs/outputs/sigs can reference by index).
        val descHashes = ArrayList<ByteArray>(partial.multisigDescriptors.size)
        enc.writeVarint(partial.multisigDescriptors.size)
        for (desc in partial.multisigDescriptors) {
            descHashes.add(desc.addrHash())
            enc.writeU8(desc.threshold)
            enc.writeU8(desc.pubkeys.size)
            for (pk in desc.pubkeys) {
                enc.writeBytes(pk)
            }
        }

        // 2. Spent inputs (OutPoint + UTXO)
        enc.writeVarint(partial.spentInputs.size)
        for (inp in partial.spentInputs) {
            enc.writeVarint(inp.outpoint.height)
            enc.writeVarint(inp.outpoint.txIndex.toLong() and 0xFFFF_FFFFL)
            enc.writeVarint(inp.outpoint.outIndex.toLong() and 0xFFFF_FFFFL)
            enc.writeBytes(inp.utxo.txid)
            val coinbaseBit = if (inp.utxo.isCoinbase) 0x80 else 0x00
            val descIdx = if (inp.utxo.output.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1) {
                descHashes.indexOfFirst { it.contentEquals(inp.utxo.output.addrHash) }.takeIf { it in 0..255 }
            } else {
                null
            }
            if (descIdx != null) {
                enc.writeU8(coinbaseBit or 0x40)
                enc.writeU8(descIdx)
            } else {
                enc.writeU8(coinbaseBit)
                enc.writeU8(inp.utxo.output.addrVersion)
                enc.writeBytes(inp.utxo.output.addrHash)
            }
            enc.writeVarint(inp.utxo.output.amount)
        }

        // 3. Outputs
        enc.writeVarint(partial.outputs.size)
        for (out in partial.outputs) {
            val descIdx = if (out.addrVersion == ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1) {
                descHashes.indexOfFirst { it.contentEquals(out.addrHash) }.takeIf { it in 0..255 }
            } else {
                null
            }
            if (descIdx != null) {
                enc.writeU8(0x01)
                enc.writeU8(descIdx)
            } else {
                enc.writeU8(0x00)
                enc.writeU8(out.addrVersion)
                enc.writeBytes(out.addrHash)
            }
            enc.writeVarint(out.amount)
        }

        // 4. Signatures (keep all syntactically valid 32/83/176-byte entries; compress indexed multisig sigs)
        val parsedSigs = ArrayList<Triple<ByteArray, ByteArray, ByteArray>>(partial.signatures.size)
        for (ps in partial.signatures) {
            val ah = runCatching { HexCodec.decodeStrict(ps.addrHashHex.trim()) }.getOrNull() ?: continue
            val pk = runCatching { HexCodec.decodeStrict(ps.pubkeyHex.trim()) }.getOrNull() ?: continue
            val sig = runCatching { HexCodec.decodeStrict(ps.sigHex.trim()) }.getOrNull() ?: continue
            if (ah.size == ScrupleConstants.HASH_LEN && pk.size == ScrupleConstants.PK_LEN && sig.size == ScrupleConstants.SIG_LEN) {
                parsedSigs.add(Triple(ah, pk, sig))
            }
        }
        enc.writeVarint(parsedSigs.size)
        for ((ah, pk, sig) in parsedSigs) {
            var matchedDesc = -1
            var matchedKey = -1
            for (dIdx in descHashes.indices) {
                if (dIdx >= 256) break
                if (!descHashes[dIdx].contentEquals(ah)) continue
                val kIdx = partial.multisigDescriptors[dIdx].pubkeys.indexOfFirst { it.contentEquals(pk) }
                if (kIdx in 0..255) {
                    matchedDesc = dIdx
                    matchedKey = kIdx
                    break
                }
            }
            if (matchedDesc >= 0) {
                enc.writeU8(0x01)
                enc.writeU8(matchedDesc)
                enc.writeU8(matchedKey)
                enc.writeBytes(sig)
            } else {
                enc.writeU8(0x00)
                enc.writeBytes(ah)
                enc.writeBytes(pk)
                enc.writeBytes(sig)
            }
        }

        return framePayload('p', enc.toByteArray())
    }

    // -----------------------------------------------------------------------
    // Decoding
    // -----------------------------------------------------------------------

    /**
     * Strictly decode an `xslms1:<type>:<base64url>` payload.
     * Accepts case-insensitive scheme and type char, preserves exact base64url case,
     * rejects whitespace, `=` padding, non-canonical trailing base64 bits, bad BLAKE3 tag,
     * unknown version/network/role, invalid UTF-8/control chars, or trailing bytes.
     */
    fun decode(raw: String): PairingMessage {
        require(raw.isNotEmpty()) { "Empty pairing QR payload" }
        for (ch in raw) {
            require(!ch.isWhitespace()) { "Pairing QR payload must not contain whitespace" }
        }
        val firstColon = raw.indexOf(':')
        require(firstColon > 0) { "Invalid pairing QR format (expected xslms1:<type>:<payload>)" }
        val scheme = raw.substring(0, firstColon)
        require(scheme.equals(SCHEME, ignoreCase = true)) {
            "Unsupported pairing QR scheme '$scheme' (expected '$SCHEME')"
        }
        val secondColon = raw.indexOf(':', firstColon + 1)
        require(secondColon == firstColon + 2) {
            "Invalid pairing QR type field (expected single char i, r, v, k, or p)"
        }
        val typeChar = raw[firstColon + 1].lowercaseChar()
        require(typeChar == 'i' || typeChar == 'r' || typeChar == 'v' || typeChar == 'k' || typeChar == 'p') {
            "Unsupported pairing QR type '$typeChar'"
        }
        val b64 = raw.substring(secondColon + 1)
        require(b64.isNotEmpty()) { "Empty pairing QR data payload" }

        val fullBytes = decodeBase64UrlStrict(b64)
        require(fullBytes.size > TAG_LEN) { "Pairing QR payload too short" }
        val bodyLen = fullBytes.size - TAG_LEN
        val body = fullBytes.copyOfRange(0, bodyLen)
        val receivedTag = fullBytes.copyOfRange(bodyLen, fullBytes.size)
        val expectedTag = computeIntegrityTag(typeChar, body)
        require(constantTimeEquals(receivedTag, expectedTag)) {
            "Pairing QR integrity check failed (corrupted or tampered QR code)"
        }

        if (typeChar == 'p') {
            return decodeCosignRequestBody(body)
        }

        val reader = StrictReader(body)
        val version = reader.readU8()
        if (typeChar == 'k') {
            require(version == VERSION) { "Unsupported pairing protocol version $version" }
        } else {
            require(version == VERSION || version == VERSION_POOL) {
                "Unsupported pairing protocol version $version"
            }
        }
        val network = networkFromWireByte(reader.readU8())

        val message: PairingMessage = when (typeChar) {
            'i' -> {
                val sessionId = reader.readBytes(SESSION_ID_LEN)
                require(!isAllZero(sessionId)) { "Invite session_id must not be all zeros" }
                val threshold = reader.readU8()
                val totalKeys = reader.readU8()
                require(totalKeys in 1..ScrupleConstants.MAX_MULTISIG_KEYS) {
                    "Invite total_keys $totalKeys out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
                }
                require(threshold in 1..totalKeys) {
                    "Invite threshold $threshold out of range 1..=$totalKeys"
                }
                val vaultName = reader.readLabel()
                val initiatorRole = CosignerRole.fromWireId(reader.readU8())
                val initiatorLabel = reader.readLabel()
                val initiatorPubkey = reader.readBytes(ScrupleConstants.PK_LEN)
                val cbLen = reader.readU8()
                require(cbLen <= MAX_CALLBACK_URL_BYTES) {
                    "Invite callback_url length $cbLen exceeds $MAX_CALLBACK_URL_BYTES"
                }
                val cbBytes = reader.readBytes(cbLen)
                val callbackUrl = if (cbLen == 0) {
                    null
                } else {
                    val s = decodeStrictAscii(cbBytes)
                    require(isValidPrivateLanCallbackUrl(s)) {
                        "Invite callback_url '$s' is not a valid private-LAN /pair URL"
                    }
                    s
                }
                val account: Long
                val poolSize: Int
                if (version == VERSION_POOL) {
                    account = reader.readU32Le()
                    poolSize = reader.readU16Le()
                    require(poolSize in 1..VaultCosigner.MAX_VAULT_POOL_SIZE) {
                        "v2 Invite pool_size $poolSize out of range"
                    }
                } else {
                    account = 0L
                    poolSize = 1
                }
                Invite(
                    network = network,
                    sessionId = sessionId,
                    threshold = threshold,
                    totalKeys = totalKeys,
                    vaultName = vaultName,
                    initiatorRole = initiatorRole,
                    initiatorLabel = initiatorLabel,
                    initiatorPubkey = initiatorPubkey,
                    callbackUrl = callbackUrl,
                    account = account,
                    poolSize = poolSize,
                )
            }
            'r' -> {
                val sessionId = reader.readBytes(SESSION_ID_LEN)
                require(!isAllZero(sessionId)) { "Response session_id must not be all zeros" }
                val role = CosignerRole.fromWireId(reader.readU8())
                val label = reader.readLabel()
                val pubkey = reader.readBytes(ScrupleConstants.PK_LEN)
                val popSig = reader.readBytes(ScrupleConstants.SIG_LEN)
                val extra = if (version == VERSION_POOL) {
                    val count = reader.readU16Le()
                    require(1 + count <= VaultCosigner.MAX_VAULT_POOL_SIZE) {
                        "v2 Response pool_size ${1 + count} exceeds max"
                    }
                    List(count) { reader.readBytes(ScrupleConstants.PK_LEN) }
                } else {
                    emptyList()
                }
                Response(
                    network = network,
                    sessionId = sessionId,
                    cosignerRole = role,
                    cosignerLabel = label,
                    cosignerPubkey = pubkey,
                    popSig = popSig,
                    extraPubkeys = extra,
                )
            }
            'v' -> {
                val sessionId = reader.readBytes(SESSION_ID_LEN)
                val threshold = reader.readU8()
                val totalKeys = reader.readU8()
                require(totalKeys in 1..ScrupleConstants.MAX_MULTISIG_KEYS) {
                    "FinalVault total_keys $totalKeys out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
                }
                require(threshold in 1..totalKeys) {
                    "FinalVault threshold $threshold out of range 1..=$totalKeys"
                }
                val vaultName = reader.readLabel()
                val account: Long
                val poolSize: Int
                if (version == VERSION_POOL) {
                    account = reader.readU32Le()
                    poolSize = reader.readU16Le()
                    require(poolSize in 1..VaultCosigner.MAX_VAULT_POOL_SIZE) {
                        "v2 FinalVault pool_size $poolSize out of range"
                    }
                } else {
                    account = 0L
                    poolSize = 1
                }
                val cosigners = ArrayList<FinalCosigner>(totalKeys)
                repeat(totalKeys) {
                    val role = CosignerRole.fromWireId(reader.readU8())
                    val label = reader.readLabel()
                    val pubkey = reader.readBytes(ScrupleConstants.PK_LEN)
                    val extra: List<ByteArray>
                    val reserve: List<ByteArray>
                    if (version == VERSION_POOL) {
                        extra = List(poolSize - 1) { reader.readBytes(ScrupleConstants.PK_LEN) }
                        val resCount = reader.readU16Le()
                        require(poolSize + resCount <= VaultCosigner.MAX_VAULT_POOL_SIZE) {
                            "v2 FinalVault backup_reserve exceeds max"
                        }
                        reserve = List(resCount) { reader.readBytes(ScrupleConstants.PK_LEN) }
                    } else {
                        extra = emptyList()
                        reserve = emptyList()
                    }
                    cosigners.add(
                        FinalCosigner(
                            role = role,
                            label = label,
                            pubkey = pubkey,
                            extraPubkeys = extra,
                            backupReserve = reserve,
                        )
                    )
                }
                validateCosignersCanonical(threshold, cosigners)
                FinalVault(
                    network = network,
                    sessionId = sessionId,
                    threshold = threshold,
                    vaultName = vaultName,
                    cosigners = cosigners,
                    account = account,
                )
            }
            'k' -> {
                val role = CosignerRole.fromWireId(reader.readU8())
                val label = reader.readLabel()
                val pubkey = reader.readBytes(ScrupleConstants.PK_LEN)
                val popSig = reader.readBytes(ScrupleConstants.SIG_LEN)
                KeyShare(
                    network = network,
                    cosignerRole = role,
                    cosignerLabel = label,
                    cosignerPubkey = pubkey,
                    popSig = popSig,
                )
            }
            else -> throw IllegalArgumentException("Unsupported pairing QR type '$typeChar'")
        }

        require(reader.remaining == 0) {
            "Unexpected trailing bytes (${reader.remaining}) in pairing QR payload"
        }
        return message
    }

    private fun decodeCosignRequestBody(body: ByteArray): CosignRequest {
        val dec = BinaryDecoder(body)
        val version = dec.readU8()
        require(version == VERSION) { "Unsupported pairing protocol version $version" }
        val network = networkFromWireByte(dec.readU8())

        // 1. Multisig descriptors
        val descCount = dec.readVarintInt(ScrupleConstants.MAX_TX_IO)
        val descriptors = ArrayList<MultisigConfig>(descCount)
        val descHashes = ArrayList<ByteArray>(descCount)
        repeat(descCount) {
            val threshold = dec.readU8()
            val numKeys = dec.readU8()
            require(numKeys in 1..ScrupleConstants.MAX_MULTISIG_KEYS) {
                "Descriptor key count $numKeys out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
            }
            val pubkeys = ArrayList<ByteArray>(numKeys)
            repeat(numKeys) { i ->
                val pk = dec.readExact(ScrupleConstants.PK_LEN)
                if (i > 0 && compareUnsignedBytes(pubkeys[i - 1], pk) >= 0) {
                    throw IllegalArgumentException(
                        "Descriptor pubkeys must be strictly sorted ascending without duplicates"
                    )
                }
                pubkeys.add(pk)
            }
            val desc = MultisigConfig(threshold = threshold, pubkeys = pubkeys)
            desc.validate()
            descriptors.add(desc)
            descHashes.add(desc.addrHash())
        }

        // 2. Spent inputs
        val inputCount = dec.readVarintInt(ScrupleConstants.MAX_TX_IO)
        val spentInputs = ArrayList<PartialInput>(inputCount)
        repeat(inputCount) {
            val height = dec.readVarint()
            val txIndex = dec.readVarintBounded(0xFFFF_FFFFL).toInt()
            val outIndex = dec.readVarintBounded(0xFFFF_FFFFL).toInt()
            val txid = dec.readExact(ScrupleConstants.HASH_LEN)
            val flags = dec.readU8()
            require((flags and 0x3F) == 0) { "Reserved bits set in input flags 0x%02x".format(flags) }
            val isCoinbase = (flags and 0x80) != 0
            val usesDescRef = (flags and 0x40) != 0
            val addrVersion: Int
            val addrHash: ByteArray
            if (usesDescRef) {
                val idx = dec.readU8()
                require(idx < descHashes.size) { "Input descriptor ref $idx out of bounds" }
                addrVersion = ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1
                addrHash = descHashes[idx].copyOf()
            } else {
                addrVersion = dec.readU8()
                addrHash = dec.readExact(ScrupleConstants.HASH_LEN)
            }
            val amount = dec.readVarint()
            spentInputs.add(
                PartialInput(
                    outpoint = OutPoint(height = height, txIndex = txIndex, outIndex = outIndex),
                    utxo = Utxo(
                        txid = txid,
                        output = TxOutput(addrVersion = addrVersion, addrHash = addrHash, amount = amount),
                        isCoinbase = isCoinbase,
                    ),
                ),
            )
        }

        // 3. Outputs
        val outputCount = dec.readVarintInt(ScrupleConstants.MAX_TX_IO)
        val outputs = ArrayList<TxOutput>(outputCount)
        repeat(outputCount) {
            val mode = dec.readU8()
            val addrVersion: Int
            val addrHash: ByteArray
            when (mode) {
                0x00 -> {
                    addrVersion = dec.readU8()
                    addrHash = dec.readExact(ScrupleConstants.HASH_LEN)
                }
                0x01 -> {
                    val idx = dec.readU8()
                    require(idx < descHashes.size) { "Output descriptor ref $idx out of bounds" }
                    addrVersion = ScrupleConstants.ADDR_VERSION_MULTISIG_SQISIGN_L1
                    addrHash = descHashes[idx].copyOf()
                }
                else -> throw IllegalArgumentException("Unknown output address mode 0x%02x".format(mode))
            }
            val amount = dec.readVarint()
            outputs.add(TxOutput(addrVersion = addrVersion, addrHash = addrHash, amount = amount))
        }

        // 4. Signatures
        val maxSigs = ScrupleConstants.MAX_TX_IO * ScrupleConstants.MAX_MULTISIG_KEYS
        val sigCount = dec.readVarintInt(maxSigs)
        val signatures = ArrayList<PartialSig>(sigCount)
        repeat(sigCount) {
            val mode = dec.readU8()
            val ah: ByteArray
            val pk: ByteArray
            val sig: ByteArray
            when (mode) {
                0x00 -> {
                    ah = dec.readExact(ScrupleConstants.HASH_LEN)
                    pk = dec.readExact(ScrupleConstants.PK_LEN)
                    sig = dec.readExact(ScrupleConstants.SIG_LEN)
                }
                0x01 -> {
                    val dIdx = dec.readU8()
                    val kIdx = dec.readU8()
                    sig = dec.readExact(ScrupleConstants.SIG_LEN)
                    require(dIdx < descHashes.size) { "Signature descriptor ref $dIdx out of bounds" }
                    require(kIdx < descriptors[dIdx].pubkeys.size) { "Signature pubkey ref $kIdx out of bounds" }
                    ah = descHashes[dIdx]
                    pk = descriptors[dIdx].pubkeys[kIdx]
                }
                else -> throw IllegalArgumentException("Unknown signature mode 0x%02x".format(mode))
            }
            signatures.add(
                PartialSig(
                    addrHashHex = HexCodec.encode(ah),
                    pubkeyHex = HexCodec.encode(pk),
                    sigHex = HexCodec.encode(sig),
                ),
            )
        }

        dec.ensureEof()
        val partialTx = PartialTx(
            spentInputs = spentInputs,
            outputs = outputs,
            multisigDescriptors = descriptors,
            signatures = signatures,
        )
        MultisigBuilder.validate(partialTx)
        return CosignRequest(network = network, partialTx = partialTx)
    }

    // -----------------------------------------------------------------------
    // Strict RFC 4648 §5 Base64url (No Padding, Reject Non-Canonical Bits)
    // -----------------------------------------------------------------------

    fun encodeBase64Url(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder((input.size * 4 + 2) / 3)
        var i = 0
        while (i + 3 <= input.size) {
            val b0 = input[i].toInt() and 0xFF
            val b1 = input[i + 1].toInt() and 0xFF
            val b2 = input[i + 2].toInt() and 0xFF
            sb.append(BASE64URL_ALPHABET[b0 ushr 2])
            sb.append(BASE64URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(BASE64URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            sb.append(BASE64URL_ALPHABET[b2 and 0x3F])
            i += 3
        }
        val rem = input.size - i
        if (rem == 1) {
            val b0 = input[i].toInt() and 0xFF
            sb.append(BASE64URL_ALPHABET[b0 ushr 2])
            sb.append(BASE64URL_ALPHABET[(b0 and 0x03) shl 4])
        } else if (rem == 2) {
            val b0 = input[i].toInt() and 0xFF
            val b1 = input[i + 1].toInt() and 0xFF
            sb.append(BASE64URL_ALPHABET[b0 ushr 2])
            sb.append(BASE64URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            sb.append(BASE64URL_ALPHABET[(b1 and 0x0F) shl 2])
        }
        return sb.toString()
    }

    fun decodeBase64UrlStrict(encoded: String): ByteArray {
        val len = encoded.length
        if (len == 0) return ByteArray(0)
        val rem = len % 4
        require(rem != 1) { "Invalid base64url length $len" }

        val fullGroups = len / 4
        val outLen = fullGroups * 3 + when (rem) {
            2 -> 1
            3 -> 2
            else -> 0
        }
        val out = ByteArray(outLen)
        var inPos = 0
        var outPos = 0

        fun decodeChar(idx: Int): Int {
            val ch = encoded[idx]
            val code = ch.code
            if (code >= 128) throw IllegalArgumentException("Invalid base64url character '$ch'")
            val v = BASE64URL_DECODE_TABLE[code]
            if (v < 0) throw IllegalArgumentException("Invalid base64url character '$ch'")
            return v
        }

        repeat(fullGroups) {
            val c0 = decodeChar(inPos)
            val c1 = decodeChar(inPos + 1)
            val c2 = decodeChar(inPos + 2)
            val c3 = decodeChar(inPos + 3)
            out[outPos] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            out[outPos + 1] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            out[outPos + 2] = (((c2 and 0x03) shl 6) or c3).toByte()
            inPos += 4
            outPos += 3
        }

        if (rem == 2) {
            val c0 = decodeChar(inPos)
            val c1 = decodeChar(inPos + 1)
            require((c1 and 0x0F) == 0) { "Non-canonical trailing bits in base64url" }
            out[outPos] = ((c0 shl 2) or (c1 ushr 4)).toByte()
        } else if (rem == 3) {
            val c0 = decodeChar(inPos)
            val c1 = decodeChar(inPos + 1)
            val c2 = decodeChar(inPos + 2)
            require((c2 and 0x03) == 0) { "Non-canonical trailing bits in base64url" }
            out[outPos] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            out[outPos + 1] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
        }

        return out
    }

    // -----------------------------------------------------------------------
    // Internal Wire Framing & Validation Helpers
    // -----------------------------------------------------------------------

    private fun framePayload(typeChar: Char, body: ByteArray): String {
        val tag = computeIntegrityTag(typeChar, body)
        val combined = ByteArray(body.size + TAG_LEN)
        System.arraycopy(body, 0, combined, 0, body.size)
        System.arraycopy(tag, 0, combined, body.size, TAG_LEN)
        return "$SCHEME:$typeChar:${encodeBase64Url(combined)}"
    }

    private fun computeIntegrityTag(typeChar: Char, body: ByteArray): ByteArray {
        val full = Blake3.domainHash(
            DOMAIN_QR_TAG,
            byteArrayOf(typeChar.code.toByte()),
            body,
        )
        return full.copyOfRange(0, TAG_LEN)
    }

    private fun writeLabel(enc: BinaryEncoder, label: String) {
        validateLabelString(label)
        val bytes = label.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_LABEL_BYTES) {
            "Label '$label' exceeds $MAX_LABEL_BYTES UTF-8 bytes (${bytes.size})"
        }
        enc.writeU8(bytes.size)
        enc.writeBytes(bytes)
    }

    fun validateLabelString(label: String) {
        val bytes = label.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_LABEL_BYTES) {
            "Label exceeds $MAX_LABEL_BYTES UTF-8 bytes"
        }
        for (ch in label) {
            require(ch.code >= 0x20 && ch.code != 0x7F) {
                "Label contains forbidden ASCII control character"
            }
        }
    }

    /** Trim and safely truncate a user-entered label to at most 32 UTF-8 bytes without control chars. */
    fun sanitizeLabelForWire(raw: String, fallback: String): String {
        val filtered = raw.trim().filter { it.code >= 0x20 && it.code != 0x7F }
        val candidate = filtered.ifEmpty { fallback }
        val sb = StringBuilder()
        var byteCount = 0
        for (ch in candidate) {
            val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (byteCount + chBytes > MAX_LABEL_BYTES) break
            sb.append(ch)
            byteCount += chBytes
        }
        return sb.toString().ifEmpty { fallback.take(MAX_LABEL_BYTES) }
    }

    private fun validateCosignersCanonical(threshold: Int, cosigners: List<FinalCosigner>) {
        require(cosigners.isNotEmpty() && cosigners.size <= ScrupleConstants.MAX_MULTISIG_KEYS) {
            "Cosigner count ${cosigners.size} out of range 1..=${ScrupleConstants.MAX_MULTISIG_KEYS}"
        }
        require(threshold in 1..cosigners.size) {
            "Threshold $threshold out of range 1..=${cosigners.size}"
        }
        val expectedExtra = cosigners[0].extraPubkeys.size
        require(1 + expectedExtra <= VaultCosigner.MAX_VAULT_POOL_SIZE) {
            "FinalVault pool_size ${1 + expectedExtra} exceeds max"
        }
        for (i in cosigners.indices) {
            val c = cosigners[i]
            validateLabelString(c.label)
            require(c.pubkey.size == ScrupleConstants.PK_LEN) {
                "Cosigner[$i] pubkey must be ${ScrupleConstants.PK_LEN} bytes"
            }
            require(c.extraPubkeys.size == expectedExtra) {
                "Mismatched cosigner pool sizes (${1 + c.extraPubkeys.size} vs ${1 + expectedExtra})"
            }
            for (pk in c.extraPubkeys) {
                require(pk.size == ScrupleConstants.PK_LEN) { "Cosigner[$i] extra pubkey must be 83 bytes" }
            }
            for (pk in c.backupReserve) {
                require(pk.size == ScrupleConstants.PK_LEN) { "Cosigner[$i] reserve pubkey must be 83 bytes" }
            }
            if (i > 0 && compareUnsignedBytes(cosigners[i - 1].pubkey, c.pubkey) >= 0) {
                throw IllegalArgumentException(
                    "FinalVault cosigners must be strictly sorted ascending by pubkey without duplicates"
                )
            }
        }
        // Enforce per-index pubkey uniqueness across all cosigners for every rotated index `1..poolSize`.
        for (extraIdx in 0 until expectedExtra) {
            for (i in cosigners.indices) {
                val pkI = cosigners[i].extraPubkeys[extraIdx]
                for (j in (i + 1) until cosigners.size) {
                    if (pkI.contentEquals(cosigners[j].extraPubkeys[extraIdx])) {
                        throw IllegalArgumentException(
                            "Duplicate cosigner public key at rotated pool index ${extraIdx + 1}"
                        )
                    }
                }
            }
        }
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid UTF-8 in label", e)
        }
    }

    private fun decodeStrictAscii(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            require(v in 0x20..0x7E) { "Non-printable or non-ASCII byte 0x%02x in URL".format(v) }
            sb.append(v.toChar())
        }
        return sb.toString()
    }

    private fun isAllZero(bytes: ByteArray): Boolean = bytes.all { it == 0.toByte() }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or ((a[i].toInt() and 0xFF) xor (b[i].toInt() and 0xFF))
        }
        return diff == 0
    }

    private fun readU32BeUnsigned(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
    }

    private class StrictReader(private val data: ByteArray) {
        private var pos = 0
        val remaining: Int get() = data.size - pos

        fun readU8(): Int {
            require(remaining >= 1) { "Unexpected end of pairing QR payload" }
            return data[pos++].toInt() and 0xFF
        }

        fun readU16Le(): Int {
            val b0 = readU8()
            val b1 = readU8()
            return b0 or (b1 shl 8)
        }

        fun readU32Le(): Long {
            val b0 = readU8().toLong()
            val b1 = readU8().toLong()
            val b2 = readU8().toLong()
            val b3 = readU8().toLong()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun readBytes(len: Int): ByteArray {
            require(len >= 0 && remaining >= len) { "Unexpected end of pairing QR payload (need $len bytes)" }
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun readLabel(): String {
            val len = readU8()
            require(len <= MAX_LABEL_BYTES) { "Label length $len exceeds $MAX_LABEL_BYTES" }
            val bytes = readBytes(len)
            val s = decodeStrictUtf8(bytes)
            validateLabelString(s)
            return s
        }
    }

    // -----------------------------------------------------------------------
    // Chunked Animated QR Framing (`xslms1:c:<id4hex>:<seq>/<total>:<chunk>`)
    // -----------------------------------------------------------------------

    fun chunkedQrTransferId(innerPayload: String): ByteArray {
        val h = Blake3.domainHash(DOMAIN_CHUNK_ID, innerPayload.toByteArray(Charsets.US_ASCII))
        return byteArrayOf(h[0], h[1])
    }

    fun isChunkFrame(raw: String): Boolean {
        val t = raw.trim()
        return t.length >= 9 && t.substring(0, 9).equals("xslms1:c:", ignoreCase = true)
    }

    fun encodeChunkedQr(
        innerPayload: String,
        maxChunkChars: Int = DEFAULT_QR_CHUNK_CHARS,
    ): List<String> {
        val cap = maxChunkChars.coerceAtLeast(64)
        if (innerPayload.length <= cap) return listOf(innerPayload)
        for (ch in innerPayload) {
            require(ch.code in 0x20..0x7E) { "Chunked QR payload must be printable ASCII" }
        }
        val idHex = HexCodec.encode(chunkedQrTransferId(innerPayload)).lowercase()
        val total = (innerPayload.length + cap - 1) / cap
        require(total <= MAX_QR_CHUNKS) { "Payload requires $total QR chunks, exceeding max $MAX_QR_CHUNKS" }
        val frames = ArrayList<String>(total)
        var i = 0
        var seq = 1
        while (i < innerPayload.length) {
            val end = minOf(innerPayload.length, i + cap)
            frames.add("$SCHEME:c:$idHex:$seq/$total:${innerPayload.substring(i, end)}")
            i = end
            seq++
        }
        return frames
    }

    data class ChunkedQrProgress(
        val transferIdHex: String,
        val received: Int,
        val total: Int,
        val completed: String? = null,
    )

    class ChunkedQrAssembler {
        private var transferIdHex: String? = null
        private var total: Int = 0
        private var chunks: Array<String?> = emptyArray()

        fun reset() {
            transferIdHex = null
            total = 0
            chunks = emptyArray()
        }

        fun feed(raw: String): ChunkedQrProgress {
            val trimmed = raw.trim()
            val parts = trimmed.split(':', limit = 5)
            require(parts.size == 5) { "Invalid chunked QR frame format" }
            require(parts[0].equals(SCHEME, ignoreCase = true) && parts[1].equals("c", ignoreCase = true)) {
                "Expected xslms1:c: chunk prefix"
            }
            val idStr = parts[2].lowercase()
            require(idStr.length == 4 && idStr.all { it in '0'..'9' || it in 'a'..'f' }) {
                "Chunk transfer id must be 4 hex chars"
            }
            val slash = parts[3].indexOf('/')
            require(slash > 0) { "Expected <seq>/<total> in chunk header" }
            val seq = parts[3].substring(0, slash).toIntOrNull()
                ?: throw IllegalArgumentException("Invalid chunk seq")
            val tot = parts[3].substring(slash + 1).toIntOrNull()
                ?: throw IllegalArgumentException("Invalid chunk total")
            require(tot in 1..MAX_QR_CHUNKS && seq in 1..tot) {
                "Invalid chunk $seq/$tot"
            }
            val data = parts[4]
            require(data.isNotEmpty()) { "Empty chunk data" }

            if (transferIdHex != idStr || total != tot) {
                transferIdHex = idStr
                total = tot
                chunks = arrayOfNulls(tot)
            }
            chunks[seq - 1] = data
            val got = chunks.count { it != null }
            if (got < tot) {
                return ChunkedQrProgress(idStr, got, tot, null)
            }
            val assembled = buildString {
                for (c in chunks) append(c)
            }
            val expectedHex = HexCodec.encode(chunkedQrTransferId(assembled)).lowercase()
            reset()
            require(expectedHex == idStr) { "Chunked QR integrity check failed" }
            return ChunkedQrProgress(idStr, tot, tot, assembled)
        }
    }

    /**
     * Encode an ultra-compact (~45 char, QR v3 29x29) reverse-LAN handoff pointer
     * (`xslms1:l:<16-hex-session>@<rfc1918-ip>:<port>`) so a PC behind a strict inbound firewall
     * can scan this giant QR in <0.1s and make an OUTBOUND LAN TCP connection to fetch the phone's
     * full keypool and later push the Final Vault automatically.
     */
    fun encodeLanHandoff(sessionId: ByteArray, ipv4: String, port: Int): String {
        require(sessionId.size == SESSION_ID_LEN && sessionId.any { it != 0.toByte() }) {
            "LAN handoff sessionId must be 8 non-zero bytes"
        }
        require(port in 1024..65535) { "LAN handoff port must be in 1024..65535" }
        val cleanIp = ipv4.trim()
        require(isValidPrivateLanCallbackUrl("http://$cleanIp:$port/pair")) {
            "LAN handoff IP must be a private RFC 1918 IPv4 address"
        }
        return "$SCHEME:l:${HexCodec.encode(sessionId).lowercase()}@$cleanIp:$port"
    }

    /**
     * Discover this phone's private RFC 1918 Wi-Fi IPv4 address, preferring the same `/24` subnet
     * as [preferredPeerUrl] (e.g. PC's `http://192.168.0.170:18334/pair`) and `wlan*` interfaces.
     */
    fun discoverLocalWifiIpv4(preferredPeerUrl: String? = null): String? {
        val peerIp = preferredPeerUrl
            ?.trim()
            ?.removePrefix("http://")
            ?.substringBefore(':')
            ?.substringBefore('/')
        val peerParts = peerIp?.split('.')?.takeIf { it.size == 4 }

        val candidates = ArrayList<Pair<Int, String>>()
        val ifaces = runCatching { java.net.NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return null
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            val up = runCatching { nif.isUp && !nif.isLoopback }.getOrDefault(false)
            if (!up) continue
            val name = nif.name.orEmpty().lowercase()
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                    val ip = addr.hostAddress ?: continue
                    if (!isValidPrivateLanCallbackUrl("http://$ip:18334/pair")) continue
                    var score = 0
                    val parts = ip.split('.')
                    if (peerParts != null && parts.size == 4) {
                        if (parts[0] == peerParts[0] && parts[1] == peerParts[1] && parts[2] == peerParts[2]) {
                            score += 100
                        } else if (parts[0] == peerParts[0] && parts[1] == peerParts[1]) {
                            score += 40
                        }
                    }
                    when {
                        name.startsWith("wlan") || name.startsWith("wifi") || name.startsWith("ap") -> score += 30
                        name.startsWith("eth") -> score += 20
                        name.startsWith("rmnet") || name.startsWith("ccmni") ||
                            name.startsWith("tun") || name.startsWith("ppp") ||
                            name.startsWith("dummy") -> score -= 50
                    }
                    candidates.add(score to ip)
                }
            }
        }
        return candidates.maxByOrNull { it.first }?.second
    }
}
