package com.snapsort.testutil

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Commands run with the shell identity through UiAutomation. UiAutomation starts the command without
 * a shell (no quotes, pipes, redirects or globs), so anything beyond one plain command goes through [script].
 */
object Shell {
    private const val SCRIPT_PATH = "/data/local/tmp/snapsort-it.sh"
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** Runs one plain command (no shell syntax), waits for it to end and returns what it printed. */
    fun run(command: String): String {
        val descriptor = automation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().decodeToString() }
    }

    /** Writes [bytes] to [path] on the device (for example in shared storage, which the app cannot write directly). */
    fun write(
        path: String,
        bytes: ByteArray,
    ) {
        // The pipes are: [0] the command's output, [1] its input.
        val pipes = automation.executeShellCommandRw("dd of=$path")
        ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { it.write(bytes) }
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { it.readBytes() }
    }

    /** Runs [text] as a shell script (written to a temporary file of the shell, then removed). */
    fun script(text: String): String {
        write(SCRIPT_PATH, text.toByteArray())
        try {
            return run("sh $SCRIPT_PATH")
        } finally {
            run("rm -f $SCRIPT_PATH")
        }
    }
}
