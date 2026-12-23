package com.iqscanner.link

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.concurrent.thread

/** 1.2.0: news of ISHTAR from the signed file that the PC reads too (utils/channel.py). */
class ChannelTest {
    companion object {
        /** Made on the PC with release.py's own code (utils/signing.py, utils/channel.py). */
        const val PC_KEY = "3059301306072a8648ce3d020106082a8648ce3d03010703420004b3c63d390821b2cce81cc535cfe4fd05e60aa901b409108edf5fd6" +
            "d5b0295db5f064ee1361c637d04d123945d5a9d9fdc742b4ba04216e525a9dd966f9f5bf09"
        const val PC_FILE = "eyJwYXlsb2FkIjogIntcImFkZHJlc3Nlc1wiOiBbXCJodHRwczovL2EuZXhhbXBsZS9pc2h0YXIvXCIsIFwiaHR0cHM6Ly9iLmV4YW1wbGUv" +
            "XCJdLCBcImFuZHJvaWRcIjoge1wiY29kZVwiOiAxNDAsIFwiZmlsZXNcIjoge1wiYW55XCI6IHtcImZpbGVcIjogXCJJU0hUQVJfTGlua18x" +
            "LjMuMC5hcGtcIiwgXCJzaGEyNTZcIjogXCIwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAw" +
            "MDAwMDAwMDAwXCIsIFwic2l6ZVwiOiA3MzQwMDMyfX0sIFwibm90ZXNcIjogW1wiR3LDtsOfZXIgJiBzY2huZWxsZXIg4oCTINi52LTYqtin" +
            "2LFcIiwgXCJUd29cIl0sIFwic3RvcmVcIjogXCJcIiwgXCJ2ZXJzaW9uXCI6IFwiMS4zLjBcIn0sIFwiZGVza3RvcFwiOiB7XCJ2ZXJzaW9u" +
            "XCI6IFwiMS4yLjFcIn0sIFwiaXNzdWVkXCI6IFwiMjAyNi0xMi0yM1wiLCBcIm5vdGljZVwiOiB7XCJsZXZlbFwiOiBcImluZm9cIiwgXCJ0" +
            "ZXh0XCI6IFwiSGVsbG8gZnJvbSBJU0hUQVJcIiwgXCJ1bnRpbFwiOiBcIjIwMjctMDEtMzFcIn0sIFwic2VyaWFsXCI6IDI5MDAwMDAxLCBc" +
            "InZcIjogMX0iLCAic2lnIjogIk1FWUNJUUN1eE15Y2ZvWGZRb0pTS1l6ZTF4YjVib1JqWDM5YmRrWWMxMEVKN25peEtRSWhBSnJlQ2hFQkVt" +
            "K1B4cmxTQWpuOWpYZXh6dWNSc3E5R1hBSHJRYTM3Q3I4UiJ9Cg=="
    }

    private val pair: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val key = pair.public.encoded.joinToString("") { "%02x".format(it) }

