package cox.app

internal const val REQUEST_ID: ULong = 7u

internal fun requestLine(call: Call): Line = Line.Request(WIRE_VERSION, REQUEST_ID, call)

internal fun replyLine(reply: Reply): Line = Line.Response(WIRE_VERSION, REQUEST_ID, Outcome.Ok(reply))

internal fun eventLine(event: ServerEvent): Line = Line.Notification(WIRE_VERSION, event)
