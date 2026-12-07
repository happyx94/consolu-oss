package com.lulabs.consolu.core.model

/**
 * Consolu's data model (pure Kotlin, no android.*): hosts, routes, auth references, keys, Cloudflare identities,
 * known hosts. Secrets are never stored in these objects, only references ("refs") to Vault items (data/Vault).
 * JSON codecs: [ModelJson]. Lane app-core.
 */

/** How the TCP stream to the SSH server is made. */
sealed class Route {
    /** Plain TCP to hostname:port (also covers Tailscale / WARP private IPs). */
    object Direct : Route() {
        override fun toString() = "Direct"
    }

    /**
     * SSH carried over a WebSocket to `wss://accessHostname` through Cloudflare Access (what `cloudflared access ssh`
     * does). The tunnel on the far side decides the real SSH server; [Host.hostname]/[Host.port] are informational
     * for this route (shown in the UI, used as the default known-hosts label is NOT them: see [KnownHost.idFor]).
     */
    data class CloudflareAccess(val accessHostname: String, val auth: AccessAuth) : Route()

    /**
     * ProxyJump chain (0.4, POWER_CONTRACT P-5): [via] = hop host ids in order (1..[MAX_HOPS]). Hop 1 uses its own route
     * (Direct or Cloudflare Access); hops 2..n and the target are reached with `direct-tcpip` from the previous hop to their
     * `hostname:port`. A hop whose own route is Jump is not allowed (see [Host.validate] with a hop lookup).
     */
    data class Jump(val via: List<String>) : Route() {
        companion object {
            const val MAX_HOPS = 3
        }
    }
}

/** Port-forward kinds (0.4, P-3/P-4). Remote forwarding (-R) is out of scope. */
enum class ForwardKind(val key: String) {
    /** `-L`: 127.0.0.1:bindPort on the phone → destHost:destPort as the server sees it. */
    LOCAL("local"),

    /** `-D`: SOCKS5 proxy on 127.0.0.1:bindPort; destinations resolved by the server. */
    DYNAMIC("dynamic");

    companion object {
        fun fromKey(k: String?): ForwardKind? = values().firstOrNull { it.key == k }
    }
}

/** One saved port forward of a host (0.4). Binds to loopback only (P-3). */
data class ForwardSpec(
    val id: String,
    val kind: ForwardKind,
    /** Phone side, 127.0.0.1 only, [MIN_BIND_PORT]..65535. */
    val bindPort: Int,
    /** LOCAL only: as the server sees it ("localhost" = the server itself). Ignored for DYNAMIC. */
    val destHost: String = "",
    /** LOCAL only: 1..65535. Ignored for DYNAMIC. */
    val destPort: Int = 0,
    val label: String = "",
    /** Start when this host's session connects (and after each automatic reconnect). */
    val autoStart: Boolean = false,
) {
    companion object {
        const val MIN_BIND_PORT = 1024
        const val MAX_PER_HOST = 16
    }

    /** Field-level problems; empty = valid. DYNAMIC ignores destHost/destPort. */
    fun validate(): List<ForwardFieldError> {
        val out = ArrayList<ForwardFieldError>()
        if (bindPort !in MIN_BIND_PORT..65535) {
            out.add(ForwardFieldError(ForwardField.BIND_PORT, ParseError(ParseErrorCode.FORWARD_PORT_RANGE, bindPort.toString())))
        }
        if (kind == ForwardKind.LOCAL) {
            if (destHost.isBlank()) {
                out.add(ForwardFieldError(ForwardField.DEST_HOST, ParseError(ParseErrorCode.MISSING_HOST)))
            } else {
                val r = QuickConnect.validateHostname(destHost)
                if (r is QuickConnect.Result.Err) out.add(ForwardFieldError(ForwardField.DEST_HOST, r.error))
            }
            if (destPort !in 1..65535) {
                out.add(ForwardFieldError(ForwardField.DEST_PORT, ParseError(ParseErrorCode.PORT_RANGE, destPort.toString())))
            }
        }
        return out
    }

    /** "127.0.0.1:8080 → localhost:80" / "127.0.0.1:1080 (SOCKS)" — plain text for logs/tests; the UI formats its own. */
    fun summary(): String = when (kind) {
        ForwardKind.LOCAL -> "127.0.0.1:$bindPort → ${if (destHost.contains(':')) "[$destHost]" else destHost}:$destPort"
        ForwardKind.DYNAMIC -> "127.0.0.1:$bindPort (SOCKS)"
    }
}

