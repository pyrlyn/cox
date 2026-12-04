package cox.mcp

// RFC 3492 punycode, encode only: a URL elicitation shows a non-ASCII host the way a browser's address bar would,
// as `xn--` labels, so a Cyrillic look-alike cannot pass for a Latin name.

private const val BASE = 36
private const val T_MIN = 1
private const val T_MAX = 26
private const val SKEW = 38
private const val DAMP = 700
private const val INITIAL_BIAS = 72
private const val INITIAL_N = 128
private const val LETTERS = 26

private const val SURROGATE_HIGH = 0xD800
private const val SURROGATE_LOW = 0xDC00
private const val SURROGATE_BITS = 10
private const val SUPPLEMENTARY = 0x10000
private const val SURROGATE_PAIR = 2

// RFC 3492 halves the delta after the first point and when it checks for the end of adaptation.
private const val HALVE = 2

/** The punycode of [label] without the `xn--` prefix. */
internal fun punycode(label: String): String {
    val points = codePoints(label)
    val out = StringBuilder()
    points.filter { it < INITIAL_N }.forEach { out.append(it.toChar()) }
    val basic = out.length
    if (basic > 0) out.append('-')
    var state = Coder(n = INITIAL_N, delta = 0, bias = INITIAL_BIAS, handled = basic)
    while (state.handled < points.size) state = state.round(points, basic, out)
    return out.toString()
}

private data class Coder(
    val n: Int,
    val delta: Int,
    val bias: Int,
    val handled: Int,
) {
    /** One pass of the main loop: encode every code point equal to the smallest one not yet handled. */
    fun round(
        points: List<Int>,
        basic: Int,
        out: StringBuilder,
    ): Coder {
        val next = points.filter { it >= n }.min()
        var delta = delta + (next - n) * (handled + 1)
        var bias = bias
        var handled = handled
        for (point in points) {
            if (point < next) delta++
            if (point == next) {
                writeDelta(delta, bias, out)
                bias = adapt(delta, handled + 1, handled == basic)
                delta = 0
                handled++
            }
        }
        return Coder(next + 1, delta + 1, bias, handled)
    }
}

private fun writeDelta(
    delta: Int,
    bias: Int,
    out: StringBuilder,
) {
    var q = delta
    var k = BASE
    while (true) {
        val t = (k - bias).coerceIn(T_MIN, T_MAX)
        if (q < t) break
        out.append(digit(t + (q - t) % (BASE - t)))
        q = (q - t) / (BASE - t)
        k += BASE
    }
    out.append(digit(q))
}

private fun adapt(
    delta: Int,
    points: Int,
    first: Boolean,
): Int {
    var d = if (first) delta / DAMP else delta / HALVE
    d += d / points
    var k = 0
    while (d > (BASE - T_MIN) * T_MAX / HALVE) {
        d /= BASE - T_MIN
        k += BASE
    }
    return k + (BASE - T_MIN + 1) * d / (d + SKEW)
}

private fun digit(value: Int): Char = if (value < LETTERS) 'a' + value else '0' + (value - LETTERS)

/** Unicode code points of [text], surrogate pairs joined. */
private fun codePoints(text: String): List<Int> {
    val points = mutableListOf<Int>()
    var at = 0
    while (at < text.length) {
        val high = text[at]
        val low = text.getOrNull(at + 1)
        if (high.isHighSurrogate() && low != null && low.isLowSurrogate()) {
            points += ((high.code - SURROGATE_HIGH) shl SURROGATE_BITS) + (low.code - SURROGATE_LOW) + SUPPLEMENTARY
            at += SURROGATE_PAIR
        } else {
            points += high.code
            at++
        }
    }
    return points
}
