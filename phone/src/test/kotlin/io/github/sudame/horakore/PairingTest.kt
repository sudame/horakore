package io.github.sudame.horakore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingTest {
    @Test fun `TV のページが渡すリンクを読む`() {
        assertEquals(
            Pairing(Tv("192.168.10.5", 8080), "abc234"),
            Pairing.parse("horakore://pair?host=192.168.10.5&port=8080&key=abc234"),
        )
    }

    @Test fun `家の外の住所は受け付けない`() {
        for (host in listOf("8.8.8.8", "example.com", "172.32.0.1", "192.168.1.5.example.com", "192.168.1.999", "10.0.0", "")) {
            assertNull(host, Pairing.parse("horakore://pair?host=$host&port=8080&key=abc"))
        }
    }

    @Test fun `欠けたリンクや別のリンクは受け付けない`() {
        assertNull(Pairing.parse("horakore://pair"))
        assertNull(Pairing.parse("horakore://pair?host=10.0.0.1&port=0&key=abc"))
        assertNull(Pairing.parse("horakore://pair?host=10.0.0.1&port=8080"))
        assertNull(Pairing.parse("https://pair?host=10.0.0.1&port=8080&key=abc"))
        assertNull(Pairing.parse("horakore://pair?host=10.0.0.1&port=8080&key=a b"))
    }
}