enum class ForwardField { BIND_PORT, DEST_HOST, DEST_PORT }
data class ForwardFieldError(val field: ForwardField, val error: ParseError)

sealed class AccessAuth {
    /** The user signs in in an in-app browser; the app token is cached per Access hostname ([CfIdentity]). */
    object BrowserSignIn : AccessAuth() {
        override fun toString() = "BrowserSignIn"
    }

    /** A Cloudflare service token; [tokenRef] = the [CfIdentity.id] of a [CfIdentityKind.SERVICE_TOKEN] identity. */
    data class ServiceToken(val tokenRef: String) : AccessAuth()
}

/** How the SSH user authenticates. */
sealed class HostAuth {
    /** Public key: [keyId] = [KeyEntry.id] (private key lives in the Vault). */
    data class Key(val keyId: String) : HostAuth()

    /** Saved password: [secretRef] = Vault item ref (kind PASSWORD). */
    data class Password(val secretRef: String) : HostAuth()

    /** Prompt for a password (or keyboard-interactive answers) on every connect; nothing saved. */
    object AskEveryTime : HostAuth() {
        override fun toString() = "AskEveryTime"
    }
}

/** Card accent colors (a fixed palette; the UI maps each to day/night tokens). */
enum class HostColor(val key: String) {
    AMBER("amber"), ORANGE("orange"), RED("red"), PINK("pink"), PURPLE("purple"),
    BLUE("blue"), TEAL("teal"), GREEN("green"), GRAY("gray");

    companion object {
        fun fromKey(k: String?): HostColor? = values().firstOrNull { it.key == k }
    }
}

