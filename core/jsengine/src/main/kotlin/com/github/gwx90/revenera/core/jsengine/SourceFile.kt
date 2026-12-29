package com.github.gwx90.revenera.core.jsengine

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Scripts and source data are replaced on the same filesystem, never truncated in place. */
internal fun writeSourceFile(destination: File, text: String) {
    check(!Files.isSymbolicLink(destination.toPath()))
    val staged = File.createTempFile("source-", ".tmp", destination.parentFile)
    try {
        staged.outputStream().use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(
            staged.toPath(), destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
        )
    } finally {
        staged.delete()
    }
}
