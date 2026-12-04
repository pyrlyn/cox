package cox.session

import cox.mcp.CredentialException
import cox.mcp.Secrets
import cox.mcp.Status
import cox.mcp.status
import cox.protocol.Config
import cox.protocol.McpServerConfig
import cox.protocol.Providers
import cox.provider.Credentials
import cox.sandbox.HostOs
import cox.sandbox.HostProbe
import cox.sandbox.backend

// The `cox doctor` rows a desktop first-run checklist would show too: the code tier's key, the sandbox backend and
// the MCP servers. Here and not in the command line because the two surfaces must never disagree.

/** One doctor row: [status] is `ok`, `warn` or `fail`; [fix] is empty for `ok`. */
public data class CheckResult(
    val check: String,
    val status: String,
    val detail: String,
    val fix: String = "",
) {
    public companion object {
        public const val OK: String = "ok"
        public const val WARN: String = "warn"
        public const val FAIL: String = "fail"

        public fun ok(
            check: String,
            detail: String,
        ): CheckResult = CheckResult(check, OK, detail)

        public fun warn(
            check: String,
            detail: String,
            fix: String,
        ): CheckResult = CheckResult(check, WARN, detail, fix)

        public fun fail(
            check: String,
            detail: String,
            fix: String,
        ): CheckResult = CheckResult(check, FAIL, detail, fix)
    }
}

private const val API_KEYS = "API keys"

// A missing key fails only where the section cannot work without one; an OpenAI-shaped section runs keyless against a
// local server.
private val KEY_REQUIRED = setOf(Providers.ANTHROPIC, Providers.TYPESAFE)

/**
 * The key the code tier's provider needs, looked up through [credentials] exactly as the provider will, so doctor and
 * the session never disagree about whether a key exists.
 */
public fun checkApiKeys(
    config: Config,
    credentials: Credentials,
): CheckResult {
    val section = config.tiers.code.provider
    val envVar = config.providers.section(section)?.apiKeyEnv
    return when {
        envVar == null -> {
            CheckResult.fail(
                API_KEYS,
                "tiers.code.provider `$section` has no [providers.$section] section",
                "add [providers.$section] or point tiers.code.provider at a configured provider",
            )
        }

        envVar.isEmpty() -> {
            CheckResult.ok(API_KEYS, "the code tier's provider needs no key")
        }

        credentials.find(envVar, section) != null -> {
            CheckResult.ok(API_KEYS, "$section key found")
        }

        else -> {
            missingKey(section, envVar)
        }
    }
}

private fun missingKey(
    section: String,
    envVar: String,
): CheckResult {
    val detail = "$envVar is not set and keyring entry 'cox/$section' not found"
    val fix =
        "set $envVar or run `security add-generic-password -s cox -a $section -w` (macOS) or your " +
            "platform's keyring equivalent"
    return if (section in KEY_REQUIRED) {
        CheckResult.fail(API_KEYS, detail, fix)
    } else {
        CheckResult.warn(API_KEYS, "$detail; requests go out without a key", fix)
    }
}

/** The backend that will confine shell commands, or a warning that nothing will. */
public fun checkSandbox(
    host: HostProbe,
    config: Config,
): CheckResult {
    val found = backend(host, config.sandbox.linuxBackend)
    return if (found != null) {
        CheckResult.ok("sandbox", found.id)
    } else {
        val fix =
            when (host.os) {
                HostOs.MACOS -> "sandbox-exec is part of macOS; check your installation"
                HostOs.LINUX -> "install bubblewrap: apt install bubblewrap (Debian/Ubuntu) or equivalent"
                else -> "sandbox is not supported on this platform"
            }
        CheckResult.warn("sandbox", "none: shell commands run unconfined", fix)
    }
}

/** One row naming every stdio server configured with `sandbox = false`: the wrap has no other visible signal. */
public fun checkMcpSandbox(servers: Map<String, McpServerConfig>): CheckResult {
    val bare = servers.filter { (_, server) -> server.command != null && !server.sandbox }.keys.sorted()
    return if (bare.isEmpty()) {
        CheckResult.ok("mcp sandbox", "every stdio server is sandboxed")
    } else {
        CheckResult.warn(
            "mcp sandbox",
            "unsandboxed by config: ${bare.joinToString(", ")}",
            "sandbox = false was set on purpose; drop it to re-enable the wrap",
        )
    }
}

/** `mcp auth <name>`: `none` is fine, the server may not ask for a login at all; only an expired token warns. */
public suspend fun checkMcpAuth(
    name: String,
    secrets: Secrets,
    now: Long,
): CheckResult {
    val check = "mcp auth $name"
    val login = "run `cox mcp login $name`"
    return try {
        val found = status(secrets.store(name).load(), now)
        if (found == Status.Expired) CheckResult.warn(check, "$found", login) else CheckResult.ok(check, "$found")
    } catch (e: CredentialException) {
        CheckResult.warn(check, "keyring: ${e.message}", "$login once the keyring is available")
    }
}