data class Host(
    val id: String,
    /** Display name; [displayName] falls back to user@host[:port] when blank. */
    val name: String,
    /** Hostname or IP as the user typed it (IDN kept in Unicode; [QuickConnect.toAsciiHost] for DNS). */
    val hostname: String,
    val port: Int = 22,
    val username: String,
    val group: String? = null,
    val tags: List<String> = emptyList(),
    val color: HostColor? = null,
    val pinned: Boolean = false,
    val route: Route = Route.Direct,
    val auth: HostAuth = HostAuth.AskEveryTime,
    /** null = follow [Settings.tmuxDefault]. */
    val tmuxAutoAttach: Boolean? = null,
    /** SSH keep-alive interval in seconds; null = [Settings.keepAliveSecDefault]; 0 = off. */
    val keepAliveSec: Int? = null,
    val lastConnectedAt: Long? = null,
    val notes: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** 0.4: saved port forwards (loopback-bound on the phone), started from the workspace or on connect ([ForwardSpec.autoStart]). */
    val forwards: List<ForwardSpec> = emptyList(),
) {
    val displayName: String get() = name.ifBlank { address }

    /** `user@host` / `user@host:port` / `user@[v6]:port` (port omitted when 22). */
    val address: String get() = QuickConnect.format(username.ifBlank { null }, hostname, port)

    fun effectiveTmux(settings: Settings): Boolean = tmuxAutoAttach ?: settings.tmuxDefault
    fun effectiveKeepAliveSec(settings: Settings): Int = keepAliveSec ?: settings.keepAliveSecDefault

    /**
     * Field-level problems the editor should show before saving; empty = valid.
     * [hopLookup] (0.4, optional) resolves Jump hop ids to saved hosts: with it, a hop that no longer exists
     * (JUMP_UNKNOWN_HOP) or whose own route is Jump (JUMP_HOP_IS_JUMP, no recursion) is reported too.
     */
    fun validate(hopLookup: ((String) -> Host?)? = null): List<HostFieldError> {
        val out = ArrayList<HostFieldError>()
        val hn = QuickConnect.validateHostname(hostname)
        if (hn is QuickConnect.Result.Err) out.add(HostFieldError(HostField.HOSTNAME, hn.error))
        if (port !in 1..65535) out.add(HostFieldError(HostField.PORT, ParseError(ParseErrorCode.PORT_RANGE, port.toString())))
        val userErr = QuickConnect.validateUsername(username, required = true)
        if (userErr != null) out.add(HostFieldError(HostField.USERNAME, userErr))
        val r = route
        if (r is Route.CloudflareAccess) {
            val h = QuickConnect.validateHostname(r.accessHostname)
            if (h is QuickConnect.Result.Err) out.add(HostFieldError(HostField.ACCESS_HOSTNAME, h.error))
            else if (h is QuickConnect.Result.Ok && h.target.isIp) out.add(
                HostFieldError(HostField.ACCESS_HOSTNAME, ParseError(ParseErrorCode.ACCESS_NEEDS_NAME, r.accessHostname))
            )
            // 1.2 fix52 (sec-vc47 SHOULD-1): the Access wire name is strict ([a-z0-9.-], core/cf AccessHost.strict): '_'
            // (tolerated for Direct / Jump SSH names) can't be a Cloudflare public hostname.
            else if (h is QuickConnect.Result.Ok && h.target.asciiHostname.contains('_')) out.add(
                HostFieldError(HostField.ACCESS_HOSTNAME, ParseError(ParseErrorCode.BAD_HOSTNAME_CHAR, r.accessHostname))
            )
        }
        val ka = keepAliveSec
        if (ka != null && (ka < 0 || ka > 3600)) out.add(HostFieldError(HostField.KEEPALIVE, ParseError(ParseErrorCode.KEEPALIVE_RANGE, ka.toString())))
        if (r is Route.Jump) validateJump(r, hopLookup, out)
        validateForwards(out)
        return out
    }

    private fun validateJump(r: Route.Jump, hopLookup: ((String) -> Host?)?, out: MutableList<HostFieldError>) {
        fun err(code: ParseErrorCode, detail: String = "") = out.add(HostFieldError(HostField.ROUTE, ParseError(code, detail)))
        val via = r.via
        if (via.isEmpty()) { err(ParseErrorCode.JUMP_NO_HOPS); return }
        if (via.size > Route.Jump.MAX_HOPS) err(ParseErrorCode.JUMP_TOO_MANY, via.size.toString())
        if (id in via) err(ParseErrorCode.JUMP_SELF, id)
        val seen = HashSet<String>()
        for (hop in via) if (!seen.add(hop)) { err(ParseErrorCode.JUMP_DUPLICATE, hop); break }
        if (hopLookup != null) {
            for (hop in via.distinct()) {
                if (hop == id) continue
                val h = hopLookup(hop)
                when {
                    h == null -> err(ParseErrorCode.JUMP_UNKNOWN_HOP, hop)
                    h.route is Route.Jump -> err(ParseErrorCode.JUMP_HOP_IS_JUMP, hop)
                }
            }
        }
    }

    private fun validateForwards(out: MutableList<HostFieldError>) {
        if (forwards.isEmpty()) return
        if (forwards.size > ForwardSpec.MAX_PER_HOST) {
            out.add(HostFieldError(HostField.FORWARDS, ParseError(ParseErrorCode.FORWARD_TOO_MANY, forwards.size.toString())))
        }
        val ports = HashSet<Int>()
        for (f in forwards) {
            f.validate().firstOrNull()?.let { out.add(HostFieldError(HostField.FORWARDS, it.error)) }
            if (!ports.add(f.bindPort)) {
                out.add(HostFieldError(HostField.FORWARDS, ParseError(ParseErrorCode.FORWARD_DUP_PORT, f.bindPort.toString())))
            }
        }
    }
}

enum class HostField { NAME, HOSTNAME, PORT, USERNAME, ACCESS_HOSTNAME, KEEPALIVE, ROUTE, FORWARDS }
data class HostFieldError(val field: HostField, val error: ParseError)

enum class KeyType(val sshName: String) {
    ED25519("ssh-ed25519"),
    ECDSA_P256("ecdsa-sha2-nistp256"),
    ECDSA_P384("ecdsa-sha2-nistp384"),
    ECDSA_P521("ecdsa-sha2-nistp521"),
    RSA("ssh-rsa");

    companion object {
        fun fromSshName(n: String): KeyType? = values().firstOrNull { it.sshName == n }
    }
}

data class KeyEntry(
    val id: String,
    val name: String,
    val type: KeyType,
    /** RSA modulus bits / EC curve bits / 256 for Ed25519. */
    val bits: Int,
    /** `ssh-ed25519 AAAA… comment` (one line, the authorized_keys format). */
    val publicKeyOpenSsh: String,
    /** `SHA256:…` exactly as `ssh-keygen -lf` prints it (unpadded base64). */
    val fingerprint: String,
    val createdAt: Long,
    /**
     * true = the key FILE was passphrase-protected when imported. The Vault copy is always the decrypted key,
     * encrypted at rest by the Keystore key (no passphrase prompt at connect); shown as an info badge only.
     */
    val hasPassphrase: Boolean = false,
    /** Vault item ref (kind PRIVATE_KEY) holding the private key (OpenSSH `openssh-key-v1`, unencrypted). */
    val vaultRef: String,
    /** "generated" or "imported". */
    val origin: String = "generated",
)

