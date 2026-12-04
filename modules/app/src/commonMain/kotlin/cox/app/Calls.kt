package cox.app

/** Answers each request line: the workspace calls from [app], the session calls from what [held] holds. */
internal class Calls(
    private val app: AppCore,
    private val mode: ServeMode,
    private val held: Held,
) {
    /** The id and outcome of one line. A line that is not a request gets id 0: unpaired, but the client sees why. */
    suspend fun respond(text: String): Pair<ULong, Outcome> =
        try {
            when (val line = decode(text)) {
                is Line.Request -> line.id to call(line.call)
                else -> NO_ID to Outcome.Err("the server reads only requests")
            }
        } catch (e: WireException) {
            NO_ID to Outcome.Err(e.message.orEmpty())
        }

    private suspend fun call(call: Call): Outcome {
        if (refuses(call)) return Outcome.Err("this worker serves one session")
        return try {
            Outcome.Ok(answer(call))
        } catch (e: AppException) {
            Outcome.Err(e.message.orEmpty())
        }
    }

    /**
     * A worker's one session is its supervisor's routing unit: a second session there would share the worker's
     * process lock. Resuming the held id is not a second session; [open] turns it into an attach.
     */
    private fun refuses(call: Call): Boolean =
        call is Call.Open && mode == ServeMode.WORKER && held.ids.isNotEmpty() && call.resume !in held.ids

    private suspend fun answer(call: Call): Reply =
        when (call) {
            Call.Hello -> Reply.Hello(app.info)
            is Call.Projects -> Reply.Projects(app.projects(call.limit))
            is Call.Sessions -> Reply.Sessions(app.sessions(call.project, call.limit))
            is Call.Search -> Reply.Search(app.search(call.query, call.limit))
            Call.Inbox -> Reply.Inbox(app.inbox())
            is Call.Open -> open(call)
            is Call.Attach -> held.attach(call.session)
            is Call.Close -> Reply.Closed.also { held.close(call.session) }
            is Call.End -> Reply.Closed.also { held.end(call.session) }
            else -> session(call)
        }

    /** A second open of a held id would build a second session on one rollout, so it attaches to the first. */
    private suspend fun open(call: Call.Open): Reply {
        val resume = call.resume
        return if (resume != null && resume in held.ids) {
            held.attach(resume)
        } else {
            held.opened(app.open(call.cwd, resume, call.theme))
        }
    }

    private suspend fun session(call: Call): Reply =
        when (call) {
            is Call.Send -> Reply.Sent(held.live(call.session).send(call.intent)?.let(held::adopt))
            is Call.Snapshot -> Reply.Snapshot(held.live(call.session).snapshot())
            is Call.Expand -> Reply.Expand(held.live(call.session).output(call.archive))
            is Call.Complete -> Reply.Complete(held.live(call.session).complete(call.token, count(call.limit)))
            is Call.Changes -> Reply.Changes(held.live(call.session).changes())
            is Call.Plan -> Reply.Plan(held.live(call.session).plan())
            else -> plugins(call)
        }

    private suspend fun plugins(call: Call): Reply =
        when (call) {
            is Call.PluginAction -> {
                Reply.Acted(held.live(call.session).plugins.action(call.id))
            }

            is Call.Canvases -> {
                Reply.Canvases(held.live(call.session).plugins.canvases())
            }

            is Call.ShowCanvas -> {
                Reply.Shown.also { held.live(call.session).plugins.show(call.plugin, call.widthPt, call.heightPt) }
            }

            is Call.HideCanvas -> {
                Reply.Shown.also { held.live(call.session).plugins.hide(call.plugin) }
            }

            is Call.CanvasSelect -> {
                Reply.CanvasAttach(held.live(call.session).plugins.select(call.plugin, call.frame, call.value))
            }

            else -> {
                error("every call is answered above: $call")
            }
        }

    private companion object {
        const val NO_ID: ULong = 0u

        fun count(limit: UInt): Int = limit.coerceAtMost(Int.MAX_VALUE.toUInt()).toInt()
    }
}
