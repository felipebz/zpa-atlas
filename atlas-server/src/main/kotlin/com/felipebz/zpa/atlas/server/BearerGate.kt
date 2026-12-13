//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.auth0.jwk.*
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.*
import com.auth0.jwt.interfaces.DecodedJWT
import com.auth0.jwt.interfaces.Verification
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey

internal class BearerGateConfig {
    lateinit var auth: AuthSettings
    lateinit var verifier: AccessTokenVerifier
    var sessions: PageSessions? = null
    var events: AuthEvents = AuthEvents.NONE
}

/**
 * Answers 401, 403 or 503 to a request to `/mcp` or `/api` that does not carry an access token this server accepts,
 * before the route that would answer it sees the request. The token is read from the `Authorization` header alone:
 * a query parameter is never looked at. It is never logged.
 *
 * With the page sign-in, `/api` also accepts the session cookie of [PageSessions] when there is no `Authorization`
 * header. That is safe because every `/api` route is GET and the cookie is `SameSite=Lax`: another site can make the
 * browser send it only on a top-level navigation, whose answer it cannot read. `/mcp` takes POST requests, so it never
 * accepts the cookie. Any new route that serves data must be under `/api` or `/mcp` of the base path, the only paths this gate protects.
 */
internal val BearerGate = createApplicationPlugin("BearerGate", ::BearerGateConfig) {
    val auth = pluginConfig.auth
    val verifier = pluginConfig.verifier
    val sessions = pluginConfig.sessions
    val events = pluginConfig.events
    val resourceMetadata = "resource_metadata=\"${auth.metadataUrl}\""
    onCall { call ->
        val area = protectedArea(call, auth.basePath) ?: return@onCall
        // An answer depends on who asked: no cache between the server and the reader keeps it for another.
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header(HttpHeaders.Vary, "Authorization, Cookie")
        val authorization = call.request.headers.getAll(HttpHeaders.Authorization)
        if (area == "api" && authorization == null && sessions != null) {
            val session = try {
                call.cookieValues(PageSessions.COOKIE).firstNotNullOfOrNull { sessions.access(it) }
            } catch (e: ProviderUnavailableException) {
                call.application.log.warn("Session not refreshed: the token endpoint cannot be reached: {}", e.message)
                return@onCall call.respondJson(ApiError("The identity provider cannot be reached to check the session; try again later"), HttpStatusCode.ServiceUnavailable)
            }
            if (session != null) return@onCall
        }
        when (val verdict = verifier.verify(authorization)) {
            is TokenVerdict.Valid -> if (auth.scope != null && auth.scope !in verdict.scopes) {
                events(AtlasMetrics.AuthKind.BEARER_TOKEN, AtlasMetrics.AuthOutcome.REFUSED)
                call.application.log.debug("Access token refused: scope {} missing", auth.scope)
                call.response.header(HttpHeaders.WWWAuthenticate, "Bearer error=\"insufficient_scope\", scope=\"${auth.scope}\", $resourceMetadata")
                call.respondJson(ApiError("The access token lacks the scope ${auth.scope}"), HttpStatusCode.Forbidden)
            } else {
                events(AtlasMetrics.AuthKind.BEARER_TOKEN, AtlasMetrics.AuthOutcome.ACCEPTED)
            }
            is TokenVerdict.Invalid -> {
                events(AtlasMetrics.AuthKind.BEARER_TOKEN, AtlasMetrics.AuthOutcome.REFUSED)
                call.application.log.debug("Access token refused: {}", verdict.reason)
                call.response.header(HttpHeaders.WWWAuthenticate, "Bearer $resourceMetadata" + (auth.scope?.let { ", scope=\"$it\"" } ?: ""))
                call.respondJson(ApiError("Unauthorized: an access token from ${auth.issuer} is required"), HttpStatusCode.Unauthorized)
            }
            is TokenVerdict.Unavailable -> {
                events(AtlasMetrics.AuthKind.BEARER_TOKEN, AtlasMetrics.AuthOutcome.UNAVAILABLE)
                call.application.log.warn("Access token not checked: {}", verdict.reason)
                call.respondJson(ApiError("The identity provider cannot be reached to check the access token; try again later"), HttpStatusCode.ServiceUnavailable)
            }
        }
    }
}

