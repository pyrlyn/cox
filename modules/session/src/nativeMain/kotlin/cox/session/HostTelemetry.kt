package cox.session

import cox.telemetry.OtlpSetup
import process.envVars

/** The standard OpenTelemetry variables of this process, and no other one. */
internal fun hostTelemetry(): TelemetryParts =
    TelemetryParts(envVars().filter { it.first in OtlpSetup.VARIABLES }.associate { it.first to it.second })
