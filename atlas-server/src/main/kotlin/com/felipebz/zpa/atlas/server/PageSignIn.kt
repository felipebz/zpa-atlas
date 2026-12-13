//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.auth0.jwt.interfaces.DecodedJWT
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.*
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The client the page signs in with: [clientId] at the provider, and [clientSecret] for a confidential client; without
 * one, the client is public and PKCE alone protects the code.
 */
class PageClient(val clientId: String, val clientSecret: String? = null) {
    init {
        require(clientId.isNotBlank()) { "The client id is empty" }
        require(clientSecret == null || clientSecret.isNotEmpty()) { "The client secret is empty" }
    }

    override fun toString() = "PageClient(clientId=$clientId)"
}

internal class ProviderEndpoints(val authorization: String, val token: String, val endSession: String?)

@Serializable
private class TokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("id_token") val idToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("refresh_expires_in") val refreshExpiresIn: Long? = null
)

private val TokenJson = Json { ignoreUnknownKeys = true }

/**
 * The page's signed-in sessions, in memory: a restart ends them all. A session holds the tokens of one sign-in; the
 * browser holds only its id, in the cookie [COOKIE]. A sign-in in progress is not kept here: the browser carries it in
 * the cookie [LOGIN_COOKIE], sealed by [LoginSeal], so that no number of sign-ins started elsewhere can drop it.
 */
