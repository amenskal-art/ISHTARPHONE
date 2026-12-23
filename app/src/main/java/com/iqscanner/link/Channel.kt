package com.iqscanner.link

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * News of ISHTAR (1.2.0): the PC's channel (utils/channel.py), read on the phone.
 *
 * One small signed file, `channel.json`, at one or more addresses says which version is the
 * newest, what is new in it and where it is.  The publisher makes it with `release.py` on the
 * PC, which also puts the addresses and the public key into assets/channel.json here.  A file
 * that was not signed with the publisher's key is ignored, and so is one older than the newest
 * one seen.  Nothing about the user or the phone is sent.
 *
 * Plain Kotlin (ChannelTest); the card that shows it is in MainActivity.
 */
class Channel(private val conf: Conf, private val kept: File, private val agent: String = "ISHTAR-Link") {

    /** What the app came with: where to look, and whose signature to believe. */
    class Conf(val addresses: List<String>, val key: String) {
        val on: Boolean get() = addresses.isNotEmpty() && key.isNotEmpty()

        companion object {
            fun of(json: String): Conf = try {
                val o = JSONObject(json)
                Conf(places(o.optJSONArray("addresses")), o.optString("public_key").trim())
            } catch (_: JSONException) {
                Conf(emptyList(), "")
            }
        }
    }

    /** A newer version: `file` the addresses of its APK, `store` its page in a store ("": none). */
    class News(val version: String, val code: Int, val notes: List<String>, val files: List<String>, val store: String,
               val size: Long)

    @Volatile private var data: JSONObject? = null

    init {
        data = try {
            if (conf.on && kept.isFile) open(kept.readBytes(), conf.key) else null
        } catch (_: IOException) {
            null
        }
    }

    val on: Boolean get() = conf.on

    /** The places to look: those the newest file names, then those the app came with. */
    fun addresses(): List<String> = (places(data?.optJSONArray("addresses")) + conf.addresses).distinct()

    /** Hours since the file was last read well. */
    fun ageHours(now: Long = System.currentTimeMillis()): Double =
        if (data == null || !kept.isFile) 1e9 else (now - kept.lastModified()) / 3.6e6

    /** Reads the file from the first place that has a good one.  False: none could be reached. */
    fun refresh(): Boolean {
        if (!conf.on) return false
        val known = data?.optLong("serial") ?: 0L
        for (a in addresses()) {
            val raw = try {
                get(a + FILE)
            } catch (_: IOException) {
                continue
            }
            val d = open(raw, conf.key) ?: continue
            if (d.optLong("serial") < known) continue
            data = d
            try {
                kept.parentFile?.mkdirs()
                val part = File(kept.path + ".part")
                part.writeBytes(raw)
                part.renameTo(kept)
            } catch (_: IOException) {
                // (it is read again next time)
            }
            return true
        }
        return false
    }

    /** A version newer than the one with this version code; null: none. */
    fun newer(code: Int): News? {
        val a = data?.optJSONObject("android") ?: return null
        val c = a.optInt("code")
        if (c <= code) return null
        val f = a.optJSONObject("files")?.optJSONObject("any")
        val n = News(a.optString("version", "?"), c, strings(a.optJSONArray("notes")), addressesOf(f), a.optString("store").trim(),
            f?.optLong("size") ?: 0L)
        return if (n.files.isEmpty() && n.store.isEmpty()) null else n
    }

    /** A word to everybody ("": none).  `today`: 2027-01-31. */
    fun notice(today: String): String {
        val n = data?.optJSONObject("notice") ?: return ""
        val until = n.optString("until")
        return if (until.isNotEmpty() && today > until) "" else n.optString("text").trim().take(600)
    }

    /** Every address of a {"file": ...} record: a full address as it is, a name at every place. */
    private fun addressesOf(rec: JSONObject?): List<String> {
        if (rec == null) return emptyList()
        val out = ArrayList<String>()
        for (n in listOf(rec.optString("file")) + strings(rec.optJSONArray("mirrors"))) {
            if (n.isBlank()) continue
            if (n.startsWith("http://", true) || n.startsWith("https://", true)) {
                if (allowed(n)) out.add(n)
            } else for (a in addresses()) out.add(a + n.trimStart('/'))
        }
        return out.distinct()
    }

    private fun get(address: String): ByteArray {
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.useCaches = false
            c.setRequestProperty("User-Agent", agent)
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = ByteArrayOutputStream()
            val b = ByteArray(16384)
            c.inputStream.use { i ->
                while (true) {
                    val k = i.read(b)
                    if (k < 0) break
                    out.write(b, 0, k)
                    if (out.size() > MAX_BYTES) throw IOException("too large")
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val FILE = "channel.json"
        const val CHECK_HOURS = 6.0
        private const val MAX_BYTES = 512 * 1024

        /** The file's content, if it was signed with the key (SubjectPublicKeyInfo in hex); null: it was not. */
        fun open(raw: ByteArray, key: String): JSONObject? = try {
            val env = JSONObject(String(raw, Charsets.UTF_8))
            val payload = env.getString("payload")
            val s = Signature.getInstance("SHA256withECDSA")
            s.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes(key))))
            s.update(payload.toByteArray(Charsets.UTF_8))
            if (s.verify(Base64.getDecoder().decode(env.getString("sig")))) JSONObject(payload).takeIf { it.optLong("serial") > 0 }
            else null
        } catch (_: JSONException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun bytes(hex: String): ByteArray {
            require(hex.length % 2 == 0)
            return ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        }

        private fun strings(a: JSONArray?): List<String> =
            if (a == null) emptyList() else (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }

        /** Only https (plain http for this very machine: the tests). */
        private fun allowed(a: String) = Regex("(?i)^(https://|http://(localhost|127\\.0\\.0\\.1)(:\\d+)?/).*").matches(a)

        private fun places(a: JSONArray?): List<String> =
            strings(a).filter { allowed(it) }.map { if (it.endsWith("/")) it else "$it/" }.distinct()
    }
}
