package cox.provider

import cox.protocol.Content

/** What a microcompacted block says to the model on every wire: the summary, and the id it can expand. */
public fun Content.Pointer.wireText(): String = "[archived: $summary; expand ${archive.id}]"
