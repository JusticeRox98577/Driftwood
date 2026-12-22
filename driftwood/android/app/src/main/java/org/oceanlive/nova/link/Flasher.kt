package org.oceanlive.nova.link

/**
 * Updates the supervisor or the video card with a signed .nova image over the Nova link: the same steps
 * as fw/tools/novaboot.py flash (BOOT_ENTER, wait for the bootloader's HELLO, BEGIN, DATA in 256-byte
 * chunks, END, RUN). Pure logic: Session feeds it HELLOs, results and time; it sends through [send]
 * (Session wraps messages for the card). The bootloader checks the signature itself and keeps the
 * factory picture on screen throughout; an interrupted update leaves the bootloader waiting, and this
 * simply starts again later.
 */
class Flasher(
    val target: Int,
    private val image: ByteArray,
    private val send: (type: Int, payload: ByteArray) -> Unit,
    private val onDone: (ok: Boolean, why: String) -> Unit,
) {
    enum class Step { ENTER, BEGIN, DATA, END, RUN, DONE, FAILED }

    var step = Step.ENTER
        private set
    private var offset = 0
    private var lastSent = 0L
    private var tries = 0
    private val code = if (image.size > hdrArea(target)) image.copyOfRange(hdrArea(target), image.size) else ByteArray(0)
    val progress get() = if (code.isEmpty()) 0 else offset * 100 / code.size

    init {
        require(image.size > hdrArea(target) && image[5].toInt() == target) { "image is for another chip" }
    }

    fun start(now: Long) {
        step = Step.ENTER
        enter(now)
    }

    private fun enter(now: Long) {
        send(Msg.BOOT_ENTER, byteArrayOf(target.toByte()))
        lastSent = now
    }

    private fun sendStep(now: Long) {
        when (step) {
            Step.BEGIN -> send(BL_BEGIN, image.copyOfRange(0, 128))
            Step.DATA -> {
                val n = minOf(CHUNK, code.size - offset)
                val p = ByteArray(4 + n)
                for (k in 0..3) p[k] = (offset ushr (8 * k)).toByte()
                code.copyInto(p, 4, offset, offset + n)
                send(BL_DATA, p)
            }
            Step.END -> send(BL_END, ByteArray(0))
            Step.RUN -> send(Msg.BL_RUN, ByteArray(0))
            else -> return
        }
        lastSent = now
    }

    fun onHello(h: BootHello, now: Long) {
        if (step == Step.ENTER && h.target == target) {
            // The chip itself says what it runs now; what the app knew may be old. Nothing is erased yet.
            if (h.developerFirmware) return fail("it runs a developer's firmware")
            val v = imageVersion(image, target)
            if (h.firmwareValid && v != null && v <= h.firmwareVersion) return fail("it already has this version or a newer one")
            step = Step.BEGIN
            tries = 0
            sendStep(now)
        }
    }

    fun onResult(fromTarget: Int, p: ByteArray, now: Long) {
        if (fromTarget != target || p.size < 6 || step == Step.DONE || step == Step.FAILED) return
        val type = p[0].toInt() and 0xFF
        val err = p[1].toInt() and 0xFF
        val next = (p[2].toInt() and 0xFF) or ((p[3].toInt() and 0xFF) shl 8) or ((p[4].toInt() and 0xFF) shl 16) or
            ((p[5].toInt() and 0xFF) shl 24)
        val expected = when (step) {
            Step.BEGIN -> BL_BEGIN
            Step.DATA -> BL_DATA
            Step.END -> BL_END
            Step.RUN -> Msg.BL_RUN
            else -> return
        }
        if (type != expected) return
        if (err != 0) return fail("${ERRORS.getOrElse(err) { "error $err" }} (at ${step.name.lowercase()})")
        tries = 0
        when (step) {
            Step.BEGIN -> { offset = 0; step = Step.DATA }
            Step.DATA -> { offset = next; if (offset >= code.size) step = Step.END }
            Step.END -> step = Step.RUN
            Step.RUN -> { step = Step.DONE; onDone(true, "installed"); return }
            else -> return
        }
        sendStep(now)
    }

    fun tick(now: Long) {
        if (step == Step.DONE || step == Step.FAILED) return
        val wait = when (step) { Step.ENTER -> 6_000L; Step.BEGIN, Step.END, Step.RUN -> 20_000L; else -> 4_000L }
        if (now - lastSent < wait) return
        if (++tries > 4) return fail("the bootloader stopped answering (at ${step.name.lowercase()})")
        if (step == Step.ENTER) enter(now) else sendStep(now)
    }

    /** Gives up from outside (the port closed). */
    fun abort(why: String) { if (step != Step.DONE && step != Step.FAILED) fail(why) }

    private fun fail(why: String) {
        step = Step.FAILED
        onDone(false, why)
    }

    companion object {
        const val HDR_AREA = 0x100

        /** 0x100 on the STM32G0s, 0x200 on the nRF9151 (TF-M's vector table: 512-byte alignment). */
        fun hdrArea(target: Int) = if (target == Msg.TARGET_NRF) 0x200 else HDR_AREA
        const val CHUNK = 256
        const val BL_BEGIN = 0x52
        const val BL_DATA = 0x53
        const val BL_END = 0x54
        val ERRORS = listOf("ok", "no image", "image is for another chip", "image too big", "signature does not match",
            "developer image but no certificate", "certificate not signed by the owner", "certificate for another device",
            "certificate does not cover this chip", "signed under another certificate", "steps out of order", "flash error",
            "bad message", "developer certificate revoked", "developer lease ran out", "token not valid")

        /** Version in a .nova header (major << 24 | minor << 16 | patch), or null if it isn't one. */
        fun imageVersion(img: ByteArray, target: Int): Long? {
            if (img.size <= HDR_AREA || img[0] != 0x4E.toByte() || img[1] != 0x56.toByte() || img[2] != 0x49.toByte() ||
                img[3] != 0x4D.toByte() || img[5].toInt() != target
            ) return null
            return (img[8].toLong() and 0xFF) or ((img[9].toLong() and 0xFF) shl 8) or ((img[10].toLong() and 0xFF) shl 16) or
                ((img[11].toLong() and 0xFF) shl 24)
        }
    }
}
