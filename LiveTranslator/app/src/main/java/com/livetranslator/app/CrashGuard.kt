package com.livetranslator.app

import java.io.File

/** Remembers in [file] that something risky was going on when the app died, which no exception handler can notice. */
class CrashGuard(private val file: File) {
    val crashed: Boolean get() = file.exists()

    fun reset() {
        file.delete()
    }

    fun <T> run(block: () -> T): T {
        file.createNewFile()
        try {
            return block()
        } finally {
            file.delete()
        }
    }
}
