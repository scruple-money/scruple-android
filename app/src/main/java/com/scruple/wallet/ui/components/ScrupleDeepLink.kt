package com.scruple.wallet.ui.components

import com.scruple.wallet.core.crypto.AddressCodec
import com.scruple.wallet.core.params.ScrupleConstants
import java.net.URLDecoder

/**
 * Parsed external `scruple:` / `scruples:` / `xsl:` protocol URI (`ACTION_VIEW` deep link from another app or browser).
 */
sealed interface ScrupleDeepLink {
    /** Open the wallet home screen (`scruple:`, `scruple://`, `scruple://open`, `scruple://wallet`). */
    data object OpenWallet : ScrupleDeepLink

    /** Open the Receive sheet (`scruple://receive`, `scruple:receive`). */
    data object Receive : ScrupleDeepLink

    /**
     * Open the Send sheet, optionally prefilled with a validated Scruple recipient address
     * and optional positive decimal XSL amount.
     *
     * Never triggers automatic signing or broadcasting; the user always reviews and confirms.
     */
    data class Send(
        val address: String? = null,
        val amount: String? = null,
        val label: String? = null,
        val message: String? = null,
    ) : ScrupleDeepLink

    /** A `scruple:` URI that was malformed or failed validation. */
    data class Invalid(val reason: String) : ScrupleDeepLink
}

/**
 * Pure-Kotlin parser for `scruple:`, `scruples:`, and `xsl:` external protocol links.
 *
 * Supported forms (with `scruple:`, `scruples:`, or `xsl:` scheme):
 * - Open wallet: `scruple:`, `scruple://`, `scruple://open`, `scruple://wallet`, `scruples://open`, `xsl://open`
 * - Open receive: `scruple://receive`, `scruple:receive`, `scruples://receive`, `xsl://receive`
 * - Open send: `scruple://send`, `scruple://send?address=<addr>&amount=1.25`
 * - Payment request (BIP-21 style):
 *   - `scruple:<addr>` / `scruple://<addr>` / `scruples:<addr>` / `xsl:<addr>` / `xsl://<addr>`
 *   - `scruple:<addr>?amount=1.25&label=Coffee&message=Order+42`
 *   - `scruple://pay/<addr>?amount=1.25` / `scruple://pay?address=<addr>&amount=1.25`
 *   - `scruple://send/<addr>?amount=1.25`
 *
 * Works with both Bech32m (`xsl1...`, `txsl1...`, `dxsl1...`) and legacy hex
 * (`xsl1:<64-hex>`, `xsl2:<64-hex>`) addresses across all Scruple networks, without ever
 * misinterpreting raw legacy `xsl1:` / `xsl2:` prefixes as URI schemes.
 */
object ScrupleDeepLinkParser {
    const val SCHEME = "scruple"
    const val PLURAL_SCHEME = "scruples"
    const val ALT_SCHEME = "xsl"
    private val SCHEME_PREFIXES = listOf("$SCHEME:", "$PLURAL_SCHEME:", "$ALT_SCHEME:")
    private const val MAX_URI_LENGTH = 2048
    private const val MAX_LABEL_LENGTH = 80
    private const val MAX_MESSAGE_LENGTH = 120
    private val DECIMAL_AMOUNT_REGEX = Regex("^\\d*(\\.\\d+)?$")

    /**
     * Parse [raw] as a `scruple:`, `scruples:`, or `xsl:` deep link.
     *
     * Returns `null` if [raw] is blank or does not use a supported scheme.
     */
    fun parse(raw: String?): ScrupleDeepLink? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val matchedPrefix = SCHEME_PREFIXES.firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
            ?: return null
        if (trimmed.length > MAX_URI_LENGTH) {
            return ScrupleDeepLink.Invalid("Scruple link is too long")
        }