internal class PageSessions(
    private val auth: AuthSettings,
    private val page: PageClient,
    private val identity: Identity,
    private val verifier: AccessTokenVerifier,
    private val http: HttpClient,
    private val maxEntries: Int = MAX_ENTRIES,
    private val events: AuthEvents = AuthEvents.NONE,
    private val clock: () -> Instant = Instant::now
) {
    class Session(tokens: Tokens, val name: String) {
        @Volatile
        var tokens: Tokens = tokens

        val lock = Mutex()
    }

    class Tokens(val access: String, val accessExpires: Instant, val refresh: String?, val refreshExpires: Instant?, val id: String?)

    // Least recently used first: past the maximum, the session unused the longest ends.
    private val sessions = BoundedMap<Session>(maxEntries, accessOrder = true)

    // The states of the sign-ins already ended, until they would have expired, so that a login cookie serves once.
    // Past the maximum the oldest is forgotten: its cookie could serve again, but only with a code the provider has
    // not given yet, to the browser that holds the cookie.
    private val ended = BoundedMap<Instant>(maxEntries, accessOrder = false)

    private val seal = LoginSeal()

    val openSessions: Int get() = sessions.size

    /** The session of [id], with an access token that has not expired, refreshed when it has; null when it ended. */
    suspend fun access(id: String): Session? {
        val session = sessions[id] ?: return null
        if (fresh(session.tokens)) return session
        return session.lock.withLock {
            val tokens = session.tokens
            if (fresh(tokens)) return session
            val usable = tokens.refresh?.takeIf { tokens.refreshExpires == null || tokens.refreshExpires.isAfter(Instant.now()) }
            val refreshed = usable?.let { refreshCounted(it, tokens.id) }
            if (refreshed == null) {
                sessions.remove(id)
                null
            } else {
                session.tokens = refreshed
                session
            }
        }
    }

    fun end(id: String): Session? = sessions.remove(id)

    private fun fresh(tokens: Tokens) = tokens.accessExpires.isAfter(Instant.now().plusSeconds(5))

    private suspend fun refreshCounted(refreshToken: String, idToken: String?): Tokens? {
        val refreshed = try {
            refresh(refreshToken, idToken)
        } catch (e: ProviderUnavailableException) {
            events(AtlasMetrics.AuthKind.SESSION_REFRESH, AtlasMetrics.AuthOutcome.UNAVAILABLE)
            throw e
        }
        events(AtlasMetrics.AuthKind.SESSION_REFRESH, if (refreshed == null) AtlasMetrics.AuthOutcome.REFUSED else AtlasMetrics.AuthOutcome.ACCEPTED)
        return refreshed
    }

    private suspend fun refresh(refreshToken: String, idToken: String?): Tokens? {
        val response = tokenRequest("grant_type" to "refresh_token", "refresh_token" to refreshToken) ?: return null
        val access = response.accessToken ?: return null
        val verdict = verifier.verifyAccessToken(access)
        if (verdict !is TokenVerdict.Valid || auth.scope != null && auth.scope !in verdict.scopes) return null
        return tokens(response, verdict.jwt, response.idToken ?: idToken, refreshToken)
    }

    private fun tokens(response: TokenResponse, access: DecodedJWT, idToken: String?, previousRefresh: String? = null) = Tokens(
        access = response.accessToken!!,
        accessExpires = access.expiresAtAsInstant,
        refresh = response.refreshToken ?: previousRefresh,
        refreshExpires = response.refreshExpiresIn?.takeIf { it > 0 }?.let { Instant.now().plusSeconds(it) },
        id = idToken
    )

    private suspend fun tokenRequest(vararg form: Pair<String, String>): TokenResponse? {
        val secret = page.clientSecret
        val answer = try {
            http.submitForm(identity.endpoints().token, parameters {
                form.forEach { (name, value) -> append(name, value) }
                if (secret == null) append("client_id", page.clientId)
            }) {
                if (secret != null) basicAuth(page.clientId.encodeURLParameter(), secret.encodeURLParameter())
            }
        } catch (e: Exception) {
            throw ProviderUnavailableException(e)
        }
        if (answer.status != HttpStatusCode.OK) return null
        return try {
            TokenJson.decodeFromString(TokenResponse.serializer(), answer.bodyAsText())
        } catch (_: Exception) {
            null
        }
    }

    /** A sign-in started: the state sent to the provider, the login cookie that carries it, the provider's URL. */
    class Started(val state: String, val cookie: String, val url: String)

    /** Starts a sign-in that returns to [returnTo]: nothing is kept on the server. */
    fun login(returnTo: String): Started {
        val login = LoginSeal.Login(random(), random(), random(), returnTo.takeIf { it.length <= RETURN_MAX } ?: "/", clock())
        val url = URLBuilder(identity.endpoints().authorization).apply {
            parameters.append("response_type", "code")
            parameters.append("client_id", page.clientId)
            parameters.append("redirect_uri", redirectUri)
            parameters.append("scope", listOfNotNull("openid", auth.scope).joinToString(" "))
            parameters.append("state", login.state)
            parameters.append("nonce", login.nonce)
            parameters.append("code_challenge", challenge(login.verifier))
            parameters.append("code_challenge_method", "S256")
        }.buildString()
        return Started(login.state, seal.seal(login), url)
    }

    /**
     * Ends the sign-in of [state] that [cookie] carries, with [code]: the new session's id and where to go, or the
     * reason it was refused.
     */
    suspend fun callback(cookie: String?, state: String, code: String): SignIn {
        val now = clock()
        val expired = now.minus(LOGIN_TTL)
        val login = cookie?.let(seal::open)?.takeIf { it.state == state && it.started.isAfter(expired) }
        if (login == null || !ended.putIfAbsent(state, login.started) { it.isBefore(expired) }) {
            return SignIn.Refused(HttpStatusCode.BadRequest, "The sign-in expired or was not started here. Sign in again.")
        }
        val response = tokenRequest("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirectUri, "code_verifier" to login.verifier)
        val access = response?.accessToken
        val idToken = response?.idToken
        if (access == null || idToken == null) return SignIn.Refused(HttpStatusCode.BadGateway, "The identity provider did not give the tokens of the sign-in.")
        val id = verifier.verifyIdToken(idToken, page.clientId, login.nonce)
        if (id !is TokenVerdict.Valid) return refused(id, "The identity provider's ID token was refused")
        val verdict = verifier.verifyAccessToken(access)
        if (verdict !is TokenVerdict.Valid) return refused(verdict, "The access token the identity provider gave is not one this server accepts")
        if (auth.scope != null && auth.scope !in verdict.scopes) {
            return SignIn.Refused(HttpStatusCode.Forbidden, "Your account is not allowed to read this index: the access token lacks the scope ${auth.scope}.")
        }
        val session = Session(tokens(response, verdict.jwt, idToken), displayName(id.jwt, verdict.jwt))
        val sessionId = random()
        sessions.put(sessionId, session) { false }
        return SignIn.Done(sessionId, login.returnTo)
    }

    private fun refused(verdict: TokenVerdict, what: String) = when (verdict) {
        is TokenVerdict.Unavailable -> SignIn.Refused(HttpStatusCode.ServiceUnavailable, "The identity provider cannot be reached. Try again later.")
        is TokenVerdict.Invalid -> SignIn.Refused(HttpStatusCode.Unauthorized, "$what: ${verdict.reason}.")
        is TokenVerdict.Valid -> error("not refused")
    }

    fun logoutUrl(ended: Session?): String {
        val endSession = identity.endpoints().endSession ?: return "${auth.base}/"
        return URLBuilder(endSession).apply {
            ended?.tokens?.id?.let { parameters.append("id_token_hint", it) }
            parameters.append("client_id", page.clientId)
            parameters.append("post_logout_redirect_uri", auth.base)
        }.buildString()
    }

    private val redirectUri = "${auth.base}$CALLBACK"

    sealed interface SignIn {
        class Done(val sessionId: String, val returnTo: String) : SignIn

        class Refused(val status: HttpStatusCode, val message: String) : SignIn
    }

    companion object {
        const val MAX_ENTRIES = 10_000

        // Longer return paths go home: the login cookie must stay well under the 4 KB a browser keeps.
        private const val RETURN_MAX = 2000
        const val COOKIE = "atlas_session"
        const val LOGIN_COOKIE = "atlas_login"
        const val CALLBACK = "/auth/callback"
        internal val LOGIN_TTL: Duration = Duration.ofMinutes(10)
        private val secureRandom = SecureRandom()
        private val base64 = Base64.getUrlEncoder().withoutPadding()

        private fun random(): String = ByteArray(32).also { secureRandom.nextBytes(it) }.let { base64.encodeToString(it) }

        private fun challenge(verifier: String) = base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private fun displayName(vararg tokens: DecodedJWT): String {
            for (claim in listOf("preferred_username", "name", "email")) {
                tokens.firstNotNullOfOrNull { it.getClaim(claim).asString()?.takeIf(String::isNotBlank) }?.let { return it }
            }
            return tokens.firstNotNullOfOrNull { it.subject } ?: "?"
        }

        /**
         * [value] when it is a path on this server: one leading `/`, not `//` or `/\`, no control characters. Under
         * [basePath] its path, with the dot segments resolved as the browser resolves them, must be below it, and is
         * given relative to it (`/atlas/entity.html` is `/entity.html`), so that the public URL, which ends with the
         * base path, is not doubled. Anything else is the home page, `/`.
         */
        fun safeReturn(value: String?, basePath: BasePath = BasePath.ROOT): String {
            if (value == null || !value.startsWith("/") || value.startsWith("//") || value.startsWith("/\\")) return "/"
            if (value.any { it < ' ' || it == '\u007f' }) return "/"
            if (basePath == BasePath.ROOT) return value
            val end = value.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) value.length else it }
            val path = resolveDots(value.substring(0, end))
            val below = when {
                path == basePath.path -> "/"
                path.startsWith(basePath.path + "/") -> path.substring(basePath.path.length)
                else -> return "/"
            }
            return safeReturn(below + value.substring(end))
        }

        /**
         * [path] with its dot segments resolved as a browser resolves those of an http URL: `\` separates segments as
         * `/` does, `%2e` in either case is `.`, and a `..` at the root stays at the root.
         */
        internal fun resolveDots(path: String): String {
            val segments = path.replace('\\', '/').split('/').drop(1)
            val resolved = ArrayList<String>()
            for ((i, segment) in segments.withIndex()) {
                val dots = segment.lowercase().replace("%2e", ".")
                when (dots) {
                    ".." -> resolved.removeLastOrNull()
                    "." -> {
                        // The current folder: nothing to add.
                    }
                    else -> resolved += segment
                }
                // A path that ends in a dot segment names a folder: it keeps its trailing `/`.
                if (i == segments.lastIndex && (dots == "." || dots == "..")) resolved += ""
            }
            return "/" + resolved.joinToString("/")
        }
    }
}

