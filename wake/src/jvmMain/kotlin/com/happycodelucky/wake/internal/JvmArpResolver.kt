/*
 * Wake — JVM-desktop ARP resolver (java.net + /proc + arp).
 *
 * Lives in `jvmMain` (NOT `jvmShared`): the JVM desktop can read the ARP cache,
 * but Android cannot (`/proc/net/arp` is SELinux-blocked since API 29), so the
 * Android target deliberately has no ARP code and no `lookupMac` at all.
 *
 * Two tiers, host-OS dependent:
 *   1. Linux: read and parse `/proc/net/arp` directly (no subprocess).
 *   2. macOS / Windows / BSD (no `/proc`): shell out to `arp` and parse stdout.
 *
 * The blocking read runs on `Dispatchers.IO`. All failure folds into
 * `ArpLookupOutcome.Failed` so the public `lookupMac` never throws. The pure text
 * parsers ([parseProcNetArp], [parseArpCommandOutput]) are split out from the I/O
 * so they can be unit-tested hermetically against sample output (jvmTest), with
 * no dependence on the host machine's live ARP cache.
 */
package com.happycodelucky.wake.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private const val PROC_NET_ARP_PATH = "/proc/net/arp"
private const val ARP_PROCESS_TIMEOUT_MILLIS = 2_000L
private const val OUTPUT_READ_TIMEOUT_MILLIS = 500L

// /proc/net/arp columns: "IP address  HW type  Flags  HW address  Mask  Device".
private const val PROC_ARP_COLUMN_IP = 0
private const val PROC_ARP_COLUMN_FLAGS = 2
private const val PROC_ARP_COLUMN_MAC = 3
private const val PROC_ARP_MIN_COLUMNS = 4

// Linux ARP cache flag bit ATF_COM (0x2): entry has a resolved hardware address.
private const val PROC_ARP_FLAG_COMPLETE_MASK = 0x2
private const val HEX_RADIX = 16

internal sealed interface ArpCommandOutcome {
    data class Completed(val output: String) : ArpCommandOutcome

    data object TimedOut : ArpCommandOutcome

    /** The command ran, but its output could not be read in full. */
    data class Unreadable(val reason: String) : ArpCommandOutcome
}

internal class JvmArpResolver(
    private val procArpPath: String = PROC_NET_ARP_PATH,
    private val commandTimeoutMillis: Long = ARP_PROCESS_TIMEOUT_MILLIS,
    private val commandBuilder: (String) -> List<String> = { ipv4 ->
        arpCommandForOs(System.getProperty("os.name").orEmpty(), ipv4)
    },
) : ArpResolver {
    override suspend fun resolve(ipv4: String): ArpLookupOutcome =
        withContext(Dispatchers.IO) {
            try {
                val procFile = File(procArpPath)
                if (procFile.canRead()) {
                    parseProcNetArp(procFile.readText(), ipv4)
                } else {
                    when (val result = runArpCommand(commandBuilder(ipv4), commandTimeoutMillis)) {
                        is ArpCommandOutcome.Completed -> parseArpCommandOutput(result.output, ipv4)
                        is ArpCommandOutcome.TimedOut -> ArpLookupOutcome.Failed("arp command timed out after ${commandTimeoutMillis}ms")
                        is ArpCommandOutcome.Unreadable -> ArpLookupOutcome.Failed(result.reason)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                // Any non-cancellation read/parse failure folds into Failed so lookupMac never throws.
                @Suppress("TooGenericExceptionCaught")
                e: Exception,
            ) {
                ArpLookupOutcome.Failed(e.message ?: e::class.simpleName ?: "ARP read failed")
            }
        }
}

/**
 * Select the platform `arp` CLI arguments for [osName] and [ipv4].
 *
 * Windows `arp.exe` requires `-a <ip>` (and rejects `-n`); macOS, Linux, and BSD
 * accept `-n <ip>` (numeric output without reverse DNS).
 */
internal fun arpCommandForOs(osName: String, ipv4: String): List<String> =
    if (osName.contains("win", ignoreCase = true)) {
        listOf("arp", "-a", ipv4)
    } else {
        listOf("arp", "-n", ipv4)
    }

/**
 * Run [command], draining combined stdout/stderr concurrently so neither a full
 * pipe nor a hung child can bypass [timeoutMillis], and destroying the child on
 * timeout or coroutine cancellation.
 */
internal suspend fun runArpCommand(command: List<String>, timeoutMillis: Long = ARP_PROCESS_TIMEOUT_MILLIS): ArpCommandOutcome =
    runInterruptible(Dispatchers.IO) {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        // A FutureTask, unlike a shared buffer, hands the reader's failure back to the caller.
        // A plain daemon thread, not a coroutine: a blocking pipe read ignores cancellation, and
        // structured concurrency would wait for it, so a descendant holding the pipe open would
        // defeat the timeout. This thread can be abandoned instead.
        val output = FutureTask { process.inputStream.bufferedReader().use { it.readText() } }
        Thread(output, "wake-arp-reader").apply {
            isDaemon = true
            start()
        }
        try {
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                ArpCommandOutcome.TimedOut
            } else {
                awaitArpOutput(output)
            }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
            }
        }
    }

/**
 * Wait for the reader of an exited `arp` child to deliver its [output]. A read that
 * fails or never finishes is [ArpCommandOutcome.Unreadable], never an empty
 * [ArpCommandOutcome.Completed], which would parse as "not in the cache".
 *
 * One exception the JDK decides, not us: when the child exits before the reader
 * blocks on its pipe, the JDK drains what the child wrote and closes the pipe, so a
 * descendant still holding it open yields a normal EOF here, not a timeout. Output
 * written before the child exited is kept either way, which is all a real `arp` writes.
 */
