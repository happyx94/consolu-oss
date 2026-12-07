package com.lulabs.consolu.ui.common

import android.content.Context
import com.lulabs.consolu.R
import com.lulabs.consolu.core.model.AccessAuth
import com.lulabs.consolu.core.model.Host
import com.lulabs.consolu.core.model.HostAuth
import com.lulabs.consolu.core.model.KeyEntry
import com.lulabs.consolu.core.model.KeyType
import com.lulabs.consolu.core.model.ParseError
import com.lulabs.consolu.core.model.Route
import com.lulabs.consolu.core.net.PrivateNetHint
import com.lulabs.consolu.service.ConnectFailure
import com.lulabs.consolu.service.Connectivity
import com.lulabs.consolu.service.ErrorCard
import com.lulabs.consolu.service.ErrorCards
import com.lulabs.consolu.service.ErrorDetail
import com.lulabs.consolu.service.ErrorReport
import com.lulabs.consolu.service.FailureCause
import com.lulabs.consolu.service.HopInfo
import com.lulabs.consolu.service.SessionInfo
import com.lulabs.consolu.service.SessionState
import com.lulabs.consolu.ui.connect.HopText
import com.lulabs.consolu.ui.settings.AppLocaleRule
import com.lulabs.consolu.ui.settings.AppText
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Formatting shared by every ui screen (lane ui). */
object Fmt {
    /**
     * Whether texts that come as an en + zhTW pair from code (parse errors, import warnings, snippet checks, Files dates)
     * use the 繁體 one. 1.2.12 fix68 (C45-B): asks the `fx67_text_lang` marker (values "en", values-zh-rTW "zh-TW"), so the
     * system's own resource matching decides, exactly as for every R.string on the same screen. It used to test
     * `locales[0].language == "zh"`, which a zh-CN / zh-Hans phone passes although the app UI is English there (the APK
     * has no zh-CN resources), so those pairs came out in 繁體 inside an English screen.
     *  - A screen / view context: its own resources (the same ones its R.strings resolve through, in-app choice included).
     *  - The application context: [AppText] (on API 31–32 the application context never carries the in-app choice).
     */
    fun isZh(ctx: Context): Boolean = AppLocaleRule.pairUsesZhTw(textLangMarker(ctx))

    /** The `fx67_text_lang` marker as [ctx]'s text resolves right now ("en" or "zh-TW"); never shown. */
    fun textLangMarker(ctx: Context): String? = try {
        if (ctx is android.app.Application || ctx.applicationContext === ctx) AppText.get(ctx, R.string.fx67_text_lang)
        else ctx.getString(R.string.fx67_text_lang)
    } catch (_: RuntimeException) { null }

    /** Compact "now / 12m / 2h / 1d / 3w" for host cards; null = never used. */
    fun ago(ctx: Context, atMs: Long?, now: Long = System.currentTimeMillis()): String? {
        if (atMs == null || atMs <= 0) return null
        val m = ((now - atMs) / 60_000L).coerceAtLeast(0)
        return when {
            m < 1 -> ctx.getString(R.string.cl_ago_now)
            m < 60 -> ctx.getString(R.string.cl_ago_min, m.toInt())
            m < 60 * 24 -> ctx.getString(R.string.cl_ago_hour, (m / 60).toInt())
            m < 60 * 24 * 14 -> ctx.getString(R.string.cl_ago_day, (m / (60 * 24)).toInt())
            else -> ctx.getString(R.string.cl_ago_week, (m / (60 * 24 * 7)).toInt())
        }
    }

    fun agoA11y(ctx: Context, atMs: Long?, now: Long = System.currentTimeMillis()): String? {
        if (atMs == null || atMs <= 0) return null
        val m = ((now - atMs) / 60_000L).coerceAtLeast(0)
        return when {
            m < 1 -> ctx.getString(R.string.cl_ago_now_a11y)
            m < 60 -> plural(ctx, R.plurals.cl_ago_min_a11y, m.toInt(), m.toInt())
            m < 60 * 24 -> (m / 60).toInt().let { plural(ctx, R.plurals.cl_ago_hour_a11y, it, it) }
            else -> (m / (60 * 24)).toInt().let { plural(ctx, R.plurals.cl_ago_day_a11y, it, it) }
        }
    }

    // ---------------------------------------------------------------- 1.0 (kit10, review-ux-0.5 N3): full-word twins
    // TalkBack reads "13 d ago" / "2 wk ago" letter by letter or as "d", "wk". These twins say the same time in full words
    // ("13 days ago", 「13 天前」) for a contentDescription; the visible compact text stays as it is.

    /** "13 days" / 「13 天」 — [n] [unit] in full words (FUTURE → "in the future"). */
    fun unitWords(ctx: Context, unit: KitRules.RelUnit, n: Int): String {
        return when (unit) {
            KitRules.RelUnit.SECOND -> plural(ctx, R.plurals.p10k_unit_s, n, n)
            KitRules.RelUnit.MINUTE -> plural(ctx, R.plurals.p10k_unit_min, n, n)
            KitRules.RelUnit.HOUR -> plural(ctx, R.plurals.p10k_unit_h, n, n)
            KitRules.RelUnit.DAY -> plural(ctx, R.plurals.p10k_unit_d, n, n)
            KitRules.RelUnit.WEEK -> plural(ctx, R.plurals.p10k_unit_wk, n, n)
            KitRules.RelUnit.MONTH -> plural(ctx, R.plurals.p10k_unit_mo, n, n)
            KitRules.RelUnit.YEAR -> plural(ctx, R.plurals.p10k_unit_y, n, n)
            KitRules.RelUnit.FUTURE -> ctx.getString(R.string.p10k_rel_future)
        }
    }

