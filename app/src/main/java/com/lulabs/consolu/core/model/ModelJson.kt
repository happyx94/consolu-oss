package com.lulabs.consolu.core.model

/**
 * JSON codecs for the model, with a schema version per file. Layout of every file:
 *   {"schema": 1, "kind": "consolu.hosts", "items": [ ... ]}       (settings: "value": {...} instead of "items")
 * Rules: unknown fields are ignored (a newer build may add fields within the same schema); a file with a NEWER
 * schema than this build understands throws [NewerSchemaException] (the store then refuses to overwrite it);
 * a file with no "schema" key is schema 0 (pre-release drafts) and goes through [migrate]. Pure Kotlin.
 */
object ModelJson {
    const val SCHEMA = 1

    const val KIND_HOSTS = "consolu.hosts"
    const val KIND_KEYS = "consolu.keys"
    const val KIND_CF = "consolu.cf_identities"
    const val KIND_KNOWN_HOSTS = "consolu.known_hosts"
    const val KIND_SETTINGS = "consolu.settings"
    /** 0.4: snippets live in their own file (`snippets.json`). */
    const val KIND_SNIPPETS = "consolu.snippets"

    class NewerSchemaException(val kind: String, val found: Int) :
        Exception("$kind file has schema $found; this Consolu build understands up to $SCHEMA. Update the app.")

    class WrongKindException(val expected: String, val found: String?) : Exception("Expected a $expected file, found ${found ?: "no kind"}")

    // ---------------------------------------------------------------- documents

    fun encodeHosts(items: List<Host>): String = doc(KIND_HOSTS, items.map(::hostToJson))
    fun decodeHosts(text: String): List<Host> = items(text, KIND_HOSTS).map(::hostFromJson)

    fun encodeKeys(items: List<KeyEntry>): String = doc(KIND_KEYS, items.map(::keyToJson))
    fun decodeKeys(text: String): List<KeyEntry> = items(text, KIND_KEYS).map(::keyFromJson)

    fun encodeCfIdentities(items: List<CfIdentity>): String = doc(KIND_CF, items.map(::cfToJson))
    fun decodeCfIdentities(text: String): List<CfIdentity> = items(text, KIND_CF).map(::cfFromJson)

    fun encodeKnownHosts(items: List<KnownHost>): String = doc(KIND_KNOWN_HOSTS, items.map(::knownToJson))
    fun decodeKnownHosts(text: String): List<KnownHost> = items(text, KIND_KNOWN_HOSTS).map(::knownFromJson)

    fun encodeSnippets(items: List<Snippet>): String = doc(KIND_SNIPPETS, items.map(::snippetToJson))
    fun decodeSnippets(text: String): List<Snippet> = items(text, KIND_SNIPPETS).map(::snippetFromJson)

    fun encodeSettings(s: Settings): String = Json.write(
        linkedMapOf("schema" to SCHEMA, "kind" to KIND_SETTINGS, "value" to settingsToJson(s)), pretty = true
    ) + "\n"

    fun decodeSettings(text: String): Settings {
        val root = load(text, KIND_SETTINGS)
        return settingsFromJson(root.objOrNull("value") ?: JsonObj(emptyMap(), "value"))
    }

    /** Schema version of a document without decoding it (0 = none). */
    fun schemaOf(text: String): Int = JsonObj(Json.parseObject(text)).int("schema", 0)

    private fun doc(kind: String, items: List<Map<String, Any?>>): String =
        Json.write(linkedMapOf("schema" to SCHEMA, "kind" to kind, "items" to items), pretty = true) + "\n"

    private fun items(text: String, kind: String): List<JsonObj> = load(text, kind).objList("items")

    private fun load(text: String, kind: String): JsonObj {
        val raw = Json.parseObject(text)
        val schema = JsonObj(raw).int("schema", 0)
        if (schema > SCHEMA) throw NewerSchemaException(kind, schema)
        val migrated = if (schema < SCHEMA) migrate(kind, schema, raw) else raw
        val o = JsonObj(migrated)
        val k = o.strOrNull("kind")
        if (k != kind) throw WrongKindException(kind, k)
        return o
    }

