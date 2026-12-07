package com.scruple.wallet.core.crypto

import com.scruple.wallet.core.codec.BinaryEncoder
import com.scruple.wallet.core.codec.HexCodec
import com.scruple.wallet.core.model.KeyRecord
import com.scruple.wallet.core.params.ScrupleConstants
import java.util.Arrays
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic `scruple-hd-v1` HD key derivation (even indices = receive, odd indices = change)
 * and `scruple-ms-hd-v1` multisig HD keypool derivation.
 * Matches `scruple/src/crypto.rs::derive_child_seed` and `derive_multisig_child_seed`.
 */
object ScrupleHd {
    /**
     * Compute `child_seed = BLAKE3("scruple-hd-v1" || master_seed[64] || index_u32_le)`.
     */
    fun deriveChildSeed(masterSeed64: ByteArray, index: Long): ByteArray {
        require(masterSeed64.size == 64) { "BIP-39 master seed must be 64 bytes, got ${masterSeed64.size}" }
        require(index in 0L..0xFFFF_FFFFL) { "HD derivation index out of u32 range: $index" }
        val idxLe = BinaryEncoder(4).apply { writeU32Le(index) }.toByteArray()
        return Blake3.domainHash("scruple-hd-v1", masterSeed64, idxLe)
    }

    /**
     * Compute 32-byte deterministic multisig HD child seed for `(account, index)`.
     * - `(0, 0)` returns [deriveChildSeed(masterSeed64, 0L)] for 100% compatibility with legacy vaults.
     * - All other pairs compute `BLAKE3("scruple-ms-hd-v1" || master_seed[64] || account_u32_le || index_u32_le)`.
     */
    fun deriveMultisigChildSeed(masterSeed64: ByteArray, account: Long, index: Long): ByteArray {
        require(masterSeed64.size == 64) { "BIP-39 master seed must be 64 bytes, got ${masterSeed64.size}" }
        require(account in 0L..0xFFFF_FFFFL) { "HD account out of u32 range: $account" }
        require(index in 0L..0xFFFF_FFFFL) { "HD index out of u32 range: $index" }
        if (account == 0L && index == 0L) {
            return deriveChildSeed(masterSeed64, 0L)
        }
        val meta = BinaryEncoder(8).apply {
            writeU32Le(account)
            writeU32Le(index)
        }.toByteArray()
        return Blake3.domainHash("scruple-ms-hd-v1", masterSeed64, meta)
    }

    /**
     * Derive a multisig SQIsign keypair `(pk, sk)` at `(account, index)`. Caller MUST zeroize `sk`.
     */
    fun deriveMultisigKeypair(
        masterSeed64: ByteArray,
        account: Long,
        index: Long,
        backend: SqisignBackend = NativeSqisignBackend,
    ): Pair<ByteArray, ByteArray> {
        val childSeed = deriveMultisigChildSeed(masterSeed64, account, index)
        return try {
            backend.keypairFromSeed32(childSeed)
        } finally {
            Arrays.fill(childSeed, 0)
        }
    }

    /**
     * Derive ONLY the 83-byte SQIsign public key at multisig `(account, index)`, zeroizing `sk`.
     */
    fun deriveMultisigPubkey(
        masterSeed64: ByteArray,
        account: Long,
        index: Long,
        backend: SqisignBackend = NativeSqisignBackend,
    ): ByteArray {
        val (pk, sk) = deriveMultisigKeypair(masterSeed64, account, index, backend)
        Arrays.fill(sk, 0)
        return pk
    }

    /**
     * Derive a contiguous pool of [count] multisig public keys starting at [startIndex] in parallel
     * across available CPU cores, immediately zeroizing every temporary secret key.
     */
    fun deriveMultisigPubkeyPool(
        masterSeed64: ByteArray,
        account: Long,
        startIndex: Long,
        count: Int,
        backend: SqisignBackend = NativeSqisignBackend,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null,
    ): List<ByteArray> {
        require(count >= 0) { "pool count must be non-negative" }
        if (count == 0) return emptyList()
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8).coerceAtMost(count)
        if (cores <= 1 || count < 4) {
            val out = ArrayList<ByteArray>(count)
            for (i in 0 until count) {
                out.add(deriveMultisigPubkey(masterSeed64, account, startIndex + i.toLong(), backend))
                onProgress?.invoke(i + 1, count)
            }
            return out
        }

        val results = arrayOfNulls<ByteArray>(count)
        val completed = AtomicInteger(0)
        val chunkSize = (count + cores - 1) / cores
        val pool = Executors.newFixedThreadPool(cores)
        return try {
            val tasks = ArrayList<Callable<Unit>>(cores)
            for (t in 0 until cores) {
                val from = t * chunkSize
                val to = minOf(count, from + chunkSize)
                if (from >= to) continue
                tasks.add(Callable {
                    for (offset in from until to) {
                        results[offset] = deriveMultisigPubkey(
                            masterSeed64 = masterSeed64,
                            account = account,
                            index = startIndex + offset.toLong(),
                            backend = backend,
                        )
                        val doneNow = completed.incrementAndGet()
                        onProgress?.invoke(doneNow, count)
                    }
                })
            }
            val futures = pool.invokeAll(tasks)
            for (f in futures) f.get()
            results.map { it!! }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Deterministically derive a [KeyRecord] at HD [index] using [backend].
     * Stores `address` in legacy `xsl1:<64-hex>` format for 100% desktop `wallet.json` compatibility.
     */
    fun deriveKeyAt(
        masterSeed64: ByteArray,
        index: Long,
        backend: SqisignBackend = NativeSqisignBackend,
    ): KeyRecord {
        val childSeed = deriveChildSeed(masterSeed64, index)
        var skBytes: ByteArray? = null
        return try {
            val (pk, sk) = backend.keypairFromSeed32(childSeed)
            skBytes = sk
            val addrHash = AddressCodec.addressHashFromPubkey(pk)
            KeyRecord(
                index = index,
                address = AddressCodec.formatLegacy(ScrupleConstants.ADDR_VERSION_SQISIGN_L1, addrHash),
                addrHashHex = HexCodec.encode(addrHash),
                pubkeyHex = HexCodec.encode(pk),
                secretKeyHex = HexCodec.encode(sk),
            )
        } finally {
            Arrays.fill(childSeed, 0)
            skBytes?.let { Arrays.fill(it, 0) }
        }
    }

    fun isReceiveIndex(index: Long): Boolean = (index and 1L) == 0L
    fun isChangeIndex(index: Long): Boolean = (index and 1L) == 1L
}
