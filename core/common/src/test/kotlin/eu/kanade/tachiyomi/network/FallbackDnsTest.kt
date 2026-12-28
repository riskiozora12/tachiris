package eu.kanade.tachiyomi.network

import io.kotest.matchers.shouldBe
import okhttp3.Dns
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.UnknownHostException

class FallbackDnsTest {

    private val primaryAddress = InetAddress.getByName("1.2.3.4")
    private val fallbackAddress = InetAddress.getByName("5.6.7.8")

    @Test
    fun `primary answer is used when it resolves`() {
        val dns = FallbackDns(
            primary = Dns { listOf(primaryAddress) },
            fallback = Dns { listOf(fallbackAddress) },
        )
        dns.lookup("example.com") shouldBe listOf(primaryAddress)
    }

    @Test
    fun `fallback answers when primary fails, then primary is skipped during cooldown`() {
        var primaryCalls = 0
        var now = 0L
        val dns = FallbackDns(
            primary = Dns {
                primaryCalls++
                throw UnknownHostException(it)
            },
            fallback = Dns { listOf(fallbackAddress) },
            cooldownMs = 60_000,
            clock = { now },
        )
        dns.lookup("example.com") shouldBe listOf(fallbackAddress)
        dns.lookup("example.com") shouldBe listOf(fallbackAddress)
        primaryCalls shouldBe 1

        now = 61_000
        dns.lookup("example.com") shouldBe listOf(fallbackAddress)
        primaryCalls shouldBe 2
    }

    @Test
    fun `both failing throws the fallback error`() {
        val dns = FallbackDns(
            primary = Dns { throw UnknownHostException("primary") },
            fallback = Dns { throw UnknownHostException("fallback") },
        )
        assertThrows<UnknownHostException> { dns.lookup("example.com") }.message shouldBe "fallback"
    }
}
