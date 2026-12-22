package org.oceanlive.nova.obd

/**
 * The pure parts of the DID survey (Obd.startSurvey): which DIDs to ask, what an answer means, and the report.
 *
 * The survey asks modules for values over ranges of DIDs so the rest of the car can be mapped from a real Ocean.
 * It uses only ReadDataByIdentifier (22xxxx) and ATSH/ATCRA, the same commands ReadOnly allows for the normal
 * poll; nothing is written, cleared or restarted. Tested in DidSurveyTest.
 */
object DidSurvey {
    /** The server (POST /api/box/probe) only accepts reports that start with this. */
    const val REPORT_PREFIX = "Nova Car Probe report: did survey"

    // Also the unconfirmed candidates from a shared owner DID list: BMS 2051/01EE health, 01B1/01C1/01C2 capacities; VCU 0100-0105;
    // ICC 0502/0518/0A08; ECC 0600-0602; OBC 0400-0404; module clock/speed/odometer/12 V EFF6-EFF9 (EFF5 is left out: a key, not data);
    // PKC F403/F888 key counts; F303/F308 NFC parts.
    const val DEFAULT_RANGES = "0100-01FF, 0200-020F, 0400-040F, 0500-051F, 0600-060F, 0A00-0A0F, 2000-21FF, 3000-34FF, 4000-40FF, " +
        "D000-D1FF, DD00-DDFF, EFF6-EFF9, F180-F1FF, F300-F30F, F400-F40F, F880-F88F"

    /** The VIN: read like any other DID (so it shows as supported), but its bytes are never kept or reported. */
    const val VIN_DID = "F190"

    /** The ECU serial number: also never kept or reported. */
    const val SERIAL_DID = "F18C"

    /**
     * How long to wait for each answer. The adapter gives up after about 130 ms (ATST20), but long multi-frame replies
     * and the BLE round trip add to that; for a reply that comes after this the next command waits, and drops it
     * (ElmTransport.lateWaitMs). Unsupported DIDs still answer at once (NRC 31), so a longer wait barely changes the
     * total time.
     */
    const val TIMEOUT_MS = 600L

    /** After "response pending" (7F 22 78) the same DID is asked again, waiting this long, at most [PENDING_RETRIES] times. */
    const val PENDING_TIMEOUT_MS = 2_000L
    const val PENDING_RETRIES = 2

    /** While surveying, the gear is checked every this many DIDs, and the VCU speed is read every [SPEED_EVERY] DIDs. */
    const val PARK_CHECK_EVERY = 16
    const val SPEED_EVERY = 256

    /**
     * Pure: whether the VCU speed is read at DID [i]'s parked check. Without Nova's gear ([haveGear] false: OBD is the
     * only source, and the paused poll's speed is frozen) the speed is the only check, so it is read at every one.
     */
    fun readSpeedAt(i: Int, haveGear: Boolean): Boolean = !haveGear || i % SPEED_EVERY == 0

    /**
     * Pure: a reason to stop from the VCU's [speedKmh] (null: it didn't answer), else null. Without Nova's gear a speed
     * that can't be read can't show the car is still parked, so that stops too.
     */
    fun notParkedBySpeed(speedKmh: Double?, haveGear: Boolean): String? = when {
        speedKmh != null && speedKmh > 1.0 -> "Only while parked: the car is moving (%.0f km/h).".format(java.util.Locale.US, speedKmh)
        speedKmh == null && !haveGear -> "The car's speed didn't answer, so Driftwood can't tell it is still parked."
        else -> null
    }

    /** A module that leaves this many DIDs in a row unanswered (not even a refusal) is skipped: asleep or not there. */
    const val MAX_SILENT = 40

    /** The second read of the responders comes at least this long after the first pass started. */
    const val REREAD_AFTER_MS = 10_000L

    /** Upper limit on DIDs per survey, so a typo like 0000-FFFF can't keep the adapter busy for hours per module. */
    const val MAX_DIDS = 8_192

    data class Range(val from: Int, val to: Int)

