package cox.telemetry

import cox.protocol.TelemetryConfig
import cox.provider.Header

/** Where spans go and what they are sent with. */
public class OtlpTarget internal constructor(
    /** The whole URL of the traces signal. */
    public val url: String,
    /** The collector's own headers; every one is treated as a credential. */
    public val headers: List<Header>,
    /** Who sends the spans: `service.name`, `service.version` and what the user's environment adds. */
    public val resource: Map<String, String>,
)

/**
 * What the config and the environment say about exporting: a [target], or none and, when the user asked for an export
 * that cannot work, the [warning] to show. A warning names the setting and never repeats its value, since a URL or a
 * header can hold a key.
 */
public class OtlpSetup internal constructor(
    public val target: OtlpTarget?,
    public val warning: String?,
) {
    public companion object {
        /** The standard variables read here. None of them turns the export on by itself. */
        public val VARIABLES: List<String> =
            listOf(
                DISABLED,
                TRACES_ENDPOINT,
                ENDPOINT,
                TRACES_HEADERS,
                HEADERS,
                SERVICE_NAME,
                RESOURCE_ATTRIBUTES,
            )

        /**
         * Nothing is sent unless `telemetry.otel` is on and an endpoint is set: `telemetry.endpoint`, else the
         * standard variables. There is no default endpoint, and a variable set for another program is not enough.
         */
        public fun of(
            config: TelemetryConfig,
            environment: Map<String, String>,
        ): OtlpSetup {
            val set = environment.filterValues { it.isNotBlank() }
            if (!config.otel || set[DISABLED].equals("true", ignoreCase = true)) return OtlpSetup(null, null)
            val url = url(config.endpoint.trim(), set)
            val headers = headers(set[TRACES_HEADERS] ?: set[HEADERS].orEmpty())
            val added = pairs(set[RESOURCE_ATTRIBUTES].orEmpty())
            return when {
                url == null -> refused(NO_ENDPOINT)
                !USABLE.matches(url) -> refused(BAD_ENDPOINT)
                headers == null -> refused(BAD_HEADERS)
                added == null -> OtlpSetup(OtlpTarget(url, headers, resource(set, emptyMap())), BAD_RESOURCE)
                else -> OtlpSetup(OtlpTarget(url, headers, resource(set, added)), null)
            }
        }

        // The archive's order: cox's own name, then the attributes, then the variable made for the name.
        private fun resource(
            environment: Map<String, String>,
            added: Map<String, String>,
        ): Map<String, String> =
            mapOf("service.name" to SERVICE) + added + mapOf("service.version" to COX_VERSION) +
                listOfNotNull(environment[SERVICE_NAME]?.let { "service.name" to it.trim() })

        // The variable of one signal is the whole URL; the other two are a base the signal's path goes under.
        private fun url(
            configured: String,
            environment: Map<String, String>,
        ): String? =
            when {
                configured.isNotEmpty() -> signal(configured)
                else -> environment[TRACES_ENDPOINT]?.trim() ?: environment[ENDPOINT]?.trim()?.let(::signal)
            }

        private fun signal(base: String): String = base.trimEnd('/') + TRACES_PATH

        private fun headers(text: String): List<Header>? {
            val pairs = pairs(text) ?: return null
            val fine = pairs.all { (name, value) -> TOKEN.matches(name) && value.all { it in ' '..'~' } }
            return if (fine) pairs.map { (name, value) -> Header(name, value, sensitive = true) } else null
        }

        private fun refused(why: String): OtlpSetup = OtlpSetup(null, "telemetry is off: $why")

        private const val DISABLED = "OTEL_SDK_DISABLED"
        private const val TRACES_ENDPOINT = "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT"
        private const val ENDPOINT = "OTEL_EXPORTER_OTLP_ENDPOINT"
        private const val TRACES_HEADERS = "OTEL_EXPORTER_OTLP_TRACES_HEADERS"
        private const val HEADERS = "OTEL_EXPORTER_OTLP_HEADERS"
        private const val SERVICE_NAME = "OTEL_SERVICE_NAME"
        private const val RESOURCE_ATTRIBUTES = "OTEL_RESOURCE_ATTRIBUTES"

        private const val SERVICE = "cox"
        private const val TRACES_PATH = "/v1/traces"

        private const val NO_ENDPOINT =
            "telemetry.otel is on and no endpoint is set; set telemetry.endpoint or $ENDPOINT"
        private const val BAD_ENDPOINT = "the endpoint must be an http or https URL with no user name or query in it"
        private const val BAD_HEADERS = "$HEADERS is not a list of name=value pairs"
        private const val BAD_RESOURCE = "$RESOURCE_ATTRIBUTES is not a list of name=value pairs and is ignored"

        // A user name or a key inside the URL would end up in every log between here and the collector.
        private val USABLE = Regex("""https?://[^\s/?#@]+(/[^\s?#]*)?""", RegexOption.IGNORE_CASE)
        private val TOKEN = Regex("""[A-Za-z0-9!#$%&'*+.^_`|~-]+""")
    }
}

/** `name=value,name=value` with percent-encoded values, as OpenTelemetry's variables write a list; `null` when not. */
internal fun pairs(text: String): Map<String, String>? {
    val found = LinkedHashMap<String, String>()
    for (entry in text.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        val name = entry.substringBefore('=').trim()
        val value = if ('=' in entry) decoded(entry.substringAfter('=').trim()) else null
        if (name.isEmpty() || value == null) return null
        found[name] = value
    }
    return found
}

private fun decoded(text: String): String? {
    val runs = text.split('%')
    val bytes = runs.first().encodeToByteArray().toMutableList()
    for (run in runs.drop(1)) {
        val code = run.take(ESCAPE_DIGITS)
        if (!ESCAPE.matches(code)) return null
        bytes += code.toInt(HEX).toByte()
        bytes += run.drop(ESCAPE_DIGITS).encodeToByteArray().toList()
    }
    return bytes.toByteArray().decodeToString()
}

private const val HEX = 16
private const val ESCAPE_DIGITS = 2
private val ESCAPE = Regex("[0-9A-Fa-f]{2}")
