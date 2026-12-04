package cox.cli

import cox.config.parseToml
import cox.protocol.CoxJson
import cox.protocol.Provider
import cox.protocol.ProviderError
import cox.protocol.ProviderException
import cox.provider.testkit.Scenario
import cox.provider.testkit.Scripted
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.SerializationException

/**
 * `COX_PROVIDER=scripted` answers every call from the scenario `COX_SCENARIO` names, a path from where cox started;
 * nothing is sent anywhere. The archive's end-to-end tests run on it.
 */
internal fun double(
    environment: Map<String, String>,
    started: Path,
): Provider? {
    val name = environment["COX_PROVIDER"].orEmpty()
    return when {
        name.isEmpty() -> {
            null
        }

        name.equals(SCRIPTED, ignoreCase = true) -> {
            val scenario =
                environment["COX_SCENARIO"]
                    ?: throw ProviderException(
                        ProviderError.BadRequest("COX_SCENARIO is required when COX_PROVIDER=scripted"),
                    )
            Scripted(scenario(scenario, started))
        }

        else -> {
            throw ProviderException(ProviderError.Unsupported("COX_PROVIDER=$name"))
        }
    }
}

private const val SCRIPTED = "scripted"

private fun scenario(
    name: String,
    started: Path,
): Scenario {
    val path = if (Path(name).isAbsolute) Path(name) else Path(started, name)
    return try {
        val text = SystemFileSystem.source(path).buffered().use { it.readString() }
        CoxJson.decodeFromJsonElement(Scenario.serializer(), parseToml(text, path.toString()))
    } catch (e: IOException) {
        throw ProviderException(ProviderError.BadRequest("cannot read COX_SCENARIO $path: ${e.message}"), e)
    } catch (e: SerializationException) {
        throw ProviderException(ProviderError.BadRequest("COX_SCENARIO $path: ${e.message}"), e)
    }
}
