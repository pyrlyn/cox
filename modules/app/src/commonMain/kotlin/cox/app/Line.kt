package cox.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One line on the app-server wire, either direction, tagged by `type`. */
@Serializable
public sealed interface Line {
    /** The protocol version the line carries. */
    public val v: UInt

    /** A client's call; [id] pairs it with its response. */
    @Serializable
    @SerialName("request")
    public data class Request(
        override val v: UInt,
        public val id: ULong,
        public val call: Call,
    ) : Line

    /** The answer to request [id]; id 0 answers a line that was not a request. */
    @Serializable
    @SerialName("response")
    public data class Response(
        override val v: UInt,
        public val id: ULong,
        public val outcome: Outcome,
    ) : Line

    @Serializable
    @SerialName("notification")
    public data class Notification(
        override val v: UInt,
        public val event: ServerEvent,
    ) : Line
}
