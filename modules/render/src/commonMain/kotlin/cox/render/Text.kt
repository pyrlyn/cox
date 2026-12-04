package cox.render

/** [this] cut into code points, each as a string, so a surrogate pair stays whole. */
internal fun String.codePointTexts(): List<String> {
    val out = ArrayList<String>(length)
    var i = 0
    while (i < length) {
        val pair = this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()
        val end = i + 1 + if (pair) 1 else 0
        out += substring(i, end)
        i = end
    }
    return out
}