    /** "2000-21FF, F190" into ranges, or null if any part isn't a 4-digit hex DID or a from-to pair in order. */
    fun parseRanges(text: String): List<Range>? {
        val parts = text.split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val hex = Regex("^[0-9A-Fa-f]{4}$")
        val out = mutableListOf<Range>()
        for (p in parts) {
            val ends = p.split('-').map { it.trim() }
            if (ends.size !in 1..2 || ends.any { !hex.matches(it) }) return null
            val a = ends[0].toInt(16)
            val b = ends.last().toInt(16)
            if (b < a) return null
            out += Range(a, b)
        }
        return out
    }

    /** DIDs that hold a key, not data: left out of every range the driver types too, and never kept if one is read. */
    val NEVER_READ = setOf("EFF5")

    /** Every DID in [ranges], once each, in order, as 4 upper-case hex digits, without [NEVER_READ]. Null if more than [MAX_DIDS]. */
    fun expand(ranges: List<Range>): List<String>? {
        val set = sortedSetOf<Int>()
        for (r in ranges) {
            for (d in r.from..r.to) {
                set += d
                if (set.size > MAX_DIDS) return null
            }
        }
        return set.map { hex4(it) }.filterNot { it in NEVER_READ }
    }

    fun hex4(v: Int) = "%04X".format(v)

    /** The commands the survey sends for one module and its DIDs, in order. Every one must pass ReadOnly. */
    fun commands(module: Ecu, dids: List<String>): List<String> =
        listOf("ATSH${module.request}", "ATCRA${module.response}") + dids.map { "22$it" }

    sealed class Answer {
        /** 62 + DID + these data bytes. */
        data class Value(val data: List<Int>) : Answer()
        /** 7F 22 + this negative response code (0x31 = not supported, 0x33 = locked, ...). */
        data class Refused(val nrc: Int) : Answer()
        /** 7F 22 78: the module is still working on it; the real answer comes later. */
        object Pending : Answer()
        /** Nothing from the car ("NO DATA", a timeout, or bytes that aren't about this request). */
        object Silent : Answer()
    }

    /** What the reply to 22[did] means. A positive answer must name the same DID, so a late reply to another request never counts. */
    fun classify(reply: String?, did: String): Answer {
        if (reply == null) return Answer.Silent
        Elm.didData(reply, did)?.let { return Answer.Value(it) }
        val b = Elm.parse(reply).bytes
        var pending = false
        for (i in 0..b.size - 3) if (b[i] == 0x7F && b[i + 1] == 0x22) {
            if (b[i + 2] == NRC_PENDING) pending = true else return Answer.Refused(b[i + 2])
        }
        return if (pending) Answer.Pending else Answer.Silent
    }

    const val NRC_PENDING = 0x78

    private val vinPattern = Regex("[A-HJ-NPR-Z0-9]{17}")

    /**
     * Why [data] read from [did] must not be kept, or null if it may be. A key ([NEVER_READ]), the VIN (F190) and the ECU
     * serial (F18C) never are; nor is anything holding 17 characters that look like a VIN, or the bytes of a VIN or
     * serial read earlier ([knownVins], [knownSerials], kept in memory only), since other DIDs can hold copies of either.
     */
    fun redaction(did: String, data: List<Int>, knownVins: Collection<List<Int>> = emptyList(), knownSerials: Collection<List<Int>> = emptyList()): String? {
        if (did in NEVER_READ) return "key"
        if (did == VIN_DID) return "VIN"
        if (did == SERIAL_DID) return "serial"
        val text = data.map { if (it in 0x20..0x7E) it.toChar() else '\u0000' }.joinToString("")
        if (vinPattern.containsMatchIn(text)) return "VIN"
        for (vin in knownVins) if (vin.size >= 8 && contains(data, vin)) return "VIN"
        for (serial in knownSerials) if (serial.size >= MIN_SERIAL && contains(data, serial)) return "serial"
        return null
    }

    /** A serial shorter than this could match ordinary values by chance. */
    private const val MIN_SERIAL = 5

    /**
     * The part of an F18C answer to look for in other DIDs: without the padding around it (spaces, 00, FF), or null when
     * nothing usable is left (an unprogrammed module answers all zeros, which would match half the car).
     */
    fun serialBytes(data: List<Int>): List<Int>? {
        val pad = setOf(0x00, 0x20, 0xFF)
        val s = data.dropWhile { it in pad }.dropLastWhile { it in pad }
        return s.takeIf { it.size >= MIN_SERIAL && it.distinct().size > 1 }
    }