enum class CfIdentityKind(val key: String) {
    /** App token from the browser sign-in (Cf-Access-Token / CF_Authorization JWT), one per Access hostname. */
    BROWSER("browser"),

    /** Service token (Cf-Access-Client-Id + Cf-Access-Client-Secret), reusable by several hosts. */
    SERVICE_TOKEN("service_token");

    companion object {
        fun fromKey(k: String): CfIdentityKind? = values().firstOrNull { it.key == k }
    }
}

data class CfIdentity(
    val id: String,
    /** BROWSER: the Access hostname the token is for. SERVICE_TOKEN: the hostname it was added for (informational). */
    val accessHostname: String,
    val kind: CfIdentityKind,
    /** User-facing name (service tokens) — BROWSER identities show [email] or the hostname. */
    val label: String = "",
    /** Signed-in user's email (from the JWT `email` claim) when known. */
    val email: String? = null,
    /** SERVICE_TOKEN: first 8 chars of the Client ID + "…" for display (the full ID stays in the Vault). */
    val clientIdHint: String? = null,
    /** Token expiry (epoch millis) when known: JWT `exp` (BROWSER); null for service tokens (no expiry visible). */
    val expiresAt: Long? = null,
    /** Vault item ref: BROWSER = kind ACCESS_APP_TOKEN (the JWT); SERVICE_TOKEN = kind SERVICE_TOKEN (JSON id+secret). */
    val vaultRef: String,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    fun isExpired(nowMs: Long, skewMs: Long = 60_000L): Boolean = expiresAt != null && nowMs + skewMs >= expiresAt
}

/** A server host key the user trusted (TOFU). */
data class KnownHost(
    /** [idFor]: "host:port" (lowercase ASCII, IPv6 in brackets) for Direct, "cf:<accessHostname>" for Access. */
    val id: String,
    /** e.g. "ssh-ed25519", "ecdsa-sha2-nistp256", "rsa-sha2-512" key type name as the server sent it ("ssh-rsa"). */
    val keyType: String,
    /** "SHA256:…" (unpadded base64 of sha256(key blob)), same as ssh-keygen -l. */
    val fingerprint: String,
    /** Base64 of the public key blob (exact compare). */
    val publicKeyBase64: String,
    val firstSeen: Long,
    val lastSeen: Long = firstSeen,
    /** Host name shown in the Vault list (the host's display name when it was trusted). */
    val label: String = "",
) {
    companion object {
        /**
         * The known-hosts identity of a host: what the SSH server key is bound to. Route.Jump (0.4): the target is
         * reached by direct-tcpip to its own hostname:port, so it is bound like a Direct host (P-5).
         */
        fun idFor(host: Host): String = when (val r = host.route) {
            is Route.Direct -> idForDirect(host.hostname, host.port)
            is Route.CloudflareAccess -> "cf:" + (QuickConnect.toAsciiHost(r.accessHostname) ?: r.accessHostname.lowercase())
            is Route.Jump -> idForDirect(host.hostname, host.port)
        }

        fun idForDirect(hostname: String, port: Int): String {
            val h = (QuickConnect.toAsciiHost(hostname) ?: hostname).lowercase()
            return if (h.contains(':')) "[$h]:$port" else "$h:$port"
        }
    }
}

/** Result of comparing a presented server key with the known-hosts list. */
sealed class HostKeyCheck {
    /** Never seen: ask the user (TOFU sheet with the fingerprint). */
    object New : HostKeyCheck() {
        override fun toString() = "New"
    }

    /** Same key as trusted before: continue silently. */
    data class Match(val known: KnownHost) : HostKeyCheck()

    /** DIFFERENT key for a known host: hard stop (mismatch screen), never auto-accept. */
    data class Changed(val known: KnownHost, val presentedFingerprint: String, val presentedType: String) : HostKeyCheck()
}

enum class Theme(val key: String) {
    SYSTEM("system"), DARK("dark"), LIGHT("light");

    companion object {
        fun fromKey(k: String?): Theme = values().firstOrNull { it.key == k } ?: SYSTEM
    }
}

