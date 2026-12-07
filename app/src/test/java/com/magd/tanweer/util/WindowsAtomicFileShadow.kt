package com.magd.tanweer.util

import android.util.AtomicFile
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Robolectric runs on the host filesystem. Windows File.renameTo cannot replace an
 * existing destination like Android/Linux rename semantics. This test shadow models
 * AtomicFile's backup/commit/rollback contract with Files.move(REPLACE_EXISTING).
 * Production code continues to use android.util.AtomicFile without any test hooks.
 */
@Implements(AtomicFile::class)
class WindowsAtomicFileShadow {
    @RealObject
    private lateinit var realAtomicFile: AtomicFile

    private val base: File get() = realAtomicFile.baseFile
    private val backup: File get() = File(base.path + ".bak")
    private val pending: File get() = File(base.path + ".new")

    @Implementation
    @Throws(IOException::class)
    fun startWrite(): FileOutputStream {
        base.parentFile?.let { if (!it.exists() && !it.mkdirs()) throw IOException("Cannot create AtomicFile parent") }
        if (backup.exists()) {
            restoreBackup()
        } else if (base.exists()) {
            base.copyTo(backup, overwrite = true)
        }
        if (pending.exists() && !pending.delete()) throw IOException("Cannot remove stale AtomicFile pending file")
        return FileOutputStream(pending)
    }

    @Implementation
    fun finishWrite(stream: FileOutputStream?) {
        try {
            stream?.fd?.sync()
            stream?.close()
            replace(pending, base)
            if (backup.exists() && !backup.delete()) throw IOException("Cannot remove AtomicFile backup")
        } catch (error: Exception) {
            runCatching { stream?.close() }
            runCatching { restoreBackup() }
            throw error
        }
    }

    @Implementation
    fun failWrite(stream: FileOutputStream?) {
        runCatching { stream?.close() }
        if (pending.exists()) pending.delete()
        restoreBackup()
    }

    @Implementation
    @Throws(IOException::class)
    fun openRead(): FileInputStream {
        if (backup.exists()) restoreBackup()
        if (pending.exists()) pending.delete()
        if (!base.exists()) throw java.io.FileNotFoundException(base.path)
        return FileInputStream(base)
    }

    @Implementation
    fun delete() {
        base.delete()
        backup.delete()
        pending.delete()
    }

    private fun restoreBackup() {
        if (backup.exists()) replace(backup, base)
        if (pending.exists()) pending.delete()
    }

    private fun replace(source: File, destination: File) {
        if (!source.exists()) throw IOException("AtomicFile source is missing: ${source.name}")
        try {
            Files.move(source.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), REPLACE_EXISTING)
        }
    }
}