private fun protectedArea(call: ApplicationCall, basePath: BasePath): String? {
    val path = call.request.path()
    val name = basePath.firstBelow(path) ?: return null
    if (name == BasePath.UNDECODABLE) return "mcp"
    // A project's API, `p/<name>/api/…`, is `/api` as well: its session rules are those of `/api`.
    if (name == PROJECTS_SEGMENT) {
        val (_, project, area) = basePath.below(path, 3) ?: return null
        if (project == BasePath.UNDECODABLE || area == BasePath.UNDECODABLE) return "mcp"
        return area.takeIf { it == "api" }
    }
    return name.takeIf { it == "mcp" || it == "api" }
}

/** What is told of each sign-in, access token check and session refresh: its kind and outcome, nothing of who. */
internal fun interface AuthEvents {
    operator fun invoke(kind: AtlasMetrics.AuthKind, outcome: AtlasMetrics.AuthOutcome)

    companion object {
        val NONE = AuthEvents { _, _ -> }
    }
}

internal sealed interface TokenVerdict {
    class Valid(val jwt: DecodedJWT, val scopes: Set<String>) : TokenVerdict

    class Invalid(val reason: String) : TokenVerdict

    class Unavailable(val reason: String) : TokenVerdict
}

/**
 * Checks a JWT access token against [identity]: a signature of an algorithm in [ALGORITHMS] by a key of the issuer's
 * JWKS, `iss`, `aud` (one of [audience]), an `exp` that has not passed (a minute of clock skew is allowed), and that
 * it is not an ID token, by its `typ` header or `token_use` claim when the provider sets them.
 */
