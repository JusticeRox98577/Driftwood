package org.oceanlive.nova

import android.content.Context
import android.os.Build

/**
 * Where Nova is running:
 *  - NOVA_HW: Ocean Live's own box (SuperNova/Light), with the supervisor UART.
 *  - ICC: the Ocean's own screen computer (Harman's Android 8.1, Fisker's apps alongside).
 *  - AI_BOX: a plug-in "AI box" (an Android box that shows on the car's screen through AutoKit/CarPlay). It has
 *    its own Android, Play Store and browser, but none of the ICC's: no car log, no climate strip, no built-in ADB.
 */
enum class Platform {
    NOVA_HW, ICC, AI_BOX;

    companion object {
        private const val FISKER_APP = "com.tomtom.ivi.fisker.product.fiskerapp"
        @Volatile private var cached: Platform? = null

        /**
         * The ICC emulator kit (the separate ICC-Emulator repository) sets this system property on its emulator; only debug builds read
         * it ([simIcc]), so release, iccFast and iccPublic builds behave exactly as before on every device.
         */
        const val SIM_ICC_PROP = "debug.nova.icc_sim"

        /**
         * Pure: which platform, from what can be seen. [simIcc]: a debug build on the ICC emulator (see [simIcc]);
         * it never wins over Nova hardware.
         */
        fun of(novaHardware: Boolean, device: String, hasFiskerApp: Boolean, simIcc: Boolean = false): Platform = when {
            novaHardware -> NOVA_HW
            hasFiskerApp || device.startsWith("titan", ignoreCase = true) -> ICC
            simIcc -> ICC
            else -> AI_BOX
        }

        /** Pure: whether to treat this device as the ICC emulator: a debug build and the property set to "1". */
        fun simIcc(debugBuild: Boolean, prop: String?): Boolean = debugBuild && prop?.trim() == "1"

        internal fun sysProp(name: String): String? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String
        }.getOrNull()

        fun get(context: Context): Platform = cached ?: of(
            Demo.hardwarePresent(context),
            Build.DEVICE.orEmpty(),
            runCatching { context.packageManager.getPackageInfo(FISKER_APP, 0) }.isSuccess,
            simIcc(BuildConfig.DEBUG, if (BuildConfig.DEBUG) sysProp(SIM_ICC_PROP) else null),
        ).also { cached = it }

        fun isIcc(context: Context) = get(context) == ICC
        fun isBox(context: Context) = get(context) == AI_BOX
    }
}
