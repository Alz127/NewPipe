// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.jam

import java.net.URI
import java.net.URLDecoder

internal data class JamInvite(val server: String, val code: String) {
    val link get() = "$server/join/$code"

    companion object {
        val codes = Regex("[A-HJ-NP-Z2-9]{5}")

        fun fromLink(link: String): JamInvite {
            val uri = URI(link)
            require(uri.query == null && uri.fragment == null && uri.rawPath.contains("/join/"))
            val code = uri.rawPath.substringAfterLast("/join/")
            require(codes.matches(code))
            return JamInvite(JamApi.endpoint(link.substringBeforeLast("/join/")), code)
        }

        fun fromAppLink(link: String): JamInvite {
            val uri = URI(link)
            require(uri.scheme == "listenroom" && uri.rawAuthority == "join" && uri.rawPath.isEmpty())
            val query = requireNotNull(uri.rawQuery)
            require(query.startsWith("invite=") && !query.contains('&'))
            return fromLink(URLDecoder.decode(query.substringAfter('='), "UTF-8"))
        }
    }
}
