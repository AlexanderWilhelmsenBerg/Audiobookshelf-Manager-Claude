package com.example.shelfplayer.core.datastore

import com.example.shelfplayer.core.model.ProfileId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedProfileAccessTest {
    @Test
    fun authorizationIsProcessLocalAndRevocationInvalidatesTheGeneration() {
        val access = LinkedProfileAccess()
        val child = ProfileId("child")
        val parent = ProfileId("parent")
        assertNull(access.profile.value)

        access.authorize(child)
        assertEquals(child, access.profile.value)
        val authorized = access.generation
        access.authorize(child)
        assertEquals(authorized, access.generation)

        access.authorize(null)
        assertNull(access.profile.value)
        assertTrue(access.generation > authorized)
        access.authorize(parent)
        assertEquals(parent, access.profile.value)
    }
}
