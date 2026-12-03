/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.blocking

import java.net.InetAddress
import java.net.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SsrfSafeNetworkTest {
    @Test
    fun `newClient disables system proxies and automatic redirects`() {
        val client = SsrfSafeOkHttp.newClient()

        assertEquals(Proxy.NO_PROXY, client.proxy)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }

    @Test(expected = SsrfBlockedException::class)
    fun `SsrfSafeDns rejects mixed public and private DNS answers`() {
        val dns = SsrfSafeDns {
            listOf(
                InetAddress.getByName("93.184.216.34"),
                InetAddress.getByName("192.168.1.1"),
            )
        }
        dns.lookup("rebind.example")
    }

    @Test
    fun `SsrfAddressValidator allows public IPv4 and blocks RFC1918 and loopback`() {
        assertTrue(SsrfAddressValidator.isPublicRoutable(InetAddress.getByName("93.184.216.34")))
        assertFalse(SsrfAddressValidator.isPublicRoutable(InetAddress.getByName("127.0.0.1")))
        assertFalse(SsrfAddressValidator.isPublicRoutable(InetAddress.getByName("10.0.0.1")))
        assertFalse(SsrfAddressValidator.isPublicRoutable(InetAddress.getByName("169.254.169.254")))
    }
}
