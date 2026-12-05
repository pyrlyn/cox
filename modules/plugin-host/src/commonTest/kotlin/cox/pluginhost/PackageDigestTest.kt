package cox.pluginhost

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class PackageDigestTest {
    // Paths whose UTF-8 order differs from UTF-16 order (U+FF5E against an emoji) and from a per-component order
    // (`a.b` against `a/b`), so the drift check pins the sort as well as the framing.
    private val tree =
        mapOf(
            "plugin.toml" to "api = 1\nid = \"demo\"\nversion = \"0.1.0\"\nname = \"Demo\"\nwasm = \"plugin.wasm\"\n",
            "plugin.wasm" to "\u0000asm\u0001\u0000\u0000\u0000",
            "a.b" to "dot",
            "a/b" to "slash",
            "bin/tool" to "#!/bin/sh\n",
            "～.txt" to "fullwidth tilde",
            "😀.txt" to "emoji",
            "empty" to "",
        ).mapValues { it.value.encodeToByteArray() }

    /**
     * The drift check: the digest the archive's `package_digest` gives this tree, computed by a byte-for-byte
     * reimplementation of it (SHA-256 over path, NUL, u64 big-endian length and bytes, paths in UTF-8 byte order) in
     * Python's `hashlib`. A grant approved by the archive keys this digest, so a change here re-asks every user.
     */
    @Test
    fun theDigestIsTheArchives() {
        assertEquals(
            "332ff1cb5dbb3f2adad34483aa25fa8095561e8afd614d7dadd0a74716aafd83",
            packageDigestOf(tree.keys) { tree.getValue(it) },
        )
    }

    @Test
    fun anEmptyPackageDigestsToTheEmptyHash() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            packageDigestOf(emptyList()) { error("nothing to read") },
        )
    }

    /** Ported from `digest_changes_when_any_file_changes`. */
    @Test
    fun anyChangedByteChangesTheDigestAndTheOrderOfTheListDoesNot() {
        val first = packageDigestOf(tree.keys) { tree.getValue(it) }

        assertEquals(first, packageDigestOf(tree.keys.reversed()) { tree.getValue(it) }, "stable for the same tree")
        val changed = tree + ("bin/tool" to "#!/bin/bash\n".encodeToByteArray())
        assertNotEquals(first, packageDigestOf(changed.keys) { changed.getValue(it) })
    }

    @Test
    fun theLinkDigestIsTheArchivesFixedValue() {
        assertEquals("bd258a1a1d51e8c5f34adbb450ab357c3188e68c8e69fa74b57559c50afa65b2", LINK_DIGEST)
        assertEquals("bd258a1a1d51", shortDigest(LINK_DIGEST))
    }
}