internal class ProviderUnavailableException(cause: Throwable) : RuntimeException(cause.message, cause)

/**
 * Every value of the cookie [name] in the request. A browser sends one for each path that matches, ports aside: under a
 * base path, the session cookie of a server at the root of the same host comes too, and only one is this server's.
 */
internal fun ApplicationCall.cookieValues(name: String): List<String> =
    request.headers.getAll(HttpHeaders.Cookie).orEmpty().flatMap { it.split(';') }.map { it.trim() }
        .filter { it.startsWith("$name=") }.map { it.substring(name.length + 1) }

internal fun Application.pageSignIn(auth: AuthSettings, sessions: PageSessions, events: AuthEvents = AuthEvents.NONE) {
    val page = SignInPage(auth, sessions, events)
    val base = auth.basePath
    routing {
        get(base.of("/auth/login")) { page.login(call) }
        get(base.of(PageSessions.CALLBACK)) { page.callback(call) }
        post(base.of("/auth/logout")) { page.logout(call) }
        get(base.of("/auth/me")) { page.me(call) }
    }
}

/** The answers of the page sign-in routes of [pageSignIn], with the cookies they set. */
private class SignInPage(private val auth: AuthSettings, private val sessions: PageSessions, private val events: AuthEvents) {
    private val secure = URI(auth.publicUrl).scheme == "https"
    private val origin = URI(auth.publicUrl).let { "${it.scheme}://${it.rawAuthority}" }
    private val home = auth.basePath.of("/")