    /**
     * "13 days ago" / 「13 天前」; with a second part, "1 year, 2 months ago" / 「1 年 2 個月前」 (git's "1 year, 2 months ago").
     * FUTURE → "in the future" / 「未來」. For a time already split into units (Git's GitRelTime: map its unit with
     * `KitRules.RelUnit.valueOf(u.name)`).
     */
    fun relWords(ctx: Context, amount: Int, unit: KitRules.RelUnit, amount2: Int = 0, unit2: KitRules.RelUnit? = null): String {
        if (unit == KitRules.RelUnit.FUTURE) return ctx.getString(R.string.p10k_rel_future)
        val first = unitWords(ctx, unit, amount)
        val both = if (unit2 != null && unit2 != KitRules.RelUnit.FUTURE && amount2 > 0)
            ctx.getString(R.string.p10k_rel_two, first, unitWords(ctx, unit2, amount2)) else first
        return ctx.getString(R.string.p10k_rel_ago, both)
    }

    /** Full-word twin of [ago] for TalkBack: "just now" / "13 days ago" / 「13 天前」 (same buckets as [ago]); null = never. */
    fun agoWords(ctx: Context, atMs: Long?, now: Long = System.currentTimeMillis()): String? {
        if (atMs == null || atMs <= 0) return null
        val b = KitRules.agoBucket(now - atMs) ?: return ctx.getString(R.string.p10k_rel_now)
        return relWords(ctx, b.amount, b.unit)
    }

    /** Full-word twin of [span] for TalkBack: "23 hours" / "40 minutes" / 「2 天」 (same buckets as [span]). */
    fun spanWords(ctx: Context, ms: Long): String {
        val b = KitRules.spanBucket(ms)
        return unitWords(ctx, b.unit, b.amount)
    }

    /** "23 h", "40 min", "2 d" for a remaining / elapsed span. */
    fun span(ctx: Context, ms: Long): String {
        val m = (ms / 60_000L).coerceAtLeast(0)
        return when {
            m < 1 -> ctx.getString(R.string.cl_dur_s, (ms / 1000).coerceAtLeast(0).toInt())
            m < 60 -> ctx.getString(R.string.cl_dur_min, m.toInt())
            m < 48 * 60 -> ctx.getString(R.string.cl_dur_h, (m / 60).toInt().coerceAtLeast(1))
            else -> ctx.getString(R.string.cl_dur_d, (m / (60 * 24)).toInt())
        }
    }

    /** Elapsed time for "Connected for": like [span] but keeps the minutes between 1 h and 2 d ("1 h 21 min", RC9 obs NIT). */
    fun elapsed(ctx: Context, ms: Long): String {
        val m = (ms / 60_000L).coerceAtLeast(0)
        if (m < 60 || m >= 48 * 60 || m % 60 == 0L) return span(ctx, ms)
        return ctx.getString(R.string.cl_dur_h_min, (m / 60).toInt(), (m % 60).toInt())
    }

    /** "2.6 KB" (framework formatter, locale-aware). */
    fun size(ctx: Context, bytes: Long): String = android.text.format.Formatter.formatShortFileSize(ctx, bytes)

    /** "412 ms" / "1.2 s" for step timings. */
    fun ms(ctx: Context, ms: Long): String =
        if (ms < 1000) ctx.getString(R.string.cl_ms, ms.toInt()) else ctx.getString(R.string.cl_secs, ms / 1000.0)

    /** "Nov 20, 2026" / 「2026年11月20日」 in the language the screen's text uses (1.2.13 fix69: was locales[0]). */
    fun date(ctx: Context, ms: Long): String =
        DateFormat.getDateInstance(DateFormat.MEDIUM, textLocale(ctx)).format(Date(ms))

    // ---------------------------------------------------------------- 1.2.13 fix69 (C46-B, rev-vc59 SHOULD-1)
    // Dates, times and relative times follow the in-app text language (the fx67_text_lang marker), not the phone's first
    // locale / Locale.getDefault() / the system resources: a zh-CN phone with the English UI showed 「2026年11月20日」,
    // 「5分钟前」 and 「下午3:05」 inside English screens.

    /** The Locale dates and times are written in: [AppLocaleRule.dateLocaleTag] of the marker and locales[0]. */
    fun textLocale(ctx: Context): Locale {
        val first = try { ctx.resources.configuration.locales[0]?.toLanguageTag() } catch (_: RuntimeException) { null }
        return Locale.forLanguageTag(AppLocaleRule.dateLocaleTag(textLangMarker(ctx), first))
    }

    /** [ctx] when its first locale already is [textLocale]; else the shared language twin ([langTwin]: same strings, the
     *  matching plural rules: an English plural must not take the zh-CN "other"-only rule → "1 minutes ago"); [ctx] itself
     *  when no twin can be made. 1.2.15 fix71 (rev-vc61 NIT-3): the same decision and the same cached twin as [pluralRes]
     *  (it used to build an uncached Activity-configuration copy on every call).
     *  1.2.15 (C48-B2, rev-vc62 NIT-7): the result may be an application-context copy (no Activity theme, font scale or
     *  window): use it for strings and plurals only, never to inflate views, style or measure. */
    fun textContext(ctx: Context): Context {
        val loc = textLocale(ctx)
        val first = try { ctx.resources.configuration.locales[0]?.toLanguageTag() } catch (_: RuntimeException) { null }
        if (!AppLocaleRule.pluralNeedsWrap(first, loc.toLanguageTag())) return ctx
        return langTwin(ctx, loc) ?: ctx
    }