enum class Bell(val key: String) {
    OFF("off"), HAPTIC("haptic");

    companion object {
        fun fromKey(k: String?): Bell = values().firstOrNull { it.key == k } ?: OFF
    }
}

data class Settings(
    val theme: Theme = Theme.SYSTEM,
    /** Terminal font size in sp (pinch-zoom writes it back). */
    val terminalFontSizeSp: Float = 13f,
    /**
     * Key bar keys in order; ids are owned by lane term (term/ key bar). Empty = the term lane's default layout.
     */
    val keyBarLayout: List<String> = emptyList(),
    val bell: Bell = Bell.OFF,
    val keepAliveSecDefault: Int = 30,
    val tmuxDefault: Boolean = false,
    /** Ask before closing a live session (back from the terminal / swipe-close in Sessions). */
    val confirmOnExit: Boolean = true,
    /** Keep the screen on while a terminal with a connected session is visible (ui: FLAG_KEEP_SCREEN_ON). */
    val keepScreenOn: Boolean = true,
    /** 0.4 (P-9): biometric / device-credential app lock (UI gate only). */
    val appLock: Boolean = false,
    /** 0.4: lock again after this many seconds in the background: one of [LOCK_AFTER_CHOICES] (0 = immediately). */
    val lockAfterSec: Int = 60,
    /** 0.4: FLAG_SECURE ("Hide content in Recents"); default off (QA screenshots need it off). */
    val hideInRecents: Boolean = false,
) {
    companion object {
        const val FONT_MIN_SP = 8f
        const val FONT_MAX_SP = 32f
        /** Immediately / 1 min / 5 min / 15 min. */
        val LOCK_AFTER_CHOICES = listOf(0, 60, 300, 900)

        /** The allowed value nearest to [sec] (ties go to the shorter delay; negative = immediately). */
        fun snapLockAfter(sec: Int): Int = LOCK_AFTER_CHOICES.minByOrNull { Math.abs(it.toLong() - sec.toLong()) } ?: 60
    }

    fun normalized(): Settings = copy(
        terminalFontSizeSp = terminalFontSizeSp.coerceIn(FONT_MIN_SP, FONT_MAX_SP),
        keepAliveSecDefault = keepAliveSecDefault.coerceIn(0, 3600),
        lockAfterSec = if (lockAfterSec in LOCK_AFTER_CHOICES) lockAfterSec else snapLockAfter(lockAfterSec),
    )
}

/**
 * A saved command (0.4, P-6). [body] may hold `{{var}}` / `{{var:default}}` (core/power/SnippetTemplate) and several
 * lines. Never auto-run on insert: the picker's plain tap does Insert, or Run (insert + Enter) when [sendEnter].
 */
data class Snippet(
    val id: String,
    val name: String,
    /** ≤ [MAX_BODY_BYTES] UTF-8 bytes. */
    val body: String,
    /** Empty = every host. */
    val hostIds: List<String> = emptyList(),
    /** Default action of a plain tap in the picker: false = Insert, true = Run. */
    val sendEnter: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val lastUsedAt: Long? = null,
    val useCount: Int = 0,
) {
    companion object {
        const val MAX_BODY_BYTES = 16 * 1024
        const val MAX_NAME_CHARS = 80
    }

    val isGlobal: Boolean get() = hostIds.isEmpty()
    fun appliesTo(hostId: String?): Boolean = hostIds.isEmpty() || (hostId != null && hostId in hostIds)

    /** Problems the editor should show before saving; empty = valid. */
    fun validate(): List<SnippetProblem> {
        val out = ArrayList<SnippetProblem>()
        if (name.isBlank()) out.add(SnippetProblem.NAME_EMPTY)
        if (name.length > MAX_NAME_CHARS) out.add(SnippetProblem.NAME_TOO_LONG)
        if (body.isBlank()) out.add(SnippetProblem.BODY_EMPTY)
        if (body.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) out.add(SnippetProblem.BODY_TOO_LONG)
        return out
    }
}

enum class SnippetProblem(val en: String, val zhTW: String) {
    NAME_EMPTY("Give the snippet a name", "請為指令片段命名"),
    NAME_TOO_LONG("The name is too long (80 characters max)", "名稱太長（最多 80 個字元）"),
    BODY_EMPTY("Type the command", "請輸入指令"),
    BODY_TOO_LONG("The command is too long (16 KB max)", "指令太長（最多 16 KB）"),
}