    // The cookies go only to this server's paths: another application on the host, or another base path, never gets them.
    private val cookiePath = auth.basePath.path.ifEmpty { "/" }
    private val loginCookiePath = auth.basePath.of("/auth")

    /** Starts a sign-in: the login cookie that carries it, and the redirect to the provider. */
    suspend fun login(call: ApplicationCall) {
        val started = sessions.login(PageSessions.safeReturn(call.request.queryParameters["return"], auth.basePath))
        call.cookie(PageSessions.LOGIN_COOKIE, started.cookie, loginCookiePath, maxAge = PageSessions.LOGIN_TTL.seconds.toInt())
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondRedirect(started.url)
    }

    /** Finishes a sign-in the provider sends back: the session cookie and the redirect to the page, or a refusal. */
    suspend fun callback(call: ApplicationCall) {
        val query = call.request.queryParameters
        val bound = call.request.cookies[PageSessions.LOGIN_COOKIE]
        call.cookie(PageSessions.LOGIN_COOKIE, "", loginCookiePath, maxAge = 0)
        query["error"]?.let { return refused(call, HttpStatusCode.Forbidden, "The identity provider refused the sign-in: $it.") }
        val state = query["state"]
        val code = query["code"]
        if (state == null || code == null || bound == null) {
            return refused(call, HttpStatusCode.BadRequest, "The sign-in expired or was not started here. Sign in again.")
        }
        query["iss"]?.let { if (it != auth.issuer) return refused(call, HttpStatusCode.BadRequest, "The sign-in answer came from another issuer.") }
        val result = try {
            sessions.callback(bound, state, code)
        } catch (e: ProviderUnavailableException) {
            call.application.log.warn("Sign-in not finished: the token endpoint cannot be reached: {}", e.message)
            PageSessions.SignIn.Refused(HttpStatusCode.ServiceUnavailable, "The identity provider cannot be reached. Try again later.")
        }
        when (result) {
            is PageSessions.SignIn.Refused -> {
                call.application.log.debug("Sign-in refused: {}", result.message)
                refused(call, result.status, result.message)
            }
            is PageSessions.SignIn.Done -> {
                events(AtlasMetrics.AuthKind.PAGE_LOGIN, AtlasMetrics.AuthOutcome.ACCEPTED)
                call.cookie(PageSessions.COOKIE, result.sessionId, cookiePath)
                call.respondRedirect("${auth.base}${result.returnTo}")
            }
        }
    }

    /** A sign-in that did not end in a session: counted, unavailable when the provider could not be reached. */
    private suspend fun refused(call: ApplicationCall, status: HttpStatusCode, message: String) {
        val outcome = if (status == HttpStatusCode.ServiceUnavailable) AtlasMetrics.AuthOutcome.UNAVAILABLE else AtlasMetrics.AuthOutcome.REFUSED
        events(AtlasMetrics.AuthKind.PAGE_LOGIN, outcome)
        call.refuse(status, message)
    }

    /** Ends the session of a sign-out posted from this server's page, and sends the browser to the provider's logout. */
    suspend fun logout(call: ApplicationCall) {
        if (!fromThisSite(call)) return call.respondJson(ApiError("Sign out from the page of this server"), HttpStatusCode.Forbidden)
        val ended = call.cookieValues(PageSessions.COOKIE).firstNotNullOfOrNull { sessions.end(it) }
        call.cookie(PageSessions.COOKIE, "", cookiePath, maxAge = 0)
        call.response.header(HttpHeaders.Location, sessions.logoutUrl(ended))
        call.respondText("", status = HttpStatusCode.SeeOther)
    }

    /** Who is signed in, or 401. */
    suspend fun me(call: ApplicationCall) {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val session = try {
            call.cookieValues(PageSessions.COOKIE).firstNotNullOfOrNull { sessions.access(it) }
        } catch (_: ProviderUnavailableException) {
            null
        }
        if (session == null) call.respondJson(ApiError("Not signed in"), HttpStatusCode.Unauthorized) else call.respondJson(SignedIn(session.name))
    }