internal class AccessTokenVerifier(
    private val identity: Identity,
    private val audience: String,
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun verify(authorization: List<String>?): TokenVerdict =
        bearer(authorization)?.let { verifyAccessToken(it) } ?: TokenVerdict.Invalid("no bearer token")

    suspend fun verifyAccessToken(token: String): TokenVerdict {
        val verdict = verifySigned(token, audience) {}
        if (verdict !is TokenVerdict.Valid) return verdict
        val verified = verdict.jwt
        val tokenUse = verified.getClaim("token_use").asString()
        if (tokenUse != null && tokenUse.lowercase() !in ACCESS_TOKEN_USES) return TokenVerdict.Invalid("token_use $tokenUse is not an access token")
        val type = verified.type?.lowercase()?.removePrefix("application/")
        if (type != null && type !in ACCESS_TOKEN_TYPES) return TokenVerdict.Invalid("typ $type is not an access token")
        return verdict
    }

    suspend fun verifyIdToken(token: String, clientId: String, nonce: String): TokenVerdict =
        verifySigned(token, clientId) { withClaim("nonce", nonce) }

    private suspend fun verifySigned(token: String, audience: String, require: Verification.() -> Unit): TokenVerdict {
        val jwt = try {
            JWT.decode(token)
        } catch (_: JWTDecodeException) {
            return TokenVerdict.Invalid("not a JWT")
        }
        val name = jwt.algorithm
        if (name == null || name !in ALGORITHMS) return TokenVerdict.Invalid("algorithm $name is not accepted")
        val jwk = try {
            withContext(io) { identity.keys()[jwt.keyId] }
        } catch (e: NetworkException) {
            return TokenVerdict.Unavailable("the JWKS cannot be read: ${e.message}")
        } catch (e: RateLimitReachedException) {
            return TokenVerdict.Unavailable("the JWKS request rate limit is exhausted")
        } catch (e: SigningKeyNotFoundException) {
            // Without a cause, the JWKS was read and has no key of that id; with one, what it answered is unusable.
            return if (e.cause == null) TokenVerdict.Invalid("no key ${jwt.keyId} in the JWKS") else TokenVerdict.Unavailable("the JWKS holds no usable keys: ${e.cause?.message}")
        } catch (e: JwkException) {
            return TokenVerdict.Invalid("key ${jwt.keyId}: ${e.message}")
        } catch (e: RuntimeException) {
            return TokenVerdict.Unavailable("the JWKS cannot be read: ${e.message}")
        }
        val algorithm = algorithm(name, jwk) ?: return TokenVerdict.Invalid("key ${jwt.keyId} cannot verify $name")
        val verified = try {
            JWT.require(algorithm)
                .withIssuer(identity.issuer())
                .withAnyOfAudience(audience)
                .acceptLeeway(CLOCK_SKEW_SECONDS)
                .apply(require)
                .build()
                .verify(jwt)
        } catch (e: JWTVerificationException) {
            return TokenVerdict.Invalid(failure(e, audience))
        }
        if (verified.expiresAt == null) return TokenVerdict.Invalid("no exp")
        return TokenVerdict.Valid(verified, scopes(verified))
    }

    private fun failure(e: JWTVerificationException, audience: String) = when (e) {
        is TokenExpiredException -> "it has expired"
        is SignatureVerificationException -> "its signature is not valid"
        is MissingClaimException -> "it has no ${e.claimName}"
        is IncorrectClaimException -> when (e.claimName) {
            "aud" -> "it is not for $audience"
            "iss" -> "it is from another issuer"
            else -> "its ${e.claimName} is not the expected one"
        }
        else -> "it does not verify (${e.javaClass.simpleName})"
    }

    private fun bearer(headers: List<String>?): String? {
        val header = headers?.singleOrNull() ?: return null
        val parts = header.trim().split(' ').filter { it.isNotEmpty() }
        return parts.takeIf { it.size == 2 && it[0].equals("Bearer", ignoreCase = true) }?.get(1)
    }

    private fun algorithm(name: String, jwk: Jwk): Algorithm? {
        if (jwk.usage != null && jwk.usage != "sig") return null
        if (jwk.algorithm != null && jwk.algorithm != name) return null
        val key = try { jwk.publicKey } catch (_: Exception) { return null }
        return when {
            jwk.type == "RSA" && key is RSAPublicKey -> rsa(name, key)
            jwk.type == "EC" && key is ECPublicKey -> ecdsa(name, key, jwk.additionalAttributes["crv"] as? String)
            else -> null
        }
    }

    /** The RSA algorithm [name] with [key]; null for another name. */
    private fun rsa(name: String, key: RSAPublicKey): Algorithm? = when (name) {
        "RS256" -> Algorithm.RSA256(key, null)
        "RS384" -> Algorithm.RSA384(key, null)
        "RS512" -> Algorithm.RSA512(key, null)
        else -> null
    }

    /** The ECDSA algorithm [name] with [key], when the key's [curve] (null: not said) is the algorithm's; else null. */
    private fun ecdsa(name: String, key: ECPublicKey, curve: String?): Algorithm? = when {
        name == "ES256" && (curve == null || curve == "P-256") -> Algorithm.ECDSA256(key, null)
        name == "ES384" && (curve == null || curve == "P-384") -> Algorithm.ECDSA384(key, null)
        name == "ES512" && (curve == null || curve == "P-521") -> Algorithm.ECDSA512(key, null)
        else -> null
    }

    private fun scopes(jwt: DecodedJWT): Set<String> {
        val found = LinkedHashSet<String>()
        for (name in listOf("scope", "scp")) {
            val claim = jwt.getClaim(name)
            claim.asString()?.let { found += it.split(' ').filter(String::isNotEmpty) }
            claim.asList(String::class.java)?.let { list -> list.forEach { found += it.split(' ').filter(String::isNotEmpty) } }
        }
        return found
    }

    companion object {
        val ALGORITHMS = setOf("RS256", "RS384", "RS512", "ES256", "ES384", "ES512")

        private const val CLOCK_SKEW_SECONDS = 60L
        private val ACCESS_TOKEN_USES = setOf("access_token", "access")
        private val ACCESS_TOKEN_TYPES = setOf("jwt", "at+jwt", "bearer")
    }
}
