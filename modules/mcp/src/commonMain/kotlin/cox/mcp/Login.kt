package cox.mcp

/**
 * The browser login for the HTTP server at [url], outside any session, so that a headless start never has to:
 * [prompt] receives the URL to open and the token lands in [store]. A failure is an [AuthException] or a
 * [CredentialException].
 */
public suspend fun login(
    url: String,
    store: CredentialStore,
    prompt: Prompt,
    platform: McpPlatform,
) {
    OAuth(platform.http, platform.clock).login(url, store, null, prompt, platform.redirects)
}