internal fun awaitArpOutput(output: Future<String>, timeoutMillis: Long = OUTPUT_READ_TIMEOUT_MILLIS): ArpCommandOutcome =
    try {
        ArpCommandOutcome.Completed(output.get(timeoutMillis, TimeUnit.MILLISECONDS))
    } catch (e: ExecutionException) {
        ArpCommandOutcome.Unreadable("could not read arp output: ${e.cause?.message ?: e.message}")
    } catch (e: TimeoutException) {
        ArpCommandOutcome.Unreadable("arp output did not close within ${timeoutMillis}ms: ${e::class.simpleName}")
    }

/**
 * Parse the text of `/proc/net/arp` for the row matching [ip].
 *
 * Returns [ArpLookupOutcome.Resolved] when a complete entry (`ATF_COM` bit `0x2`
 * set) is found, [ArpLookupOutcome.NotFound] when the IP is absent or incomplete.
 * Pure — no I/O — so it is unit-tested against sample table text.
 */
@Suppress("ReturnCount") // Guard-clause early-returns are clearer than nesting here.
internal fun parseProcNetArp(content: String, ip: String): ArpLookupOutcome {
    content
        .lineSequence()
        .drop(1) // header row
        .forEach { line ->
            val columns = line.trim().split(Regex("\\s+"))
            if (columns.size >= PROC_ARP_MIN_COLUMNS && columns[PROC_ARP_COLUMN_IP] == ip) {
                // Another interface may hold a complete row for the same IP, so keep scanning.
                if (!isProcArpComplete(columns[PROC_ARP_COLUMN_FLAGS])) return@forEach
                return macTokenToOutcome(columns[PROC_ARP_COLUMN_MAC])
            }
        }
    return ArpLookupOutcome.NotFound
}

/** `true` when the Linux `/proc/net/arp` hex flags column has `ATF_COM` (`0x2`) set. */
private fun isProcArpComplete(flagsToken: String): Boolean {
    val hex = flagsToken.removePrefix("0x").removePrefix("0X")
    val flags = hex.toIntOrNull(HEX_RADIX) ?: return false
    return (flags and PROC_ARP_FLAG_COMPLETE_MASK) != 0
}

/**
 * Parse the stdout of the `arp` command for the MAC associated with [ip].
 *
 * Handles macOS/BSD (`? (192.168.1.5) at aa:bb:cc:dd:ee:ff on en0 …`, including
 * short non-zero-padded octets and `no entry`), Linux (`192.168.1.5 ether
 * aa:bb:cc:dd:ee:ff C eth0`, including `(incomplete)`), and Windows (`192.168.1.5
 * aa-bb-cc-dd-ee-ff dynamic`). Matches [ip] as a whole IPv4 token so prefix
 * collisions (`192.168.1.1` vs `192.168.1.10`) never match. Pure — unit-tested
 * against sample command output.
 */
@Suppress("ReturnCount") // Guard-clause early-returns are clearer than nesting here.
internal fun parseArpCommandOutput(output: String, ip: String): ArpLookupOutcome {
    output
        .lineSequence()
        .forEach { line ->
            if (!containsExactIp(line, ip)) return@forEach
            if (line.contains("no entry", ignoreCase = true) ||
                line.contains("incomplete", ignoreCase = true)
            ) {
                return@forEach // a later line (another interface) may be resolved
            }
            val mac = firstMacToken(line) ?: return@forEach
            return macTokenToOutcome(mac)
        }
    return ArpLookupOutcome.NotFound
}

/**
 * `true` if [line] contains [ip] as a whole IPv4 token — not adjacent to any
 * ASCII digit or `.` (so `192.168.1.1` never matches `192.168.1.10`).
 */
private fun containsExactIp(line: String, ip: String): Boolean {
    var index = line.indexOf(ip)
    while (index >= 0) {
        val before = line.getOrNull(index - 1)
        val after = line.getOrNull(index + ip.length)
        if (!isIpTokenChar(before) && !isIpTokenChar(after)) {
            return true
        }
        index = line.indexOf(ip, startIndex = index + 1)
    }
    return false
}

private fun isIpTokenChar(c: Char?): Boolean = c != null && (c in '0'..'9' || c == '.')

/**
 * Find the first colon- or hyphen-separated hardware-address token in [line]
 * (e.g. `aa:bb:cc:dd:ee:ff`, short BSD `a:b:c:d:e:f`, or Windows
 * `aa-bb-cc-dd-ee-ff`). Returns `null` if none.
 */
private fun firstMacToken(line: String): String? =
    line
        .split(Regex("\\s+"))
        .firstOrNull { token ->
            val colons = token.count { it == ':' }
            val hyphens = token.count { it == '-' }
            (colons == MAC_LENGTH - 1 && hyphens == 0) || (hyphens == MAC_LENGTH - 1 && colons == 0)
        }

/**
 * Normalize a colon- or hyphen-separated MAC token (zero-padding short octets
 * that BSD `arp` may emit) and parse it to bytes. Returns
 * [ArpLookupOutcome.Resolved] on success or [ArpLookupOutcome.NotFound] if the
 * token is not a valid MAC.
 */
private fun macTokenToOutcome(token: String): ArpLookupOutcome {
    val separator = if (':' in token) ':' else '-'
    val octets = token.split(separator)
    val bytes =
        if (octets.size == MAC_LENGTH) {
            parseMacBytes(octets.joinToString(":") { octet -> octet.padStart(2, '0') })
        } else {
            null
        }
    return if (bytes != null) ArpLookupOutcome.Resolved(bytes) else ArpLookupOutcome.NotFound
}
