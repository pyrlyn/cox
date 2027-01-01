package cox.telemetry

import cox.protocol.TelemetryConfig
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SECRET = "s3cr3t"
private const val BASE = "http://localhost:4318"

class OtlpSetupTest {
    private fun setup(
        endpoint: String = BASE,
        vararg environment: Pair<String, String>,
    ): OtlpSetup = OtlpSetup.of(TelemetryConfig(otel = true, endpoint = endpoint), mapOf(*environment))

    @Test
    fun nothingIsExportedByDefaultNorByAVariableAlone() {
        val variables = mapOf("OTEL_EXPORTER_OTLP_ENDPOINT" to BASE)
        listOf(TelemetryConfig(), TelemetryConfig(endpoint = BASE)).forEach { config ->
            val setup = OtlpSetup.of(config, variables)
            assertNull(setup.target, "$config")
            assertNull(setup.warning, "$config")
        }
        assertNull(setup(environment = arrayOf("OTEL_SDK_DISABLED" to "true")).target)
    }

    @Test
    fun turnedOnWithNoEndpointWarnsAndExportsNothing() {
        val setup = setup(endpoint = "")
        assertNull(setup.target)
        assertContains(assertNotNull(setup.warning), "telemetry.endpoint")
    }

    @Test
    fun theSignalsPathGoesUnderTheBaseAndNotUnderTheSignalsOwnVariable() {
        assertEquals("$BASE/v1/traces", setup("$BASE/").target?.url)
        assertEquals("https://ingest.example/otel/v1/traces", setup("https://ingest.example/otel").target?.url)
        val base = "OTEL_EXPORTER_OTLP_ENDPOINT" to "https://base.example/"
        val traces = "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT" to "https://traces.example/in"
        assertEquals("https://base.example/v1/traces", setup("", base).target?.url)
        assertEquals("https://traces.example/in", setup("", base, traces).target?.url)
        assertEquals("$BASE/v1/traces", setup(BASE, base, traces).target?.url, "the config wins")
    }

    @Test
    fun anEndpointThatCannotWorkIsRefusedWithoutRepeatingIt() {
        listOf(
            "localhost:4318",
            "ftp://$SECRET.example",
            "https://user:$SECRET@collector.example",
            "https://collector.example/x?key=$SECRET",
            "https://collector example",
        ).forEach { endpoint ->
            val setup = setup(endpoint)
            assertNull(setup.target, endpoint)
            val warning = assertNotNull(setup.warning, endpoint)
            assertFalse(SECRET in warning || endpoint in warning, warning)
        }
    }

    @Test
    fun theHeadersAreCredentials() {
        val both = "OTEL_EXPORTER_OTLP_HEADERS" to "authorization=Bearer%20$SECRET, x-team = a=b"
        val target = assertNotNull(setup(environment = arrayOf(both)).target)
        val headers = target.headers.associate { it.name to it.value }
        assertEquals(mapOf("authorization" to "Bearer $SECRET", "x-team" to "a=b"), headers)
        assertTrue(target.headers.all { it.sensitive && SECRET !in it.toString() })
        val own = "OTEL_EXPORTER_OTLP_TRACES_HEADERS" to "x-traces=1"
        assertEquals(listOf("x-traces"), setup(environment = arrayOf(both, own)).target?.headers?.map { it.name })
    }

    @Test
    fun headersThatCannotBeSentAreRefusedWithoutRepeatingThem() {
        listOf(SECRET, "=$SECRET", "a b=$SECRET", "a=$SECRET%0d%0ax", "a=$SECRET%2", "a=$SECRET%zz").forEach { text ->
            val setup = setup(environment = arrayOf("OTEL_EXPORTER_OTLP_HEADERS" to text))
            assertNull(setup.target, text)
            assertFalse(SECRET in assertNotNull(setup.warning, text))
        }
    }

    // The archive's `telemetry_resource_service_name_precedence`.
    @Test
    fun theServiceNameComesFromItsVariableThenTheAttributesThenCox() {
        listOf(
            Triple("deployment.environment=test", "", "cox"),
            Triple("service.name=from-attributes,deployment.environment=test", "", "from-attributes"),
            Triple("service.name=from-attributes,deployment.environment=test", "from-service", "from-service"),
        ).forEach { (attributes, service, expected) ->
            val variables = arrayOf("OTEL_RESOURCE_ATTRIBUTES" to attributes, "OTEL_SERVICE_NAME" to service)
            val resource = assertNotNull(setup(environment = variables).target).resource
            assertEquals(expected, resource["service.name"])
            assertEquals("test", resource["deployment.environment"])
            assertEquals(COX_VERSION, resource["service.version"])
        }
    }

    @Test
    fun brokenResourceAttributesAreIgnoredWithAWarning() {
        val setup = setup(environment = arrayOf("OTEL_RESOURCE_ATTRIBUTES" to "no-value"))
        assertEquals(mapOf("service.name" to "cox", "service.version" to COX_VERSION), setup.target?.resource)
        assertContains(assertNotNull(setup.warning), "OTEL_RESOURCE_ATTRIBUTES")
    }

    @Test
    fun percentEncodedTextKeepsItsCharacters() {
        assertEquals(mapOf("a" to "é 😀,="), pairs("a=%C3%A9%20😀%2C%3D"))
    }
}
