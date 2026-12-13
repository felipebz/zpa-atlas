//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*

/** The host names the server always accepts. */
val LOCAL_HOSTS = listOf("localhost", "127.0.0.1", "[::1]")

/** The host names the server accepts: [LOCAL_HOSTS], [allowedHosts] and the host of [AuthSettings.publicUrl]. */
fun acceptedHosts(allowedHosts: List<String>, auth: AuthSettings?): List<String> =
    (LOCAL_HOSTS + allowedHosts + listOfNotNull(auth?.publicHost)).distinct()

private class AllowedHostsConfig {
    var hosts: List<String> = LOCAL_HOSTS
    var health: String = "/health"
}

/**
 * Refuses with 403 a request whose `Host` names none of [AllowedHostsConfig.hosts], against DNS rebinding: a page of
 * another site whose name is made to point at this server must not read it. The health probe stays open to any name,
 * as an orchestrator probes it at the server's address.
 */
private val AllowedHosts = createApplicationPlugin("AllowedHosts", ::AllowedHostsConfig) {
    val hosts = pluginConfig.hosts.map { it.lowercase() }.toSet()
    val health = pluginConfig.health
    onCall { call ->
        if (call.request.path() == health) return@onCall
        val name = call.request.headers[HttpHeaders.Host]?.let(::headerHost) ?: hostName(call.request.host())
        if (name.lowercase() !in hosts) call.respondJson(ApiError("Unknown host"), HttpStatusCode.Forbidden)
    }
}

/** The name in a `Host` header, without its port: `[::1]:8080` is `[::1]`. */
private fun headerHost(header: String): String =
    if (header.startsWith("[")) header.substringBefore("]") + "]" else header.substringBefore(':')

/** A host as the hosts are listed: an IPv6 address in brackets, as a `Host` header has it. */
private fun hostName(host: String): String = if (':' in host && !host.startsWith("[")) "[$host]" else host

/** Installs the `Host` check of [AllowedHosts] for [hosts], leaving `/health` under [basePath] open. */
internal fun Application.allowedHosts(hosts: List<String>, basePath: BasePath) {
    install(AllowedHosts) {
        this.hosts = hosts
        health = basePath.of("/health")
    }
}