    // ---------------------------------------------------------------- 1.2.14 fix70 (C47-B, rev-vc60 SHOULD-1)
    // Every quantity string in the app goes through [plural] (tools/fix70_test.sh audits that no other
    // getQuantityString call is left). Android picks "one" / "other" from the configuration's first locale, so on a
    // zh-CN-only phone (English UI) English plurals took the zh "other"-only rule: "1 hosts", "1 minutes ago".

    /** Resources whose plural rule matches the text language: [ctx]'s own when its first locale already is [textLocale]
     *  (the common case, nothing allocated), else a cached application-context twin with only the locale overridden
     *  (same strings: the marker that chose [textLocale] came from the same resource match). */
    fun pluralRes(ctx: Context): android.content.res.Resources {
        val res = ctx.resources
        val loc = textLocale(ctx)
        val first = try { res.configuration.locales[0]?.toLanguageTag() } catch (_: RuntimeException) { null }
        if (!AppLocaleRule.pluralNeedsWrap(first, loc.toLanguageTag())) return res
        return langTwin(ctx, loc)?.resources ?: res
    }

    // 1.2.15 fix71 (C48-B, rev-vc61 NIT-3 + NIT-4): ONE language twin for [textContext] and [pluralRes], cached per tag in a
    // [TwinCache] (≤ 4 made + ≤ 4 failed tags, one lock). A failing createConfigurationContext is remembered (no retry on
    // every plural call). Built only from the application context: with none (never for an attached Activity / Service)
    // → null, and the caller keeps the screen's own Resources — an Activity-derived context is never cached.
    private val langTwins = TwinCache<Context>(4)

    private fun langTwin(ctx: Context, loc: Locale): Context? {
        val app = ctx.applicationContext ?: return null
        return langTwins.get(loc.toLanguageTag()) {
            val c = android.content.res.Configuration() // undefined fields = keep the app's own (only the locale changes)
            c.setLocale(loc)
            app.createConfigurationContext(c)
        }
    }

    /** The app's only quantity-string lookup: getQuantityString on [pluralRes] ("1 host" / "5 hosts" / 「5 部主機」). */
    fun plural(ctx: Context, id: Int, n: Int, vararg args: Any?): String = pluralRes(ctx).getQuantityString(id, n, *args)

    /** Date + time ("Nov 20, 2026, 3:05 PM"), DateFormat styles. */
    fun dateTime(ctx: Context, ms: Long, dateStyle: Int = DateFormat.MEDIUM, timeStyle: Int = DateFormat.SHORT): String =
        DateFormat.getDateTimeInstance(dateStyle, timeStyle, textLocale(ctx)).format(Date(ms))

