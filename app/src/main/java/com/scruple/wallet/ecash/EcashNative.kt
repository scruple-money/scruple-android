package com.scruple.wallet.ecash

/**
 * JNI bridge to `libscruple_ecash.so`, embedding `scruple-cash-wallet` (SIP-0002 v1.1
 * 100% post-quantum federated Scruple eCash: Winterfell BLAKE3 STARKs, FIPS-204 ML-DSA-65
 * quorum attestations, 3M > 2N validation, 1,024-leaf privacy subtrees, mandatory swap-on-receipt,
 * confirmation-atomic melts, and BIP-39 ChaCha20-Poly1305 seed recovery).
 */
object EcashNative {

    private val loaded: Boolean = run {
        // Avoid loading native cdylib inside Robolectric's SandboxClassLoader to prevent
        // JVM UnsatisfiedLinkError ("already loaded in another classloader").
        val loaderName = EcashNative::class.java.classLoader?.javaClass?.name.orEmpty()
        if (loaderName.contains("robolectric", ignoreCase = true)) {
            false
        } else {
            runCatching {
                System.loadLibrary("scruple_ecash")
                true
            }.getOrDefault(false)
        }
    }

    fun isAvailable(): Boolean = loaded

    private fun requireLoaded() {
        check(loaded) { "Native library libscruple_ecash is not loaded" }
    }

    fun openOrInit(
        walletDir: String,
        network: String,
        mnemonic: String?,
        passphrase: String?,
        defaultSoftCapGrains: Long,
    ): String {
        requireLoaded()
        return nativeOpenOrInit(
            walletDir = walletDir,
            network = network,
            mnemonic = mnemonic.orEmpty(),
            passphrase = passphrase.orEmpty(),
            defaultSoftCapGrains = defaultSoftCapGrains,
        )
    }

    fun close() {
        if (!loaded) return
        nativeClose()
    }

    fun getSnapshot(): String {
        requireLoaded()
        return nativeGetSnapshot()
    }

    fun rekeyPassphrase(
        walletDir: String,
        oldPassphrase: String?,
        newPassphrase: String?,
    ) {
        if (!loaded) return
        nativeRekeyPassphrase(
            walletDir = walletDir,
            oldPassphrase = oldPassphrase.orEmpty(),
            newPassphrase = newPassphrase.orEmpty(),
        )
    }

    fun joinFederation(urlsJson: String, softCapGrains: Long): String {
        requireLoaded()
        return nativeJoinFederation(urlsJson, softCapGrains)
    }

    fun removeFederation(fedIdHex: String): String {
        requireLoaded()
        return nativeRemoveFederation(fedIdHex)
    }

    fun setSoftBalanceCap(fedIdHex: String, capGrains: Long): String {
        requireLoaded()
        return nativeSetSoftBalanceCap(fedIdHex, capGrains)
    }

    fun syncFederation(fedIdHex: String): String {
        requireLoaded()
        return nativeSyncFederation(fedIdHex)
    }

    fun mintQuote(fedIdHex: String, amountGrains: Long): String {
        requireLoaded()
        return nativeMintQuote(fedIdHex, amountGrains)
    }

    fun pollMintQuote(fedIdHex: String, quoteId: String): String {
        requireLoaded()
        return nativePollMintQuote(fedIdHex, quoteId)
    }

    fun mintClaim(fedIdHex: String, quoteId: String): String {
        requireLoaded()
        return nativeMintClaim(fedIdHex, quoteId)
    }

    fun send(fedIdHex: String, amountGrains: Long, memo: String): String {
        requireLoaded()
        return nativeSend(fedIdHex, amountGrains, memo)
    }

    fun receive(tokenStr: String): String {
        requireLoaded()
        return nativeReceive(tokenStr)
    }

    fun melt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: String,
        useRefundNote: Boolean,
    ): String {
        requireLoaded()
        return nativeMelt(fedIdHex, address, amountGrains, speed, useRefundNote)
    }

    fun pollMelt(fedIdHex: String, quoteId: String): String {
        requireLoaded()
        return nativePollMelt(fedIdHex, quoteId)
    }

    fun restoreFederation(fedIdHex: String, gapLimit: Int): String {
        requireLoaded()
        return nativeRestoreFederation(fedIdHex, gapLimit)
    }

    fun migrateRetiredNotes(fedIdHex: String): String {
        requireLoaded()
        return nativeMigrateRetiredNotes(fedIdHex)
    }

    fun decodeTokenPreview(tokenStr: String): String {
        requireLoaded()
        return nativeDecodeTokenPreview(tokenStr)
    }

    fun recoverPending(): String {
        requireLoaded()
        return nativeRecoverPending()
    }

    fun reclaimSentToken(sentId: String): String {
        requireLoaded()
        return nativeReclaimSentToken(sentId)
    }

    fun dismissSentToken(sentId: String): String {
        requireLoaded()
        return nativeDismissSentToken(sentId)
    }

    fun exportMnemonic(): String {
        requireLoaded()
        return nativeExportMnemonic()
    }

    @JvmStatic
    private external fun nativeOpenOrInit(
        walletDir: String,
        network: String,
        mnemonic: String,
        passphrase: String,
        defaultSoftCapGrains: Long,
    ): String

    @JvmStatic
    private external fun nativeClose()

    @JvmStatic
    private external fun nativeGetSnapshot(): String

    @JvmStatic
    private external fun nativeRekeyPassphrase(
        walletDir: String,
        oldPassphrase: String,
        newPassphrase: String,
    )

    @JvmStatic
    private external fun nativeJoinFederation(urlsJson: String, softCapGrains: Long): String

    @JvmStatic
    private external fun nativeRemoveFederation(fedIdHex: String): String

    @JvmStatic
    private external fun nativeSetSoftBalanceCap(fedIdHex: String, capGrains: Long): String

    @JvmStatic
    private external fun nativeSyncFederation(fedIdHex: String): String

    @JvmStatic
    private external fun nativeMintQuote(fedIdHex: String, amountGrains: Long): String

    @JvmStatic
    private external fun nativePollMintQuote(fedIdHex: String, quoteId: String): String

    @JvmStatic
    private external fun nativeMintClaim(fedIdHex: String, quoteId: String): String

    @JvmStatic
    private external fun nativeSend(fedIdHex: String, amountGrains: Long, memo: String): String

    @JvmStatic
    private external fun nativeReceive(tokenStr: String): String

    @JvmStatic
    private external fun nativeMelt(
        fedIdHex: String,
        address: String,
        amountGrains: Long,
        speed: String,
        useRefundNote: Boolean,
    ): String

    @JvmStatic
    private external fun nativePollMelt(fedIdHex: String, quoteId: String): String

    @JvmStatic
    private external fun nativeRestoreFederation(fedIdHex: String, gapLimit: Int): String

    @JvmStatic
    private external fun nativeMigrateRetiredNotes(fedIdHex: String): String

    @JvmStatic
    private external fun nativeDecodeTokenPreview(tokenStr: String): String

    @JvmStatic
    private external fun nativeRecoverPending(): String

    @JvmStatic
    private external fun nativeReclaimSentToken(sentId: String): String

    @JvmStatic
    private external fun nativeDismissSentToken(sentId: String): String

    @JvmStatic
    private external fun nativeExportMnemonic(): String
}
