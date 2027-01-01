package cox.tools.web

private const val V4_BYTES = 4
private const val V6_BYTES = 16
private const val GROUP_BYTES = 2
private const val BYTE_BITS = 8
private const val BYTE_MASK = 0xff
private const val HEX = 16
private const val MAX_GROUP_DIGITS = 4
private const val MAX_OCTET_DIGITS = 3
private const val V6_GAP = "::"

// An address has one gap at most.
private const val MAX_HALVES = 2

/** An IPv4 or IPv6 address, as its bytes in network order. */
public class IpAddress private constructor(
    private val bytes: ByteArray,
) {
    /**
     * Whether the address is on the public internet. Everything else is refused: loopback, private, link-local (where
     * cloud machines keep their metadata service), carrier-grade NAT, multicast, documentation and reserved blocks. In
     * IPv6 only the global unicast block passes, and an IPv4 address inside an IPv6 one is judged as the IPv4 address.
     */
    public val isPublic: Boolean
        get() {
            val v4 = if (bytes.size == V4_BYTES) bytes else embeddedV4()
            return when {
                v4 != null -> NOT_PUBLIC_V4.none { it.covers(v4) }
                else -> GLOBAL_V6.covers(bytes) && NOT_PUBLIC_V6.none { it.covers(bytes) }
            }
        }

    /** The address's bytes, 4 or 16 of them, for the client that connects to it. */
    public fun toByteArray(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is IpAddress && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    override fun toString(): String =
        if (bytes.size == V4_BYTES) {
            bytes.joinToString(".") { (it.toInt() and BYTE_MASK).toString() }
        } else {
            bytes.asList().chunked(GROUP_BYTES).joinToString(":") { pair ->
                pair.fold(0) { all, byte -> (all shl BYTE_BITS) or (byte.toInt() and BYTE_MASK) }.toString(HEX)
            }
        }

    private fun embeddedV4(): ByteArray? =
        if (V4_IN_V6.any { it.covers(bytes) }) bytes.copyOfRange(V6_BYTES - V4_BYTES, V6_BYTES) else null

    /** A block of addresses in CIDR notation. */
    private class Block(
        text: String,
    ) {
        private val start = checkNotNull(parse(text.substringBefore('/'))).bytes
        private val bits = text.substringAfter('/').toInt()

        fun covers(address: ByteArray): Boolean =
            address.size == start.size && (0 until bits).all { bit(address, it) == bit(start, it) }

        private fun bit(
            address: ByteArray,
            at: Int,
        ): Int = (address[at / BYTE_BITS].toInt() shr (BYTE_BITS - 1 - at % BYTE_BITS)) and 1
    }

    public companion object {
        private val NOT_PUBLIC_V4 =
            listOf(
                "0.0.0.0/8",
                "10.0.0.0/8",
                "100.64.0.0/10",
                "127.0.0.0/8",
                // Azure serves machine settings from this one address of its public range.
                "168.63.129.16/32",
                "169.254.0.0/16",
                "172.16.0.0/12",
                "192.0.0.0/24",
                "192.0.2.0/24",
                "192.168.0.0/16",
                "198.18.0.0/15",
                "198.51.100.0/24",
                "203.0.113.0/24",
                "224.0.0.0/4",
                "240.0.0.0/4",
            ).map(::Block)

        private val GLOBAL_V6 = Block("2000::/3")

        private val NOT_PUBLIC_V6 =
            listOf(
                // Protocol assignments; Teredo is among them and tunnels to an IPv4 address.
                "2001::/23",
                "2001:db8::/32",
                // 6to4, which tunnels to an IPv4 address too.
                "2002::/16",
                "3fff::/20",
            ).map(::Block)

        // IPv4-mapped addresses, and NAT64, which a network without IPv4 answers every IPv4 name with.
        private val V4_IN_V6 = listOf("::ffff:0:0/96", "64:ff9b::/96").map(::Block)

        /** The address of [bytes], 4 or 16 in network order. */
        public fun of(bytes: ByteArray): IpAddress {
            require(bytes.size == V4_BYTES || bytes.size == V6_BYTES) { "an address has 4 or 16 bytes" }
            return IpAddress(bytes.copyOf())
        }

        /**
         * [text] as an address, or `null`. An IPv4 address is four decimal numbers without leading zeros: the older
         * spellings (`127.1`, `0x7f000001`) are read differently by different systems.
         */
        public fun parse(text: String): IpAddress? = (if (':' in text) v6(text) else v4(text))?.let(::IpAddress)

        private fun v4(text: String): ByteArray? {
            val octets = text.split('.').map { octet(it) }
            return if (octets.size == V4_BYTES && null !in octets) octets.filterNotNull().toByteArray() else null
        }

        private fun octet(text: String): Byte? =
            text
                .takeIf { it.length in 1..MAX_OCTET_DIGITS && it.all { c -> c in '0'..'9' } }
                ?.takeIf { it.length == 1 || it[0] != '0' }
                ?.toInt()
                ?.takeIf { it <= BYTE_MASK }
                ?.toByte()

        private fun v6(text: String): ByteArray? {
            val halves = text.split(V6_GAP).map(::groups)
            val head = halves.first()
            val tail = halves.last()
            return when {
                head == null || tail == null || halves.size > MAX_HALVES -> null

                halves.size == 1 -> head.takeIf { it.size == V6_BYTES }

                // The gap stands for at least one group of zeros.
                head.size + tail.size > V6_BYTES - GROUP_BYTES -> null

                else -> head + ByteArray(V6_BYTES - head.size - tail.size) + tail
            }
        }

        // The bytes of one side of the gap; the last group may be an IPv4 address.
        private fun groups(text: String): ByteArray? {
            if (text.isEmpty()) return ByteArray(0)
            val parts = text.split(':')
            val read =
                parts.mapIndexed { at, part ->
                    if (at == parts.lastIndex &&
                        '.' in part
                    ) {
                        v4(part)
                    } else {
                        group(part)
                    }
                }
            return if (null in read) null else read.filterNotNull().fold(ByteArray(0)) { all, part -> all + part }
        }

        private fun group(text: String): ByteArray? =
            text
                .takeIf {
                    it.length in 1..MAX_GROUP_DIGITS &&
                        it.all { c -> c in '0'..'9' || c.lowercaseChar() in 'a'..'f' }
                }?.toInt(HEX)
                ?.let { byteArrayOf((it shr BYTE_BITS).toByte(), it.toByte()) }
    }
}
