package com.example.shelfplayer.data.downloads

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.download.DownloadPaths
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Serializes claim creation and destructive physical-copy removal for one (server, item) inside this process.
 *
 * Room can make claim mutations atomic, and the filesystem can make one rename atomic, but neither can make
 * a database claim and a recursive directory delete one atomic operation. Sharing this keyed lock between
 * [DefaultDownloadRepository.request] and [BookDownloader.remove] closes the window where a second profile
 * could claim a copy after the last-claim check but before its bytes were deleted.
 */
@Singleton
class DownloadCopyLocks @Inject constructor() {
    private class Copy {
        val mutex = Mutex()
        var lastChange = 0L
    }

    private val locks = ConcurrentHashMap<String, Copy>()
    private val changes = AtomicLong()

    suspend fun <T> withLock(serverId: ServerId, itemId: LibraryItemId, block: suspend () -> T): T {
        // Use the same normalized path as the sweep. Raw IDs cannot be recovered from directory names.
        val path = DownloadPaths.itemDirectory(serverId.value, itemId.value).joinToString(File.separator)
        val copy = locks.computeIfAbsent(path) { Copy() }
        return copy.mutex.withLock {
            try {
                block()
            } finally {
                // Even a cancelled request may already have written its manifest.
                copy.lastChange = changes.incrementAndGet()
            }
        }
    }

    /** DL-001. Capture before the Room read. Only an unchanged, idle copy can be deleted from that snapshot. */
    internal fun beginSweep() = Sweep(changes.get())

    internal inner class Sweep(private val beforeRead: Long) {
        fun reclaim(path: String, delete: () -> Long): Long {
            val copy = locks.computeIfAbsent(path) { Copy() }
            if (!copy.mutex.tryLock()) return 0L
            return try {
                if (copy.lastChange > beforeRead) 0L else delete()
            } finally {
                copy.mutex.unlock()
            }
        }
    }
}
