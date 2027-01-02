package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/**
 * A build may bring backup drawings of its own for OV Oops: they are drawn where a picture can't be had from the car, and
 * where the car has it too small for its place. Without them, or for a picture they don't have, the car's own small picture
 * is enlarged (ui/StockArt.kt) and Driftwood's own icons stand in (ui/StockDrawings.kt).
 *
 * app/build.gradle.kts takes the source file from the folder that the Gradle property driftwoodBackupDrawings names; it
 * has to say what [backupDrawings] is. Every other build has src/noBackup in its place, where that is null.
 */
internal interface BackupDrawings {
    /** Draws [pic] to fill the scope, [on]: its lit state, [tint]: a glow's colour. False: there is none of it here. */
    fun DrawScope.picture(pic: StockPic, on: Boolean, c: StockColours, tint: Color?): Boolean

    /** The same for one of the lower screen's strip, in white; none is asked for now: those without a picture of the car's are Driftwood's own icons. */
    fun DrawScope.strip(pic: StripPic): Boolean

    /** The sign on a side camera's key in the middle of the scope, turned by [turn] degrees to where that camera looks. */
    fun DrawScope.camera(turn: Float, ink: Color): Boolean

    companion object {
        /** This build's own; null: none. (Tests put others here.) */
        @Volatile internal var own: BackupDrawings? = backupDrawings
    }
}
