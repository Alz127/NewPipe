// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JamInviteTest {
    @Test
    fun deepLinkCarriesServerAndRoomButNoCredential() {
        val invite = JamInvite.fromAppLink("listenroom://join?invite=https%3A%2F%2Fexample.org%2Fjam%2Fjoin%2FABCDE")
        assertEquals("https://example.org/jam", invite.server)
        assertEquals("ABCDE", invite.code)
        assertEquals("https://example.org/jam/join/ABCDE", invite.link)
    }

    @Test
    fun rejectInvalidInvitation() {
        for (link in listOf("https://example.org/join/abcde", "http://example.org/join/ABCDE", "https://user@example.org/join/ABCDE", "https://example.org/join/ABCDE?token=x")) {
            assertThrows(IllegalArgumentException::class.java) { JamInvite.fromLink(link) }
        }
    }

    @Test
    fun textImportsPreserveOrderDuplicatesAndTitledExports() {
        val source = "#EXTM3U\r\n- Title: https://example.org/one\r\nhttps://example.org/list?a=1&b=2\nhttps://example.org/one"
        assertEquals(listOf("https://example.org/one", "https://example.org/list?a=1&b=2", "https://example.org/one"), PlaylistLinks.parse(source))
        assertThrows(IllegalArgumentException::class.java) { PlaylistLinks.parse("No links") }
    }
}