    /** [hits] again now that more VINs and serials are known: a copy kept before its original was read loses its bytes. */
    fun recheck(hits: List<Hit>, knownVins: Collection<List<Int>>, knownSerials: Collection<List<Int>>): List<Hit> = hits.map { h ->
        val why = if (h.redacted) null else redaction(h.did, h.first, knownVins, knownSerials)
            ?: h.second?.let { redaction(h.did, it, knownVins, knownSerials) }
        if (why == null) h else h.copy(first = emptyList(), second = null, redacted = true, redactedAs = why)
    }

    private fun contains(data: List<Int>, part: List<Int>): Boolean {
        if (part.size > data.size) return false
        for (i in 0..data.size - part.size) if (data.subList(i, i + part.size) == part) return true
        return false
    }

    /** One module + DID that answered with a value. [second] is null until (or unless) it was read again. */
    data class Hit(
        val module: String,
        val response: String,
        val moduleName: String?,
        val did: String,
        val first: List<Int>,
        val second: List<Int>? = null,
        /** The VIN, a serial or a copy of one: no bytes kept. */
        val redacted: Boolean = false,
        /** What was redacted, for the report. */
        val redactedAs: String = "VIN",
    ) {
        val changed: Boolean? get() = if (redacted || second == null) null else second != first
    }

    /** How one module went. */
    data class ModuleResult(val module: String, val response: String, val name: String?, val asked: Int, val values: Int, val refused: Int, val skipped: Boolean,
                            val nrcs: Map<Int, Int> = emptyMap())

    /** What a refusal code means for mapping: which values exist but need another session or an unlock (Nova never asks for either). */
    fun nrcMeaning(nrc: Int): String = when (nrc) {
        0x31 -> "not there"
        0x7F, 0x7E -> "needs extended session"
        0x33 -> "needs security unlock"
        0x22 -> "conditions not met"
        0x12, 0x11 -> "not supported"
        0x13 -> "wrong length"
        NRC_PENDING -> "still busy"
        else -> "other"
    }

    fun hex(bytes: List<Int>?): String = bytes?.joinToString(" ") { "%02X".format(it and 0xFF) } ?: "-"

    /** The text uploaded with "Send survey report". Starts with [REPORT_PREFIX]; never contains the VIN. */
    fun report(rangesText: String, modules: List<ModuleResult>, hits: List<Hit>, header: List<String> = emptyList(), stoppedEarly: Boolean = false): String {
        val sb = StringBuilder()
        sb.append(REPORT_PREFIX).append('\n')
        header.forEach { sb.append(it).append('\n') }
        sb.append("ranges: ").append(rangesText).append('\n')
        if (stoppedEarly) sb.append("stopped before the end\n")
        sb.append("read-only: only ATSH/ATCRA and 22xxxx (ReadDataByIdentifier) were sent\n")
        sb.append("redacted: VIN, ECU serial and anything holding a copy of either are listed without their bytes\n\n")
        sb.append("modules\n")
        for (m in modules) {
            sb.append("${m.module}/${m.response} ${m.name ?: ""}".trimEnd())
                .append(": asked ${m.asked}, values ${m.values}, refused ${m.refused}")
                .append(if (m.skipped) ", skipped (stopped answering)" else "")
                .append(if (m.nrcs.isEmpty()) "" else " [" + m.nrcs.entries.sortedByDescending { it.value }
                    .joinToString(", ") { "0x%02X %s x%d".format(it.key, nrcMeaning(it.key), it.value) } + "]")
                .append('\n')
        }
        sb.append("\nmodule\tdid\tfirst\tsecond\tchanged\n")
        for (h in hits) {
            if (h.redacted) {
                sb.append("${h.module}\t${h.did}\t(${h.redactedAs}, not recorded)\t-\t-\n")
                continue
            }
            val changed = when (h.changed) { true -> "yes"; false -> "no"; null -> "-" }
            sb.append("${h.module}\t${h.did}\t${hex(h.first)}\t${hex(h.second)}\t$changed\n")
        }
        sb.append("\n${hits.size} value(s), ${hits.count { it.changed == true }} changed\n")
        return sb.toString()
    }
}
