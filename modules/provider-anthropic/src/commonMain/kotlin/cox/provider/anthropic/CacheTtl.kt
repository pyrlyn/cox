package cox.provider.anthropic

/** How long a cache entry written by a `cache_control` breakpoint lives (`providers.anthropic.cache_ttl`). */
public enum class CacheTtl(
    /** The value of `cache_control.ttl`. */
    public val wire: String,
) {
    /** The API default. */
    FIVE_MINUTES("5m"),

    /** For bursty sessions: the entry outlives a coffee break, and each write costs more. */
    ONE_HOUR("1h"),
    ;

    public companion object {
        /** The TTL a config value names, or `null` for anything else. */
        public fun parse(value: String): CacheTtl? = entries.firstOrNull { it.wire == value }
    }
}
