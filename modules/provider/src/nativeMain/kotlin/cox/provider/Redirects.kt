package cox.provider

import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom

// The statuses that send the client on; a 300 or a 304 is an answer, not a hop.
private val HOPS =
    with(HttpStatusCode) {
        setOf(MovedPermanently, Found, SeeOther, TemporaryRedirect, PermanentRedirect).map { it.value }.toSet()
    }

/** The `Location` of a reply that redirects, or `null` for any other reply. */
public val HttpReply.redirectLocation: String? get() = headers["location"]?.takeIf { status in HOPS }

/**
 * Where a redirect's `Location` leads from [from]: an absolute one as written, a relative one resolved against [from]
 * as Ktor's own redirect handling does (the query of [from] dropped first), so a caller over a transport that does not
 * follow redirects can check each hop before it is made.
 */
public fun redirectTarget(
    from: String,
    location: String,
): String =
    URLBuilder(from)
        .apply {
            parameters.clear()
            fragment = ""
            takeFrom(location)
        }.buildString()
