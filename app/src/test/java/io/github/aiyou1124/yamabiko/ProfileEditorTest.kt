package io.github.aiyou1124.yamabiko

import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileEditorTest {
    private val tun = "tun-addr = \"10.9.0.2/24\""
    private val client = """
        password = "#a=b"
        exits = ["home=192.0.2.1:15300"]
        $tun
    """.trimIndent()

    @Test fun acceptsTunnelProfiles() {
        assertNull(checkProfile("$client\n[fec]\nenabled = true"))
        assertNull(checkProfile("$client\nsocks-listen = \"\" # not in use"))
        assertNull(checkProfile("""
            $tun
            nodes = ["tsubasa://pw@192.0.2.1:15300#home"]
            [route]
            split = "client"
        """.trimIndent()))
        assertNull(checkProfile("$tun\nserver = [\"192.0.2.1:15300\"]\npassword = key"))
    }

    @Test fun catchesIncompleteEditsBeforeSaving() {
        assertNotNull(checkProfile(client.replace(tun, "#$tun")))
        assertNotNull(checkProfile(client.replace(tun, "[fec]\n$tun")))
        assertNotNull(checkProfile(client.replace("#a=b", "")))
        assertNotNull(checkProfile(client.replace("192.0.2.1", "server.example")))
        assertNotNull(checkProfile(client.replace("[\"home=192.0.2.1:15300\"]", "[ ]")))
        assertNotNull(checkProfile(client + "\u0000"))
        val message = checkProfile("$client\nsocks-listen = \"127.0.0.1:1080\"")
        assertTrue(message.orEmpty().contains("socks-listen"))
        assertFalse(message.orEmpty().contains("#a=b"))
    }

    @Test fun handlesUtf8BomAndPreservesContent() {
        val text = "# 本机\r\n$client"
        assertEquals(text, readProfile(("\uFEFF" + text).byteInputStream()))
    }

    @Test fun rejectsInvalidDocuments() {
        assertThrows(CharacterCodingException::class.java) {
            readProfile(byteArrayOf(0xC1.toByte(), 0x00).inputStream())
        }
        for (text in listOf("", "  \r\n", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) { readProfile(text.byteInputStream()) }
        }
    }

    @Test fun enforcesLimitInBytesOnImportAndSave() {
        val limit = 256 * 1024
        val atLimit = client + "\n#" + " ".repeat(limit - client.length - 2)
        assertEquals(atLimit, readProfile(atLimit.byteInputStream()))
        assertNull(checkProfile(atLimit))
        val overLimit = atLimit.dropLast(1) + "字"
        assertThrows(IllegalArgumentException::class.java) { readProfile(overLimit.byteInputStream()) }
        assertNotNull(checkProfile(overLimit))
    }
}
