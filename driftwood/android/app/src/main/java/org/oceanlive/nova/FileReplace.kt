package org.oceanlive.nova

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Puts this file in [to]'s place in one step, also when [to] is there already: whoever reads [to] gets the old one or the
 * new one, never none. File.renameTo does the same on Android, but not on every computer the tests run on.
 */
internal fun File.replace(to: File): Boolean = try {
    Files.move(toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); true
} catch (e: IOException) { false }
