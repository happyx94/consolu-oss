package com.lulabs.consolu.core.ssh

import com.jcraft.jsch.JSch

/** Per-session algorithm preferences (never JSch's static globals). Modern first; legacy last. */
internal object SshAlgorithms {
    val KEX = listOf(
        "mlkem768x25519-sha256",
        "sntrup761x25519-sha512",
        "sntrup761x25519-sha512@openssh.com",
        "curve25519-sha256",
        "curve25519-sha256@libssh.org",
        "ecdh-sha2-nistp256",
        "ecdh-sha2-nistp384",
        "ecdh-sha2-nistp521",
        "diffie-hellman-group16-sha512",
        "diffie-hellman-group18-sha512",
        "diffie-hellman-group14-sha256",
        // Last: JSch 2.28.8's DH-GEX failed against OpenSSH 10.2 in the lane-net spike (open item).
        "diffie-hellman-group-exchange-sha256",
    )

    val HOST_KEY = listOf(
        "ssh-ed25519-cert-v01@openssh.com",
        "ecdsa-sha2-nistp256-cert-v01@openssh.com",
        "ecdsa-sha2-nistp384-cert-v01@openssh.com",
        "ecdsa-sha2-nistp521-cert-v01@openssh.com",
        "rsa-sha2-512-cert-v01@openssh.com",
        "rsa-sha2-256-cert-v01@openssh.com",
        "ssh-ed25519",
        "ecdsa-sha2-nistp256",
        "ecdsa-sha2-nistp384",
        "ecdsa-sha2-nistp521",
        "rsa-sha2-512",
        "rsa-sha2-256",
    )

    val CIPHER = listOf(
        "chacha20-poly1305@openssh.com",
        "aes128-gcm@openssh.com",
        "aes256-gcm@openssh.com",
        "aes128-ctr",
        "aes192-ctr",
        "aes256-ctr",
    )

    val MAC = listOf(
        "hmac-sha2-256-etm@openssh.com",
        "hmac-sha2-512-etm@openssh.com",
        "hmac-sha2-256",
        "hmac-sha2-512",
        // NIT-13 (0.4, net04): kept as the LAST resort, by decision — OpenSSH 10.2's own client default still ends with these
        // two; HMAC-SHA1 has no practical forgery attack; they're used only with a ctr cipher against a server that has no
        // SHA-2 MAC (pre-2011 OpenSSH, old dropbear/embedded boxes). The negotiated MAC is in the connection diagnostics.
        "hmac-sha1-etm@openssh.com",
        "hmac-sha1",
    )

    val PUBKEY = listOf(
        "ssh-ed25519-cert-v01@openssh.com",
        "ecdsa-sha2-nistp256-cert-v01@openssh.com",
        "ecdsa-sha2-nistp384-cert-v01@openssh.com",
        "ecdsa-sha2-nistp521-cert-v01@openssh.com",
        "rsa-sha2-512-cert-v01@openssh.com",
        "rsa-sha2-256-cert-v01@openssh.com",
        "ssh-ed25519",
        "ecdsa-sha2-nistp256",
        "ecdsa-sha2-nistp384",
        "ecdsa-sha2-nistp521",
        "rsa-sha2-512",
        "rsa-sha2-256",
    )

    /** Host-key algorithms whose key type is in [knownTypes] go first (OpenSSH does the same for known hosts). */
    fun hostKeyOrder(knownTypes: List<String>): List<String> {
        if (knownTypes.isEmpty()) return HOST_KEY
        val want = knownTypes.flatMap { t ->
            when (t) {
                "ssh-rsa", "rsa-sha2-512", "rsa-sha2-256" -> listOf("rsa-sha2-512", "rsa-sha2-256")
                else -> listOf(t)
            }
        }.toSet()
        val (first, rest) = HOST_KEY.partition { it in want }
        return first + rest
    }

    fun config(preferredAuth: String, knownHostKeyTypes: List<String>): java.util.Hashtable<String, String> {
        val c = java.util.Hashtable<String, String>()
        c["kex"] = KEX.joinToString(",")
        c["server_host_key"] = hostKeyOrder(knownHostKeyTypes).joinToString(",")
        c["cipher.c2s"] = CIPHER.joinToString(",")
        c["cipher.s2c"] = CIPHER.joinToString(",")
        c["mac.c2s"] = MAC.joinToString(",")
        c["mac.s2c"] = MAC.joinToString(",")
        c["compression.c2s"] = "none"
        c["compression.s2c"] = "none"
        c["PubkeyAcceptedAlgorithms"] = PUBKEY.joinToString(",")
        c["PreferredAuthentications"] = preferredAuth
        c["StrictHostKeyChecking"] = "yes" // our HostKeyRepository asks the verifier; "yes" makes JSch fail on anything but OK
        c["HashKnownHosts"] = "no"
        c["prefer_known_host_key_types"] = "no" // ordering done above from preferredHostKeyTypes
        c["enable_server_sig_algs"] = "yes"
        c["enable_strict_kex"] = "yes"
        c["MaxAuthTries"] = "6"
        return c
    }
}

