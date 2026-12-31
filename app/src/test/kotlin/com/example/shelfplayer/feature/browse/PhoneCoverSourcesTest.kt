package com.example.shelfplayer.feature.browse

import coil.ImageLoaderFactory
import com.example.shelfplayer.ShelfPlayerApplication
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.download.DownloadState
import com.example.shelfplayer.core.model.download.OfflineBook
import com.example.shelfplayer.feature.home.book
import com.example.shelfplayer.feature.home.profile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneCoverSourcesTest {
    @Test
    fun `phone image requests use the application image loader`() {
        assertTrue(ImageLoaderFactory::class.java.isAssignableFrom(ShelfPlayerApplication::class.java))
    }

    @Test
    fun `a missing player image can use only the active owners matching library cover`() = runTest {
        val book = book().copy(coverPath = "present", remoteUpdatedAt = Instant.ofEpochMilli(42))
        val owner = profile()
        val sources = PhoneCoverSources(flowOf(owner), flowOf(emptyList()), backgroundScope) { _, _ -> flowOf(book) }
        val urls = coverUrlsFor(mapOf(owner.serverId to "https://example.invalid"))
        val found = sources.catalogue(owner.id, book.id).first { it != null }
        assertEquals("https://example.invalid/api/items/item-1/cover?ts=42", urls.forBook(requireNotNull(found)))
        assertTrue(sources.catalogue(ProfileId("other"), book.id).toList().all { it == null })
        assertTrue(sources.catalogue(owner.id, LibraryItemId("other")).toList().all { it == null })
        val otherServer = PhoneCoverSources(flowOf(owner), flowOf(emptyList()), backgroundScope) { _, _ ->
            flowOf(book.copy(serverId = ServerId("other")))
        }
        assertTrue(otherServer.catalogue(owner.id, book.id).toList().all { it == null })
    }

    @Test
    fun `a shelf can use the saved cover only for the matching server and download owner`() {
        val book = book()
        val owner = profile()
        val copy = OfflineBook(
            serverId = book.serverId, itemId = book.id, state = DownloadState.Complete,
            files = emptyList(), coverUri = "file:///cover", requestedBy = setOf(owner.id),
            isPinned = false, createdAt = Instant.EPOCH, updatedAt = Instant.EPOCH,
        )
        val covers = downloadedCovers(owner, listOf(copy))
        assertEquals(copy.coverUri, covers.forBook(book))
        assertNull(covers.forBook(book.copy(serverId = ServerId("other"))))
        assertNull(downloadedCovers(owner.copy(id = ProfileId("other")), listOf(copy)).forBook(book))
        assertNull(downloadedCovers(null, listOf(copy)).forBook(book))
    }
}