    private fun sealed(data: JSONObject, by: KeyPair = pair): ByteArray {
        val text = data.toString()
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(by.private)
            update(text.toByteArray())
            sign()
        }
        return JSONObject().put("payload", text).put("sig", Base64.getEncoder().encodeToString(sig)).toString().toByteArray()
    }

    private fun data(serial: Int, code: Int = 200, version: String = "2.0.0") = JSONObject().put("serial", serial).put("android",
        JSONObject().put("version", version).put("code", code).put("files", JSONObject().put("any", JSONObject().put("file", "a.apk"))))

    private fun tmp(): File = Files.createTempDirectory("channel").toFile()

    /** A web place on this computer; `files`: what is there now. */
    private class Web : AutoCloseable {
        val files = HashMap<String, ByteArray>()
        val asked = ArrayList<String>()
        private val s = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${s.localPort}/"

        init {
            thread(isDaemon = true) {
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (_: Exception) { break }
                    c.use {
                        val r = it.getInputStream().bufferedReader()
                        val path = (r.readLine() ?: "").split(" ").getOrElse(1) { "/" }
                        while (!r.readLine().isNullOrEmpty()) { /* the rest of the request */ }
                        asked.add(path)
                        val b = files[path.trimStart('/')]
                        val head = if (b == null) "HTTP/1.1 404 Not Found" else "HTTP/1.1 200 OK"
                        it.getOutputStream().write("$head\r\nContent-Length: ${b?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray())
                        if (b != null) it.getOutputStream().write(b)
                        it.getOutputStream().flush()
                    }
                }
            }
        }

        override fun close() = s.close()
    }

    @Test
    fun the_pcs_own_file_is_read() {
        val raw = Base64.getDecoder().decode(PC_FILE)
        assertNotNull(Channel.open(raw, PC_KEY))
        val dir = tmp()
        val kept = File(dir, Channel.FILE).also { it.writeBytes(raw) }
        val c = Channel(Channel.Conf(listOf("https://old.example/"), PC_KEY), kept)
        val n = c.newer(130)!!
        assertEquals("1.3.0", n.version)
        assertEquals(140, n.code)
        assertEquals(listOf("Größer & schneller – عشتار", "Two"), n.notes)
        // at the places the file names first, then at those the app came with
        assertEquals(listOf("https://a.example/ishtar/", "https://b.example/", "https://old.example/").map { it + "ISHTAR_Link_1.3.0.apk" }, n.files)
        assertNull(c.newer(140))
        assertEquals("Hello from ISHTAR", c.notice("2027-01-31"))
        assertEquals("", c.notice("2027-02-01"))
        // one letter changed, or another's signature: not believed
        val bad = String(raw).replace("Hello from", "Hullo from").toByteArray()
        assertNull(Channel.open(bad, PC_KEY))
        assertNull(Channel.open(raw, key))
        assertNull(Channel.open("{}".toByteArray(), PC_KEY))
        assertNull(Channel.open(raw, "zz"))
    }

    @Test
    fun the_first_place_that_has_a_good_file_counts() {
        Web().use { a ->
            Web().use { b ->
                val dir = tmp()
                val kept = File(dir, Channel.FILE)
                val conf = Channel.Conf.of("{\"addresses\": [\"${a.address}x\", \"${b.address}\", \"http://elsewhere.example/\"], \"public_key\": \"$key\"}")
                assertEquals(listOf(a.address + "x/", b.address), conf.addresses)      // plain http only on this computer
                val c = Channel(conf, kept)
                assertTrue(c.on)
                assertFalse(c.refresh())                                            // nothing anywhere yet
                assertTrue(c.ageHours() > 1000)
                val other = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
                a.files["x/channel.json"] = sealed(data(9), other)                      // somebody else's
                b.files["channel.json"] = sealed(data(5))
                assertTrue(c.refresh())
                assertEquals("2.0.0", c.newer(130)!!.version)
                assertTrue(c.newer(130)!!.files.contains(b.address + "a.apk"))
                assertTrue(c.ageHours() < 1)
                // kept for the next start, also with no network
                assertEquals("2.0.0", Channel(conf, kept).newer(130)!!.version)
                // an older file never takes its place
                b.files["channel.json"] = sealed(data(4, version = "1.0.0"))
                assertFalse(c.refresh())
                assertEquals("2.0.0", c.newer(130)!!.version)
                b.files["channel.json"] = sealed(data(6, code = 100))
                assertTrue(c.refresh())
                assertNull(c.newer(130))                                              // no newer than this one
            }
        }
    }

    @Test
    fun without_the_publishers_addresses_nothing_is_asked() {
        val c = Channel(Channel.Conf.of("{\"addresses\": [], \"public_key\": \"\"}"), File(tmp(), "c.json"))
        assertFalse(c.on)
        assertFalse(c.refresh())
        assertNull(c.newer(1))
        assertEquals("", c.notice("2027-01-01"))
        assertFalse(Channel.Conf.of("not json").on)
    }
}
