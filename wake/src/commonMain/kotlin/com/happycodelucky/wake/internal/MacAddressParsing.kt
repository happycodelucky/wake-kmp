/*
 * Wake — MAC address parsing.
 *
 * Pure, platform-agnostic. Accepts the three common textual MAC formats and
 * normalizes to a 6-byte big-endian array. Fully unit-tested from commonTest.
 */
package com.happycodelucky.wake.internal

private const val HEX_DIGITS_PER_BYTE = 2
private const val HEX_NIBBLE_BITS = 4
private const val DECIMAL_TEN = 10
private const val BARE_MAC_LENGTH = MAC_LENGTH * HEX_DIGITS_PER_BYTE
private const val SEPARATED_GROUP_STRIDE = HEX_DIGITS_PER_BYTE + 1
private const val SEPARATED_MAC_LENGTH = MAC_LENGTH * HEX_DIGITS_PER_BYTE + (MAC_LENGTH - 1)

/**
 * Parse [text] into a normalized 6-byte MAC address.
 *
 * Accepts strictly the three canonical textual forms (case-insensitive, with
 * optional surrounding whitespace):
 * - colon-separated (`AA:BB:CC:DD:EE:FF`)
 * - hyphen-separated (`aa-bb-cc-dd-ee-ff`)
 * - bare 12-digit hex (`aabbccddeeff`)
 *
 * Mixed, stray, leading, trailing, or mispositioned separators are rejected.
 * Returns `null` for any invalid input — the caller maps `null` to
 * [com.happycodelucky.wake.WakeException.InvalidMacAddress].
 *
 * @return a [MAC_LENGTH]-byte array, or `null` if [text] is not a valid MAC.
 */
@Suppress("ReturnCount") // Guard-clause early-returns are clearer than nesting here.
internal fun parseMacBytes(text: String): ByteArray? {
    val trimmed = text.trim()
    val hex = extractCanonicalHex(trimmed) ?: return null

    val bytes = ByteArray(MAC_LENGTH)
    for (i in 0 until MAC_LENGTH) {
        val high = hexDigitValue(hex[i * HEX_DIGITS_PER_BYTE]) ?: return null
        val low = hexDigitValue(hex[i * HEX_DIGITS_PER_BYTE + 1]) ?: return null
        bytes[i] = ((high shl HEX_NIBBLE_BITS) or low).toByte()
    }
    return bytes
}

/**
 * Validate separator placement on [trimmed] and return its 12 raw hex characters,
 * or `null` if the structure is not one of the three accepted formats.
 */
@Suppress("ReturnCount")
private fun extractCanonicalHex(trimmed: String): String? {
    if (trimmed.length == BARE_MAC_LENGTH) return trimmed
    if (trimmed.length != SEPARATED_MAC_LENGTH) return null

    val separator = trimmed[HEX_DIGITS_PER_BYTE]
    if (separator != ':' && separator != '-') return null

    val digits = StringBuilder(BARE_MAC_LENGTH)
    for (group in 0 until MAC_LENGTH) {
        val offset = group * SEPARATED_GROUP_STRIDE
        if (group > 0 && trimmed[offset - 1] != separator) return null
        digits.append(trimmed[offset])
        digits.append(trimmed[offset + 1])
    }
    return digits.toString()
}

/** Value of a single hex digit (`0-9`, `a-f`, `A-F`), or `null` if not hex. */
private fun hexDigitValue(c: Char): Int? =
    when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + DECIMAL_TEN
        in 'A'..'F' -> c - 'A' + DECIMAL_TEN
        else -> null
    }