    /**
     * Schema migrations, oldest first. 0 -> 1 (stub; 0 was the pre-release draft layout): adds "kind" when missing,
     * accepts a bare top-level array or a "hosts" array as the items, host "user" -> "username", "route": "direct"
     * string -> object, "auth": "ask" string -> object. Later versions add `if (v == 1) { ...; v = 2 }` steps.
     */
    fun migrate(kind: String, fromSchema: Int, doc: Map<String, Any?>): Map<String, Any?> {
        var v = fromSchema
        var d: MutableMap<String, Any?> = LinkedHashMap(doc)
        if (v == 0) {
            if (d["kind"] == null) d["kind"] = kind
            if (d["items"] == null) {
                val alt = d.remove("hosts") ?: d.remove("keys") ?: d.remove("identities") ?: d.remove("known_hosts")
                if (alt != null) d["items"] = alt
            }
            if (kind == KIND_HOSTS) {
                val list = d["items"] as? List<*>
                if (list != null) d["items"] = list.map { item ->
                    val m = (item as? Map<*, *>)?.entries?.associateTo(LinkedHashMap<String, Any?>()) { (k, value) -> k.toString() to value }
                        ?: return@map item
                    if (!m.containsKey("username") && m.containsKey("user")) m["username"] = m.remove("user")
                    (m["route"] as? String)?.let { m["route"] = linkedMapOf("type" to it) }
                    (m["auth"] as? String)?.let { m["auth"] = linkedMapOf("type" to it) }
                    m
                }
            }
            d["schema"] = 1
            v = 1
        }
        check(v == SCHEMA) { "migration chain ends at $v, expected $SCHEMA" }
        return d
    }

    /** For a top-level bare array (v0 drafts) callers can wrap it with this before decoding. */
    fun wrapLegacyArray(kind: String, text: String): String {
        val parsed = Json.parse(text)
        return if (parsed is List<*>) Json.write(linkedMapOf("kind" to kind, "items" to parsed)) else text
    }

    // ---------------------------------------------------------------- Host