/**
 * Instantiates (and initializes) every algorithm Consolu offers, on THIS runtime — the on-device check the JVM can't
 * do (Android's Conscrypt vs the JDK). Debug screen / QA: every line should be OK on API 31–36.
 */
object SshSelfTest {
    data class Result(val kind: String, val name: String, val ok: Boolean, val detail: String?)

    /**
     * One static call for a debug / About entry (blocking, ~0.1–1 s; call off the main thread). Plain text, not
     * localized: first line "SSH self-test: N/M OK (JSch <version> …)", then one line per failure, then "all OK" or nothing.
     */
    @JvmStatic
    fun report(): String {
        val r = run()
        val sb = StringBuilder()
        sb.append("SSH self-test: ").append(r.count { it.ok }).append('/').append(r.size).append(" OK")
        sb.append(" (JSch ").append(JSch.VERSION).append(" + BouncyCastle lightweight)\n")
        for (x in r) if (!x.ok) sb.append("FAIL ").append(x.kind).append(' ').append(x.name).append(x.detail?.let { ": $it" } ?: "").append('\n')
        if (r.all { it.ok }) sb.append("all OK\n")
        return sb.toString()
    }

    @JvmStatic
    fun run(): List<Result> {
        val out = ArrayList<Result>()
        val session = try {
            JSch().getSession("selftest", "127.0.0.1", 22)
        } catch (e: Exception) {
            return listOf(Result("session", "jsch", false, e.toString()))
        }
        val sessionClass = Class.forName("com.jcraft.jsch.Session")
        fun call(name: String, vararg args: Any?): Boolean {
            val types = args.map { if (it is String) String::class.java else sessionClass }.toTypedArray()
            val m = sessionClass.getDeclaredMethod(name, *types)
            m.isAccessible = true
            return m.invoke(null, *args) as Boolean
        }
        val kemKex = setOf("mlkem768x25519-sha256", "sntrup761x25519-sha512", "sntrup761x25519-sha512@openssh.com", "curve25519-sha256", "curve25519-sha256@libssh.org")
        for (k in SshAlgorithms.KEX) {
            out.add(check("kex", k) {
                when {
                    k in kemKex -> call("checkKex", session, JSch.getConfig(k))
                    k.startsWith("ecdh-sha2-nistp") -> {
                        val e = Class.forName(JSch.getConfig("ecdh-sha2-nistp")).getDeclaredConstructor().newInstance() as com.jcraft.jsch.ECDH
                        e.init(k.removePrefix("ecdh-sha2-nistp").toInt())
                        e.q.isNotEmpty()
                    }
                    else -> { // finite-field DH: JCE "DH" key agreement + JSch's class loads (DHG16 etc. are package-private)
                        Class.forName(JSch.getConfig(k)).getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                        Class.forName(JSch.getConfig("dh")).getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                        javax.crypto.KeyAgreement.getInstance("DH") != null
                    }
                }
            })
        }
        for (c in SshAlgorithms.CIPHER) out.add(check("cipher", c) { call("checkCipher", JSch.getConfig(c)) })
        for (m in SshAlgorithms.MAC) out.add(check("mac", m) { call("checkMac", JSch.getConfig(m)) })
        for (s in listOf("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "rsa-sha2-512", "rsa-sha2-256")) {
            out.add(check("signature", s) {
                val sig = Class.forName(JSch.getConfig(s)).getDeclaredConstructor().newInstance() as com.jcraft.jsch.Signature
                sig.init()
                true
            })
        }
        for ((label, type, size) in listOf(Triple("keygen ed25519", com.jcraft.jsch.KeyPair.ED25519, 256), Triple("keygen ecdsa-256", com.jcraft.jsch.KeyPair.ECDSA, 256))) {
            out.add(check("keygen", label) {
                val kp = com.jcraft.jsch.KeyPair.genKeyPair(JSch(), type, size)
                val ok = kp.publicKeyBlob.isNotEmpty()
                kp.dispose()
                ok
            })
        }
        return out
    }

    private fun check(kind: String, name: String, f: () -> Boolean): Result = try {
        Result(kind, name, f(), null)
    } catch (e: Throwable) {
        val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        Result(kind, name, false, c.javaClass.simpleName + ": " + (c.message ?: ""))
    }
}