        val withoutScheme = trimmed.substring(matchedPrefix.length)
        val hashIdx = withoutScheme.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) withoutScheme.substring(0, hashIdx) else withoutScheme

        val queryIdx = withoutFragment.indexOf('?')
        val rawBody = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val rawQuery = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else null

        val queryParams = parseQuery(rawQuery)
            ?: return ScrupleDeepLink.Invalid("Conflicting parameters in Scruple link")

        val body = decodePathPercentSafe(
            rawBody.trim().removePrefix("//").trimStart('/').trimEnd('/'),
        ).trim()

        val queryAddress = queryParams.address
        val rawAmount = queryParams.amount
        val label = queryParams.label
        val message = queryParams.message

        // Action routes or empty body
        when (body.lowercase()) {
            "" -> {
                if (queryAddress == null && rawAmount == null) {
                    return ScrupleDeepLink.OpenWallet
                }
                return buildSendLink(
                    address = queryAddress,
                    rawAmount = rawAmount,
                    label = label,
                    message = message,
                    requireAddress = false,
                )
            }
            "open", "wallet" -> return ScrupleDeepLink.OpenWallet
            "receive" -> return ScrupleDeepLink.Receive
            "send" -> return buildSendLink(
                address = queryAddress,
                rawAmount = rawAmount,
                label = label,
                message = message,
                requireAddress = false,
            )
            "pay" -> return buildSendLink(
                address = queryAddress,
                rawAmount = rawAmount,
                label = label,
                message = message,
                requireAddress = true,
            )
        }

        // `scruple://pay/<addr>` or `scruple://send/<addr>`
        val lowerBody = body.lowercase()
        val pathAddress = when {
            lowerBody.startsWith("pay/") -> body.substring("pay/".length).trim().trim('/')
            lowerBody.startsWith("send/") -> body.substring("send/".length).trim().trim('/')
            else -> body
        }

        if (queryAddress != null && !queryAddress.equals(pathAddress, ignoreCase = true)) {
            return ScrupleDeepLink.Invalid("Conflicting recipient addresses in Scruple link")
        }

        return buildSendLink(
            address = pathAddress,
            rawAmount = rawAmount,
            label = label,
            message = message,
            requireAddress = true,
        )
    }

    private fun buildSendLink(
        address: String?,
        rawAmount: String?,
        label: String?,
        message: String?,
        requireAddress: Boolean,
    ): ScrupleDeepLink {
        val cleanAddress = address?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanAddress == null) {
            if (requireAddress) {
                return ScrupleDeepLink.Invalid("Scruple payment link is missing a recipient address")
            }
        } else {
            val validAddress = runCatching { AddressCodec.parseAddressWithNetwork(cleanAddress) }.isSuccess
            if (!validAddress) {
                return ScrupleDeepLink.Invalid("Invalid Scruple address in link")
            }
        }

        val validatedAmount = if (rawAmount != null) {
            validatePositiveXslAmount(rawAmount)
                ?: return ScrupleDeepLink.Invalid("Invalid amount in Scruple link")
        } else {
            null
        }

        return ScrupleDeepLink.Send(
            address = cleanAddress,
            amount = validatedAmount,
            label = label,
            message = message,
        )
    }

    private fun validatePositiveXslAmount(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!DECIMAL_AMOUNT_REGEX.matches(trimmed) || !trimmed.any { it.isDigit() }) return null
        val normalized = if (trimmed.startsWith(".")) "0$trimmed" else trimmed
        val grains = runCatching { ScrupleConstants.parseXslToGrains(normalized) }.getOrNull() ?: return null
        if (grains <= 0L) return null
        return normalized
    }

    private data class QueryParams(
        val address: String? = null,
        val amount: String? = null,
        val label: String? = null,
        val message: String? = null,
    )

    /**
     * Parses query parameters and returns `null` if conflicting duplicate `amount` or
     * `address`/`to` values are supplied (guards against parameter pollution).
     */
    private fun parseQuery(rawQuery: String?): QueryParams? {
        if (rawQuery.isNullOrBlank()) return QueryParams()
        var address: String? = null
        var amount: String? = null
        var label: String? = null
        var message: String? = null

        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = decodeQueryPercentSafe(pair.substring(0, eq)).trim().lowercase()
            val value = decodeQueryPercentSafe(pair.substring(eq + 1)).trim()
            if (value.isEmpty()) continue

            when (key) {
                "address", "to" -> {
                    if (address != null && !address.equals(value, ignoreCase = true)) return null
                    address = value
                }
                "amount" -> {
                    if (amount != null && amount != value) return null
                    amount = value
                }
                "label" -> {
                    if (label == null) label = sanitizeDisplayText(value, MAX_LABEL_LENGTH)
                }
                "message", "memo" -> {
                    if (message == null) message = sanitizeDisplayText(value, MAX_MESSAGE_LENGTH)
                }
            }
        }
        return QueryParams(
            address = address,
            amount = amount,
            label = label,
            message = message,
        )
    }

    private fun sanitizeDisplayText(value: String, maxLen: Int): String? {
        val cleaned = buildString(value.length) {
            for (ch in value) {
                if (ch == '\r' || ch == '\n' || ch == '\t') {
                    append(' ')
                } else if (!ch.isISOControl()) {
                    append(ch)
                }
            }
        }.trim().replace(Regex("\\s{2,}"), " ")
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= maxLen) cleaned else cleaned.take(maxLen)
    }

    private fun decodeQueryPercentSafe(value: String): String {
        if (!value.contains('%') && !value.contains('+')) return value
        return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }

    private fun decodePathPercentSafe(value: String): String {
        if (!value.contains('%')) return value
        val escapedPlus = value.replace("+", "%2B")
        return runCatching { URLDecoder.decode(escapedPlus, "UTF-8") }.getOrDefault(value)
    }
}