    /** Whether [call] comes from this server's pages: by its `Origin`, else by its `Referer`. */
    private fun fromThisSite(call: ApplicationCall): Boolean {
        val requestOrigin = call.request.headers[HttpHeaders.Origin]
        val referer = call.request.headers[HttpHeaders.Referrer]
        return if (requestOrigin != null) requestOrigin == origin else referer != null && (referer == auth.base || referer.startsWith("${auth.base}/"))
    }

    private fun ApplicationCall.cookie(name: String, value: String, path: String, maxAge: Int? = null) = response.headers.append(
        HttpHeaders.SetCookie,
        renderSetCookieHeader(
            name, value, CookieEncoding.RAW, maxAge = maxAge, path = path, secure = secure, httpOnly = true,
            extensions = mapOf("SameSite" to "Lax"), includeEncoding = false
        )
    )

    private suspend fun ApplicationCall.refuse(status: HttpStatusCode, message: String) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respondText(
            "<!doctype html><html><head><meta charset=\"utf-8\"><title>zpa-atlas</title></head><body>" +
                "<h1>Sign-in refused</h1><p>${escapeHtml(message)}</p><p><a href=\"${escapeHtml(home)}\">zpa-atlas</a></p></body></html>",
            ContentType.Text.Html.withParameter("charset", "utf-8"), status
        )
    }
}

/**
 * A map of at most [max] entries, in insertion order, or in access order with [accessOrder]: past [max], the first
 * entry in that order is dropped. [put] also drops the entries at the front that [stale] says are dead, so it never
 * scans the whole map.
 */
internal class BoundedMap<V>(private val max: Int, accessOrder: Boolean) {
    private val map = LinkedHashMap<String, V>(16, 0.75f, accessOrder)

    val size: Int get() = synchronized(map) { map.size }

    operator fun get(key: String): V? = synchronized(map) { map[key] }

    fun remove(key: String): V? = synchronized(map) { map.remove(key) }

    fun put(key: String, value: V, stale: (V) -> Boolean) = synchronized(map) {
        sweep(stale)
        map[key] = value
        if (map.size > max) map.remove(map.keys.first())
    }

    /** As [put], when [key] is not there yet: whether it was added. */
    fun putIfAbsent(key: String, value: V, stale: (V) -> Boolean): Boolean = synchronized(map) {
        sweep(stale)
        if (key in map) return false
        map[key] = value
        if (map.size > max) map.remove(map.keys.first())
        true
    }

    private fun sweep(stale: (V) -> Boolean) {
        val entries = map.values.iterator()
        while (entries.hasNext() && stale(entries.next())) entries.remove()
    }
}

/**
 * Seals a sign-in in progress into the value of the login cookie, and opens it back: AES-GCM under a key made when the
 * server starts, so the browser can neither read nor change it, and a restart ends the sign-ins in progress.
 */
internal class LoginSeal {
    class Login(val state: String, val nonce: String, val verifier: String, val returnTo: String, val started: Instant)

    private val key = SecretKeySpec(ByteArray(32).also { random.nextBytes(it) }, "AES")

    fun seal(login: Login): String {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val text = listOf(login.state, login.nonce, login.verifier, login.started.toEpochMilli().toString(), login.returnTo).joinToString("\n")
        val sealed = cipher(Cipher.ENCRYPT_MODE, iv).doFinal(text.toByteArray(Charsets.UTF_8))
        return encoder.encodeToString(iv + sealed)
    }

    /** The sign-in [value] carries; null when it is not a value this server sealed, or was changed. */
    fun open(value: String): Login? {
        val bytes = try {
            decoder.decode(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size <= IV_BYTES) return null
        val text = try {
            cipher(Cipher.DECRYPT_MODE, bytes.copyOfRange(0, IV_BYTES)).doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        } catch (_: GeneralSecurityException) {
            return null
        }
        val parts = String(text, Charsets.UTF_8).split("\n", limit = 5)
        return Login(parts[0], parts[1], parts[2], parts[4], Instant.ofEpochMilli(parts[3].toLong()))
    }

    private fun cipher(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, iv))
        updateAAD(PageSessions.LOGIN_COOKIE.toByteArray(Charsets.US_ASCII))
    }

    private companion object {
        const val IV_BYTES = 12
        val random = SecureRandom()
        val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
        val decoder: Base64.Decoder = Base64.getUrlDecoder()
    }
}

@Serializable
internal class SignedIn(val name: String)

private fun escapeHtml(text: String) = buildString {
    for (c in text) append(
        when (c) {
            '<' -> "&lt;"
            '>' -> "&gt;"
            '&' -> "&amp;"
            '"' -> "&quot;"
            '\'' -> "&#39;"
            else -> c
        }
    )
}