    private fun skeleton(ctx: Context, skel: String, ms: Long): String {
        val loc = textLocale(ctx)
        val h = if (android.text.format.DateFormat.is24HourFormat(ctx)) skel.replace("h", "H") else skel
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, h)
        return java.text.SimpleDateFormat(pattern, loc).format(Date(ms))
    }

    /** Clock time ("3:05 PM" / 「下午3:05」; 24-hour when the phone is set so), in the text language. */
    fun time(ctx: Context, ms: Long): String = skeleton(ctx, "hm", ms)

    /** The editor's draft stamp: the time today, else "Nov 3, 3:05 PM"; a draft from another year also names the year
     *  ("Nov 3, 2025, 3:05 PM"; 1.2.14 rev-vc60 NIT-2, as DateUtils.formatDateTime did). Was DateUtils: Locale.getDefault. */
    fun dayTime(ctx: Context, ms: Long, now: Long = System.currentTimeMillis()): String {
        val a = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val b = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val sameYear = a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)
        val today = sameYear && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        return skeleton(ctx, AppLocaleRule.dayTimeSkeleton(today, sameYear), ms)
    }

    /**
     * "Just now" / "5 minutes ago" / 「5 分鐘前」 / "Nov 3" from the app's own EN + zh-TW strings (nav_just_now, p10k_unit_*,
     * p10k_rel_ago), DateUtils-like buckets per [AppLocaleRule.relTime] (24-hour days, not calendar days); replaces
     * DateUtils.getRelativeTimeSpanString (system resources). Beyond 7 days: the short date ("Nov 3"; with the year only
     * when it isn't this year — DateUtils' 3-argument form always showed it).
     */
    fun relative(ctx: Context, atMs: Long, now: Long = System.currentTimeMillis()): String {
        val r = AppLocaleRule.relTime(atMs, now)
        val tc = textContext(ctx)
        return when (r.kind) {
            AppLocaleRule.RelKind.JUST_NOW -> ctx.getString(R.string.nav_just_now)
            AppLocaleRule.RelKind.MINUTES -> relWords(tc, r.amount, KitRules.RelUnit.MINUTE)
            AppLocaleRule.RelKind.HOURS -> relWords(tc, r.amount, KitRules.RelUnit.HOUR)
            AppLocaleRule.RelKind.DAYS -> relWords(tc, r.amount, KitRules.RelUnit.DAY)
            AppLocaleRule.RelKind.DATE -> {
                val y = java.util.Calendar.getInstance()
                val ay = y.apply { timeInMillis = atMs }.get(java.util.Calendar.YEAR)
                val ny = java.util.Calendar.getInstance().apply { timeInMillis = now }.get(java.util.Calendar.YEAR)
                val loc = textLocale(ctx)
                val pattern = android.text.format.DateFormat.getBestDateTimePattern(loc, if (ay == ny) "MMMd" else "yMMMd")
                java.text.SimpleDateFormat(pattern, loc).format(Date(atMs))
            }
        }
    }

    fun routeLabel(ctx: Context, r: Route, short: Boolean = false): String = when (r) {
        is Route.Direct -> ctx.getString(R.string.cl_route_direct)
        is Route.CloudflareAccess -> ctx.getString(if (short) R.string.cl_route_cf_short else R.string.cl_route_cf)
        // 0.4 (data04 REQUEST → ui04-sec): ProxyJump chain, POWER_CONTRACT §2 Route.Jump.
        is Route.Jump -> ctx.getString(if (short) R.string.p4s_route_jump_short else R.string.p4s_route_jump)
    }

    fun keyTypeLabel(t: KeyType): String = when (t) {
        KeyType.ED25519 -> "ed25519"
        KeyType.ECDSA_P256 -> "ecdsa-p256"
        KeyType.ECDSA_P384 -> "ecdsa-p384"
        KeyType.ECDSA_P521 -> "ecdsa-p521"
        KeyType.RSA -> "rsa"
    }

    /** "ssh-ed25519" → "ED25519" (mock: "New host key · ED25519"). */
    fun hostKeyTypeLabel(sshName: String?): String = when {
        sshName == null -> ""
        sshName.contains("ed25519") -> "ED25519"
        sshName.contains("nistp256") -> "ECDSA P-256"
        sshName.contains("nistp384") -> "ECDSA P-384"
        sshName.contains("nistp521") -> "ECDSA P-521"
        sshName.contains("rsa") -> "RSA"
        else -> sshName.uppercase(Locale.ROOT)
    }

    /** Auth summary for the editor / host info. */
    fun authLabel(ctx: Context, h: Host, key: KeyEntry?): String = when (val a = h.auth) {
        is HostAuth.Key -> if (key != null) ctx.getString(R.string.cl_auth_key_chip, key.name, keyTypeLabel(key.type))
            else ctx.getString(R.string.cl_auth_choose_key)
        is HostAuth.Password -> ctx.getString(R.string.cl_auth_password_saved)
        is HostAuth.AskEveryTime -> ctx.getString(R.string.cl_auth_ask)
    }

    /** Host card second line: `user@host[:port]` (mock: mono 12.5 muted). */
    fun address(h: Host): String = h.address

    fun accessHost(h: Host): String? = (h.route as? Route.CloudflareAccess)?.accessHostname
    fun usesServiceToken(h: Host): Boolean = ((h.route as? Route.CloudflareAccess)?.auth is AccessAuth.ServiceToken)

    fun parseError(ctx: Context, e: ParseError): String = e.message(isZh(ctx))

    fun stateLabel(ctx: Context, s: SessionInfo): String = ctx.getString(when (s.state) {
        SessionState.CONNECTING -> R.string.cl_state_connecting
        // 1.0 fix44 (review-ux-vc42 UX42-2): an ended shell whose connection a lease keeps says so here too (Hosts strip /
        // row, key detail) — the same words as the Workspace and the Sessions card (EndedShell); was "Connected" either way.
        SessionState.CONNECTED -> if (s.shellEnded) R.string.cl_ws_ended else R.string.cl_state_connected
        SessionState.RECONNECTING -> R.string.cl_state_reconnecting
        SessionState.DISCONNECTED -> if (s.tmux) R.string.cl_state_detached else R.string.cl_state_closed
        SessionState.FAILED -> R.string.cl_state_failed
    })

    /** Human error card text for a failure (net's / app-core's taxonomy). */
    class ErrorText(val title: String, val body: String, val action: ErrorAction)
    enum class ErrorAction { RETRY, EDIT, SIGN_IN, NONE }

    /**
     * Test-route row wording (lane ui-wire): net's / core.cf's error [code] → the error card's own title + body, one
     * level finer than [error] (refused vs unreachable, token rejected vs sign-in needed, 530 tunnel vs 502 origin).
     * Unknown codes fall back to [error] with [cause].
     */
    fun routeError(ctx: Context, code: String?, cause: FailureCause?, h: Host): ErrorText =
        withNetHint(ctx, routeErrorBase(ctx, code, cause, h), h, cause, code)

    private fun routeErrorBase(ctx: Context, code: String?, cause: FailureCause?, h: Host): ErrorText {
        val access = accessHost(h)
        val target = access ?: h.hostname
        fun t(tId: Int, bId: Int, a: ErrorAction, tArg: Any? = null, bArg: Any? = null) = ErrorText(
            if (tArg != null) ctx.getString(tId, tArg) else ctx.getString(tId),
            if (bArg != null) ctx.getString(bId, bArg) else ctx.getString(bId), a)
        // rc3-fix: lookup failure (offline vs "doesn't exist yet"), refused, 404 route missing, 530 tunnel vs 502 origin.
        ErrorCards.pick(cause, code, access != null) { Connectivity.isOnline(ctx) }?.let { return cardText(ctx, it, h, testRow = true) }
        return when (code) {
            "unreachable" -> t(R.string.cl_err_unreach_t, R.string.cl_err_unreach_b, ErrorAction.RETRY, target)
            "proxy" -> t(R.string.cl_err_unreach_t, R.string.fx60_test_proxy_b, ErrorAction.RETRY, target) // 1.2.6 fix59; 1.2.7 fix60 (rev-vc53b NIT-C): Test again on a test row
            "timeout" -> t(R.string.cl_err_timeout_t, R.string.cl_err_timeout_b, ErrorAction.RETRY, target)
            // 1.2.6 fix59: "tls" is ErrorCards.pick's TLS_UNTRUSTED (above); a handshake rejected is the cf_none row below.
            "access_token_rejected" -> t(R.string.cl_err_cf_token_t, R.string.cl_err_cf_token_b, ErrorAction.EDIT)
            "access_login_required", "access_expired" -> t(R.string.cl_err_cf_login_t, R.string.cl_err_cf_login_b, ErrorAction.SIGN_IN, null, target)
            "access_denied" -> t(R.string.cl_err_cf_denied_t, R.string.cl_err_cf_denied_b, ErrorAction.SIGN_IN)
            "ws_rejected", "access_not_found", "access_unexpected", ConnectFailure.NET_TLS_REJECTED -> t(R.string.cl_err_cf_none_t, R.string.cl_err_cf_none_b, ErrorAction.EDIT, null, target)
            // fix7-flow (RC5-06): "not_ssh" / "no_common_algorithm" / "protocol" … are ErrorCards.pick's cards (above).
            "host_key_mismatch" -> t(R.string.cl_hk_changed_title, R.string.cl_hk_changed_body, ErrorAction.NONE, null, h.displayName)
            "lost" -> t(R.string.cl_err_dropped_t, R.string.cl_err_dropped_b, ErrorAction.RETRY, null, h.displayName)
            else -> errorPlain(ctx, cause, h, code?.takeIf { it.startsWith("jump_") }, null)
        }
    }

    /**
     * The specific cards (rc3-fix; picked by [ErrorCards.pick]). [testRow] = a Test-route row ("then test again", no
     * auto-retry promise) rather than a connect card.
     */
    private fun cardText(ctx: Context, card: ErrorCard, h: Host, testRow: Boolean): ErrorText {
        val access = accessHost(h)
        val target = access ?: h.hostname
        return when (card) {
            ErrorCard.OFFLINE -> ErrorText(ctx.getString(R.string.cl_err_offline_t),
                ctx.getString(if (testRow) R.string.cl_test_offline_b else R.string.cl_err_offline_b), ErrorAction.RETRY)
            ErrorCard.ADDRESS_MISSING_ACCESS -> ErrorText(ctx.getString(R.string.cl_err_dns_missing_t),
                ctx.getString(if (testRow) R.string.cl_test_dns_missing_cf_b else R.string.cl_err_dns_missing_cf_b, target), ErrorAction.RETRY)
            ErrorCard.ADDRESS_MISSING_DIRECT -> ErrorText(ctx.getString(R.string.cl_err_dns_missing_t),
                ctx.getString(R.string.cl_err_dns_missing_b, target), ErrorAction.EDIT)
            ErrorCard.REFUSED -> ErrorText(ctx.getString(R.string.cl_err_refused_t),
                ctx.getString(R.string.cl_err_refused_b, if (access != null) 443 else h.port), ErrorAction.EDIT)
            ErrorCard.ACCESS_ROUTE_MISSING -> ErrorText(ctx.getString(R.string.cl_err_cf_route_t),
                ctx.getString(if (testRow) R.string.cl_test_cf_route_b else R.string.cl_err_cf_route_b, target), ErrorAction.RETRY)
            ErrorCard.ACCESS_TUNNEL_DOWN -> ErrorText(ctx.getString(R.string.cl_err_cf_tunnel_t),
                ctx.getString(if (testRow) R.string.cl_test_cf_tunnel_down else R.string.cl_err_cf_tunnel_b), ErrorAction.RETRY)
            ErrorCard.ACCESS_ORIGIN_DOWN -> ErrorText(ctx.getString(R.string.cl_err_cf_ws_t), ctx.getString(R.string.cl_err_cf_ws_b), ErrorAction.RETRY)
            // fix7-flow (RC5-06): a wrong port is not a cipher problem. Direct: the port that answered; Access: the service
            // the hostname's tunnel points at. Edit host is the way forward.
            ErrorCard.NOT_SSH -> ErrorText(ctx.getString(R.string.cl_err_ssh_t),
                if (access != null) ctx.getString(R.string.cl_err_ssh_cf_b, access) else ctx.getString(R.string.cl_err_ssh_b, h.port),
                ErrorAction.EDIT)
            // The only way to the cipher card ("No shared encryption").
            ErrorCard.NO_COMMON_ALGORITHM -> ErrorText(ctx.getString(R.string.cl_err_algo_t), ctx.getString(R.string.cl_err_algo_b), ErrorAction.NONE)
            ErrorCard.UNEXPECTED_REPLY -> unexpectedReply(ctx, testRow)
            // ux04fix (diag-e16 NIT): a refused channel is not a port / route problem — the same plain words as Files.
            // 1.0 (home10-R1, applied by kit10): on a CONNECT card there are no "more channels" yet — say the server refused
            // the terminal after sign-in (+ the usual MaxSessions cause); Test-route rows keep the Files wording.
            ErrorCard.CHANNEL_REFUSED -> ErrorText(ctx.getString(R.string.cl_err_channel_refused_t),
                ctx.getString(if (testRow) R.string.cn_err_channel_refused else R.string.p10h_err_channel_refused_connect_b),
                ErrorAction.RETRY)
            // 1.2 fix52 (sec-vc47 MUST-1): refused before anything was sent (an IDN deviation character, or not a host name).
            ErrorCard.HOST_NAME_UNSAFE -> ErrorText(ctx.getString(R.string.fx55_err_host_unsafe_t),
                ctx.getString(R.string.fx55_err_host_unsafe_b, target), ErrorAction.EDIT)
            // 1.2.6 fix59: TLS by its code. A certificate verdict: the cert card (no retry, nothing to edit that would help);
            // a handshake that broke off (seen after an auto-reconnect): a network card with Try again — never "Not a
            // Cloudflare Access host — Edit host", which the cause (ACCESS_BAD_ORIGIN) alone used to give.
            ErrorCard.TLS_UNTRUSTED -> ErrorText(ctx.getString(R.string.cl_err_tls_t), ctx.getString(R.string.cl_err_tls_b), ErrorAction.NONE)
            ErrorCard.TLS_INTERRUPTED -> ErrorText(ctx.getString(R.string.fx59_err_tls_drop_t),
                ctx.getString(if (testRow) R.string.fx59_test_tls_drop_b else R.string.fx59_err_tls_drop_b, target), ErrorAction.RETRY)
        }
    }

    /** fix7-flow (RC5-06): the honest generic protocol card ("Unexpected reply"), Try again. */
    private fun unexpectedReply(ctx: Context, testRow: Boolean) = ErrorText(ctx.getString(R.string.cl_err_reply_t),
        ctx.getString(if (testRow) R.string.cl_test_reply_b else R.string.cl_err_reply_b), ErrorAction.RETRY)

    /**
     * Connect error card text. [netCode] = lane net's raw `ConnectError.code` when the caller has it (ConnectFailure.netCode,
     * ui-wire REQUEST 2 → SessionInfo.netCode): it refines a [cause] it agrees with ([ErrorCards.pick]): "refused" → nothing
     * listens on the port; "access_route_missing" (HTTP 404) → no public hostname on the tunnel; "access_tunnel_down"
     * (530 / 1033) → the tunnel is offline; "access_origin_down" (502) → the SSH server behind it isn't answering; a lookup
     * failure → "this address doesn't exist yet" (Access / Direct hints) or, while offline, the offline wording; fix7-flow
     * (RC5-06): a protocol failure → "Not an SSH server" ("not_ssh", Edit host), the cipher card ("no_common_algorithm"
     * only) or "Unexpected reply" (anything else, Try again). Any other code, or no code, keeps the [cause]-based text below.
     */
    fun error(ctx: Context, cause: FailureCause?, h: Host, netCode: String? = null, hop: HopInfo? = null): ErrorText {
        val plain = errorPlain(ctx, cause, h, netCode, hop)
        return if (hop == null) withNetHint(ctx, plain, h, cause, netCode) else plain // 1.2 misc12
    }

    /** [error] without misc12's private-network hint ([routeError] adds its own, with the finer code). */
    private fun errorPlain(ctx: Context, cause: FailureCause?, h: Host, netCode: String?, hop: HopInfo?): ErrorText {
        // 0.4 ui04-sec (P-5 jump chains; C08 13:40, net04 "netCodes for UI" FINAL): the chain's own problems get the jump
        // card; a failure ON a jump host (its sign-in, its host key…) is that server's failure, so its card names that host.
        val base = jumpError(ctx, cause, h, netCode, hop) ?: causeError(ctx, cause, hop?.host ?: h, netCode)
        // net04: any card about a hop starts with "On jump host 1 of 2 · bastion" (HopText.failedOn). Callers don't add it.
        val on = HopText.failedOn(ctx, hop) ?: return base
        return ErrorText(base.title, on + "\n" + base.body, base.action)
    }

    /**
     * 1.2 misc12 (private-network hints): one plain extra line under a DIRECT host's can't-reach / timeout card when its
     * address is a Tailscale one (100.64.0.0/10, fd7a:115c:a1e0::/48, *.ts.net — also a *.ts.net lookup failure) or a
     * private one (RFC 1918, ULA / link-local, *.local, *.lan, *.home.arpa, *.internal). Refused, Access routes and jump
     * chains get nothing. Rules: core/net/PrivateNetHint (pure, no lookups). The only phone state read is the active
     * network's transport (ACCESS_NETWORK_STATE, already held), and only for a private address.
     */
    private fun withNetHint(ctx: Context, base: ErrorText, h: Host, cause: FailureCause?, code: String?): ErrorText {
        if (h.route != Route.Direct) return base
        val target = h.hostname
        val kind = PrivateNetHint.classify(target)
        if (kind == PrivateNetHint.Kind.NONE) return base
        val failure = PrivateNetHint.failureOf(cause?.name, code)
        // offline: the card already says "You're offline" (ErrorCards.OFFLINE) — a Tailscale / LAN line would only distract
        if (failure != PrivateNetHint.Failure.REFUSED && failure != PrivateNetHint.Failure.OTHER && !Connectivity.isOnline(ctx)) return base
        val link = if (kind == PrivateNetHint.Kind.PRIVATE) netLink(ctx) else PrivateNetHint.Link.UNKNOWN
        val hint = PrivateNetHint.hint(target, failure, link) ?: return base
        val line = ctx.getString(when (hint) {
            PrivateNetHint.Hint.TAILSCALE -> R.string.fx53_hint_tailscale
            PrivateNetHint.Hint.PRIVATE -> R.string.fx53_hint_private
            PrivateNetHint.Hint.PRIVATE_NOT_ON_WIFI -> R.string.fx53_hint_private_cell
        })
        return ErrorText(base.title, if (base.body.isEmpty()) line else base.body + "\n" + line, base.action)
    }

    /** misc12: Wi-Fi / Ethernet / VPN = may be on the server's network; mobile data only = not; anything else = unknown. */
    private fun netLink(ctx: Context): PrivateNetHint.Link = try {
        val cm = ctx.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        when {
            caps == null -> PrivateNetHint.Link.UNKNOWN
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> PrivateNetHint.Link.LOCAL
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> PrivateNetHint.Link.NOT_LOCAL
            else -> PrivateNetHint.Link.UNKNOWN
        }
    } catch (_: RuntimeException) {
        PrivateNetHint.Link.UNKNOWN
    }

    private fun causeError(ctx: Context, cause: FailureCause?, h: Host, netCode: String?): ErrorText {
        // 1.2.25 C60-B (fix88 item 2): a refused shell says so on the card itself (title + why), not only under Details
        if (ErrorCards.shellRefused(cause, netCode))
            return ErrorText(ctx.getString(R.string.fx88_err_shell_t), ctx.getString(R.string.fx88_err_shell_b), ErrorAction.RETRY)
        ErrorCards.pick(cause, netCode, accessHost(h) != null) { Connectivity.isOnline(ctx) }?.let { return cardText(ctx, it, h, testRow = false) }
        val name = h.displayName
        val target = accessHost(h) ?: h.hostname
        fun t(tId: Int, bId: Int, a: ErrorAction, tArg: Any? = null, bArg: Any? = null) = ErrorText(
            if (tArg != null) ctx.getString(tId, tArg) else ctx.getString(tId),
            if (bArg != null) ctx.getString(bId, bArg) else ctx.getString(bId), a)
        return when (cause) {
            FailureCause.DNS -> t(R.string.cl_err_dns_t, R.string.cl_err_dns_b, ErrorAction.EDIT, target)
            FailureCause.NETWORK_LOST -> t(R.string.cl_err_offline_t, R.string.cl_err_offline_b, ErrorAction.RETRY)
            FailureCause.TIMEOUT -> t(R.string.cl_err_timeout_t, R.string.cl_err_timeout_b, ErrorAction.RETRY, target)
            // Behind Access, "unreachable" = cloudflared answered 502 / 530 (origin or tunnel down; CF_ACCESS_PROTOCOL.md).
            // 1.2.6 fix59 (audit): the phone itself can't reach the Access edge ("unreachable") or its network's proxy refused
            // ("proxy") — that's this network, not the server behind the tunnel; say so instead of the 502 / 530 card.
            FailureCause.UNREACHABLE -> when {
                netCode == "proxy" -> t(R.string.cl_err_unreach_t, R.string.fx59_err_proxy_b, ErrorAction.RETRY, target)
                // rev-vc53 SHOULD-1: only a coded answer from the edge (502 / 530 come as cards) means Access let you in; a
                // code-less UNREACHABLE (e.g. the sign-in page couldn't be reached) gets the plain card.
                accessHost(h) != null && netCode != null && netCode != "unreachable" ->
                    t(R.string.cl_err_cf_ws_t, R.string.cl_err_cf_ws_b, ErrorAction.RETRY)
                else -> t(R.string.cl_err_unreach_t, R.string.cl_err_unreach_b, ErrorAction.RETRY, target)
            }
            FailureCause.ACCESS_DENIED -> t(R.string.cl_err_cf_denied_t, if (usesServiceToken(h)) R.string.cl_err_cf_token_b else R.string.cl_err_cf_denied_b,
                if (usesServiceToken(h)) ErrorAction.EDIT else ErrorAction.SIGN_IN)
            FailureCause.ACCESS_BAD_ORIGIN -> t(R.string.cl_err_cf_none_t, R.string.cl_err_cf_none_b, ErrorAction.EDIT, null, target)
            // A bad / forged / expired service token comes back as the same 302-to-login as "not signed in".
            FailureCause.ACCESS_SIGN_IN_CANCELLED -> if (usesServiceToken(h)) t(R.string.cl_err_cf_token_t, R.string.cl_err_cf_token_b, ErrorAction.EDIT)
                else t(R.string.cl_err_cf_login_t, R.string.cl_err_cf_login_b, ErrorAction.SIGN_IN, null, target)
            FailureCause.AUTH_FAILED -> t(R.string.cl_err_auth_t, R.string.cl_err_auth_b, ErrorAction.EDIT, null, name)
            // RC3-11 (fix4-flow): the user's own Cancel (or an unanswered prompt, netCode "prompt_timeout") is not the
            // server refusing the login: the neutral card (fix4-ws's strings, same as the workspace cover).
            // F4-NIT-9 (fix4-rf): nobody answered the prompt in time — the user didn't cancel anything, so say Consolu stopped
            // waiting. Same neutral card and wording as the workspace cover (fix4-polish's term_prompt_timeout_*).
            FailureCause.AUTH_CANCELLED -> if (netCode == ConnectFailure.NET_PROMPT_TIMEOUT)
                t(R.string.term_prompt_timeout_title, R.string.term_prompt_timeout_body, ErrorAction.RETRY, null, name)
                else t(R.string.term_cancelled_title, R.string.term_cancelled_body, ErrorAction.RETRY, null, name)
            // RC3-10: the server gave up waiting while a prompt was open (LoginGraceTime).
            FailureCause.AUTH_TIMED_OUT -> t(R.string.cl_err_auth_timeout_t, R.string.cl_err_auth_timeout_b, ErrorAction.RETRY, null, name)
            FailureCause.AUTH_NO_METHOD -> t(R.string.cl_err_auth_none_t, R.string.cl_err_auth_none_b, ErrorAction.EDIT, null,
                Fmt.authLabel(ctx, h, null))
            FailureCause.HOST_KEY_REJECTED -> t(R.string.cl_err_hk_rejected_t, R.string.cl_err_hk_rejected_b, ErrorAction.RETRY)
            FailureCause.HOST_KEY_CHANGED -> t(R.string.cl_hk_changed_title, R.string.cl_hk_changed_safe, ErrorAction.NONE)
            FailureCause.CONNECTION_DROPPED -> t(R.string.cl_err_dropped_t, R.string.cl_err_dropped_b, ErrorAction.RETRY, null, name)
            // fix7-flow (RC5-06): ErrorCards.pick always picks a PROTOCOL card by its code; never the cipher card from the cause.
            FailureCause.PROTOCOL -> unexpectedReply(ctx, testRow = false)
            FailureCause.KEY_UNUSABLE -> t(R.string.cl_err_key_missing_t, R.string.cl_err_key_missing_b, ErrorAction.EDIT)
            FailureCause.ENGINE_MISSING -> t(R.string.cl_err_engine_t, R.string.cl_err_engine_b, ErrorAction.NONE)
            FailureCause.UNKNOWN, null -> t(R.string.cl_err_unknown_t, R.string.cl_err_unknown_b, ErrorAction.RETRY)
            else -> t(R.string.cl_err_unknown_t, R.string.cl_err_unknown_b, ErrorAction.RETRY)
        }
    }

    /**
     * 0.4 ui04-sec (P-5; C08 13:40 routing): the jump-host card, per net04's "netCodes for UI" (FINAL, net04.md): title
     * cn_err_jump_title, body HopText.errorBody (net04's conn_strings, EN = zh-TW), Edit host — except jump_unreachable
     * (cause UNREACHABLE, the hop couldn't connect onward), which offers Try again. The codes: jump_no_hops, jump_too_many,
     * jump_self, jump_duplicate, jump_unknown_hop, jump_hop_is_jump, jump_unsupported, jump_prohibited → JUMP_INVALID;
     * jump_unreachable → UNREACHABLE. A code only counts when it agrees with the cause (the ErrorCards.pick rule). net04
     * sets [hop] for the three codes that name a hop; if it's ever missing, our "a jump host…" wording replaces the name
     * (HopText would otherwise put the card title where the name goes). Null = not a chain problem.
     */
    private fun jumpError(ctx: Context, cause: FailureCause?, h: Host, netCode: String?, hop: HopInfo?): ErrorText? {
        val code = netCode?.takeIf { HopText.isJumpCode(it) && (cause == null || ConnectFailure.causeForNetCode(it) == cause) }
        if (cause != FailureCause.JUMP_INVALID && code != "jump_unreachable") return null
        val body = when {
            hop == null && code == "jump_hop_is_jump" -> ctx.getString(R.string.p4s_err_jump_nested_any_b)
            hop == null && code == "jump_prohibited" -> ctx.getString(R.string.p4s_err_jump_prohibited_any_b)
            hop == null && code == "jump_unreachable" -> ctx.getString(R.string.p4s_err_jump_unreach_any_b)
            else -> HopText.errorBody(ctx, code, hop, hop?.let { hp ->
                HopText.nextName(hp, h) { id -> com.lulabs.consolu.ui.port.Backend.stores(ctx).hosts.get(id)?.displayName }
            })
        } ?: ctx.getString(R.string.p4s_err_jump_generic_b, h.displayName) // JUMP_INVALID with no / an unknown code
        return ErrorText(ctx.getString(R.string.cn_err_jump_title), body,
            if (code == "jump_unreachable") ErrorAction.RETRY else ErrorAction.EDIT)
    }

    /**
     * NIT-08 (lane polish): the failure card's Details text — one sentence in the user's language (picked by the net
     * code, else the cause), then the engine's raw line (English, often naming the host) under "Technical detail",
     * redacted like "Copy details" (ErrorReport.technicalLine, NIT-D7). "Copy details" stays ErrorReport's report.
     */
    fun errorDetails(ctx: Context, cause: FailureCause?, netCode: String?, raw: String?): String {
        val sentence = ctx.getString(when (ErrorDetail.of(cause, netCode)) {
            ErrorDetail.DNS -> R.string.cl_errd_dns
            ErrorDetail.REFUSED -> R.string.cl_errd_refused
            ErrorDetail.UNREACHABLE -> R.string.cl_errd_unreach
            ErrorDetail.TIMEOUT -> R.string.cl_errd_timeout
            ErrorDetail.DROPPED -> R.string.cl_errd_dropped
            ErrorDetail.TLS -> R.string.cl_errd_tls
            ErrorDetail.ACCESS_ROUTE -> R.string.cl_errd_cf_route
            ErrorDetail.ACCESS_DOWN -> R.string.cl_errd_cf_down
            ErrorDetail.ACCESS_DENIED -> R.string.cl_errd_cf_denied
            ErrorDetail.ACCESS_SIGN_IN -> R.string.cl_errd_cf_login
            ErrorDetail.NOT_SSH -> R.string.cl_errd_not_ssh
            ErrorDetail.NO_ALGORITHM -> R.string.cl_errd_algo
            ErrorDetail.PROTOCOL -> R.string.cl_errd_protocol
            ErrorDetail.HOST_KEY -> R.string.cl_errd_host_key
            ErrorDetail.AUTH -> R.string.cl_errd_auth
            ErrorDetail.KEY -> R.string.cl_errd_key
            ErrorDetail.CANCELLED -> R.string.cl_errd_cancelled
            ErrorDetail.AUTH_TIMEOUT -> R.string.cl_errd_auth_timeout
            ErrorDetail.HOST_KEY_NEW -> R.string.cl_errd_host_key_new
            ErrorDetail.ACCESS_NO_SIGN_IN -> R.string.cl_errd_cf_no_sign_in
            ErrorDetail.PROMPT_TIMEOUT -> R.string.cl_errd_prompt_timeout
            ErrorDetail.UNKNOWN -> R.string.cl_errd_unknown
            ErrorDetail.HOST_NAME -> R.string.fx56_errd_host_name // 1.2 fix53 (rev-vc47b NIT-5)
            ErrorDetail.TLS_HANDSHAKE -> R.string.fx59_errd_tls_drop // 1.2.6 fix59
        })
        // NIT-D7 (lane sec-fix): the raw line goes through Copy details' redactor before it is shown.
        val tech = ErrorReport.technicalLine(raw) ?: return sentence
        return sentence + "\n\n" + ctx.getString(R.string.cl_errd_tech_label) + "\n" + tech
    }
}