    fun hostToJson(h: Host): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("id", h.id)
        put("name", h.name)
        put("hostname", h.hostname)
        put("port", h.port)
        put("username", h.username)
        h.group?.let { put("group", it) }
        if (h.tags.isNotEmpty()) put("tags", h.tags)
        h.color?.let { put("color", it.key) }
        if (h.pinned) put("pinned", true)
        put("route", routeToJson(h.route))
        put("auth", authToJson(h.auth))
        h.tmuxAutoAttach?.let { put("tmux_auto_attach", it) }
        h.keepAliveSec?.let { put("keepalive_sec", it) }
        h.lastConnectedAt?.let { put("last_connected_at", it) }
        if (h.notes.isNotEmpty()) put("notes", h.notes)
        put("created_at", h.createdAt)
        put("updated_at", h.updatedAt)
        if (h.forwards.isNotEmpty()) put("forwards", h.forwards.map(::forwardToJson))
    }

    fun hostFromJson(o: JsonObj): Host = Host(
        id = o.str("id"),
        name = o.str("name", ""),
        hostname = o.str("hostname"),
        port = o.int("port", 22),
        username = o.str("username", ""),
        group = o.strOrNull("group")?.ifBlank { null },
        tags = o.strList("tags"),
        color = HostColor.fromKey(o.strOrNull("color")),
        pinned = o.bool("pinned", false),
        route = o.objOrNull("route")?.let(::routeFromJson) ?: Route.Direct,
        auth = o.objOrNull("auth")?.let(::authFromJson) ?: HostAuth.AskEveryTime,
        tmuxAutoAttach = o.boolOrNull("tmux_auto_attach"),
        keepAliveSec = o.intOrNull("keepalive_sec"),
        lastConnectedAt = o.longOrNull("last_connected_at"),
        notes = o.str("notes", ""),
        createdAt = o.longOrNull("created_at") ?: 0L,
        updatedAt = o.longOrNull("updated_at") ?: 0L,
        // 0.4: missing = none (0.3 files); a forward of an unknown kind (a newer build's) is skipped, never fatal.
        forwards = o.objList("forwards").mapNotNull(::forwardFromJson),
    )

    fun forwardToJson(f: ForwardSpec): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("id", f.id)
        put("kind", f.kind.key)
        put("bind_port", f.bindPort)
        if (f.kind == ForwardKind.LOCAL) {
            put("dest_host", f.destHost)
            put("dest_port", f.destPort)
        }
        if (f.label.isNotEmpty()) put("label", f.label)
        if (f.autoStart) put("auto_start", true)
    }

    /** null = a kind this build doesn't know (skipped). */
    fun forwardFromJson(o: JsonObj): ForwardSpec? {
        val kind = ForwardKind.fromKey(o.strOrNull("kind")) ?: return null
        return ForwardSpec(
            id = o.str("id"), kind = kind, bindPort = o.int("bind_port"),
            destHost = o.str("dest_host", ""), destPort = o.int("dest_port", 0),
            label = o.str("label", ""), autoStart = o.bool("auto_start", false),
        )
    }

    fun routeToJson(r: Route): Map<String, Any?> = when (r) {
        is Route.Direct -> linkedMapOf("type" to "direct")
        is Route.CloudflareAccess -> linkedMapOf(
            "type" to "cloudflare_access",
            "access_hostname" to r.accessHostname,
            "auth" to when (val a = r.auth) {
                is AccessAuth.BrowserSignIn -> linkedMapOf<String, Any?>("type" to "browser")
                is AccessAuth.ServiceToken -> linkedMapOf<String, Any?>("type" to "service_token", "token_ref" to a.tokenRef)
            },
        )
        is Route.Jump -> linkedMapOf("type" to "jump", "via" to r.via)
    }

    fun routeFromJson(o: JsonObj): Route = when (val t = o.str("type")) {
        "direct" -> Route.Direct
        "jump" -> Route.Jump(o.strList("via"))
        "cloudflare_access" -> {
            val a = o.objOrNull("auth")
            val auth = when (val at = a?.str("type") ?: "browser") {
                "browser" -> AccessAuth.BrowserSignIn
                "service_token" -> AccessAuth.ServiceToken(a!!.str("token_ref"))
                else -> throw JsonObj.SchemaException("route.auth.type: unknown \"$at\"")
            }
            Route.CloudflareAccess(o.str("access_hostname"), auth)
        }
        else -> throw JsonObj.SchemaException("route.type: unknown \"$t\"")
    }

    fun authToJson(a: HostAuth): Map<String, Any?> = when (a) {
        is HostAuth.Key -> linkedMapOf("type" to "key", "key_id" to a.keyId)
        is HostAuth.Password -> linkedMapOf("type" to "password", "secret_ref" to a.secretRef)
        is HostAuth.AskEveryTime -> linkedMapOf("type" to "ask")
    }

    fun authFromJson(o: JsonObj): HostAuth = when (val t = o.str("type")) {
        "key" -> HostAuth.Key(o.str("key_id"))
        "password" -> HostAuth.Password(o.str("secret_ref"))
        "ask" -> HostAuth.AskEveryTime
        else -> throw JsonObj.SchemaException("auth.type: unknown \"$t\"")
    }

    // ---------------------------------------------------------------- KeyEntry

    fun keyToJson(k: KeyEntry): Map<String, Any?> = linkedMapOf(
        "id" to k.id, "name" to k.name, "type" to k.type.sshName, "bits" to k.bits,
        "public_key" to k.publicKeyOpenSsh, "fingerprint" to k.fingerprint, "created_at" to k.createdAt,
        "has_passphrase" to k.hasPassphrase, "vault_ref" to k.vaultRef, "origin" to k.origin,
    )

    fun keyFromJson(o: JsonObj): KeyEntry {
        val t = o.str("type")
        return KeyEntry(
            id = o.str("id"), name = o.str("name", ""),
            type = KeyType.fromSshName(t) ?: throw JsonObj.SchemaException("type: unknown key type \"$t\""),
            bits = o.int("bits", 0), publicKeyOpenSsh = o.str("public_key"), fingerprint = o.str("fingerprint"),
            createdAt = o.longOrNull("created_at") ?: 0L, hasPassphrase = o.bool("has_passphrase", false),
            vaultRef = o.str("vault_ref"), origin = o.str("origin", "generated"),
        )
    }

    // ---------------------------------------------------------------- CfIdentity

    fun cfToJson(c: CfIdentity): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("id", c.id)
        put("access_hostname", c.accessHostname)
        put("kind", c.kind.key)
        if (c.label.isNotEmpty()) put("label", c.label)
        c.email?.let { put("email", it) }
        c.clientIdHint?.let { put("client_id_hint", it) }
        c.expiresAt?.let { put("expires_at", it) }
        put("vault_ref", c.vaultRef)
        put("created_at", c.createdAt)
        put("updated_at", c.updatedAt)
    }

    fun cfFromJson(o: JsonObj): CfIdentity {
        val k = o.str("kind")
        return CfIdentity(
            id = o.str("id"), accessHostname = o.str("access_hostname"),
            kind = CfIdentityKind.fromKey(k) ?: throw JsonObj.SchemaException("kind: unknown \"$k\""),
            label = o.str("label", ""), email = o.strOrNull("email"), clientIdHint = o.strOrNull("client_id_hint"),
            expiresAt = o.longOrNull("expires_at"), vaultRef = o.str("vault_ref"),
            createdAt = o.longOrNull("created_at") ?: 0L, updatedAt = o.longOrNull("updated_at") ?: 0L,
        )
    }

    // ---------------------------------------------------------------- KnownHost

    fun knownToJson(k: KnownHost): Map<String, Any?> = linkedMapOf(
        "id" to k.id, "key_type" to k.keyType, "fingerprint" to k.fingerprint, "public_key_b64" to k.publicKeyBase64,
        "first_seen" to k.firstSeen, "last_seen" to k.lastSeen, "label" to k.label,
    )

    fun knownFromJson(o: JsonObj): KnownHost {
        val first = o.long("first_seen")
        return KnownHost(
            id = o.str("id"), keyType = o.str("key_type"), fingerprint = o.str("fingerprint"),
            publicKeyBase64 = o.str("public_key_b64"), firstSeen = first, lastSeen = o.longOrNull("last_seen") ?: first,
            label = o.str("label", ""),
        )
    }

    // ---------------------------------------------------------------- Settings

    fun settingsToJson(s: Settings): Map<String, Any?> = linkedMapOf(
        "theme" to s.theme.key,
        "terminal_font_size_sp" to s.terminalFontSizeSp.toDouble(),
        "key_bar_layout" to s.keyBarLayout,
        "bell" to s.bell.key,
        "keepalive_sec_default" to s.keepAliveSecDefault,
        "tmux_default" to s.tmuxDefault,
        "confirm_on_exit" to s.confirmOnExit,
        "keep_screen_on" to s.keepScreenOn,
        "app_lock" to s.appLock,
        "lock_after_sec" to s.lockAfterSec,
        "hide_in_recents" to s.hideInRecents,
    )

    fun settingsFromJson(o: JsonObj): Settings {
        val d = Settings()
        return Settings(
            theme = Theme.fromKey(o.strOrNull("theme")),
            terminalFontSizeSp = o.double("terminal_font_size_sp", d.terminalFontSizeSp.toDouble()).toFloat(),
            keyBarLayout = o.strList("key_bar_layout"),
            bell = Bell.fromKey(o.strOrNull("bell")),
            keepAliveSecDefault = o.int("keepalive_sec_default", d.keepAliveSecDefault),
            tmuxDefault = o.bool("tmux_default", d.tmuxDefault),
            confirmOnExit = o.bool("confirm_on_exit", d.confirmOnExit),
            keepScreenOn = o.bool("keep_screen_on", d.keepScreenOn),
            appLock = o.bool("app_lock", d.appLock),
            lockAfterSec = o.int("lock_after_sec", d.lockAfterSec),
            hideInRecents = o.bool("hide_in_recents", d.hideInRecents),
        ).normalized()
    }

    // ---------------------------------------------------------------- Snippet (0.4)

    fun snippetToJson(s: Snippet): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        put("id", s.id)
        put("name", s.name)
        put("body", s.body)
        if (s.hostIds.isNotEmpty()) put("host_ids", s.hostIds)
        if (s.sendEnter) put("send_enter", true)
        put("created_at", s.createdAt)
        put("updated_at", s.updatedAt)
        s.lastUsedAt?.let { put("last_used_at", it) }
        if (s.useCount != 0) put("use_count", s.useCount)
    }

    fun snippetFromJson(o: JsonObj): Snippet = Snippet(
        id = o.str("id"), name = o.str("name", ""), body = o.str("body", ""),
        hostIds = o.strList("host_ids"), sendEnter = o.bool("send_enter", false),
        createdAt = o.longOrNull("created_at") ?: 0L, updatedAt = o.longOrNull("updated_at") ?: 0L,
        lastUsedAt = o.longOrNull("last_used_at"), useCount = (o.intOrNull("use_count") ?: 0).coerceAtLeast(0),
    )
}
