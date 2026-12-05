package cox.pluginhost

import fs.createDirAll
import fs.symlink
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Ported from the archive's `discover.rs` tests.
class DiscoveryTest {
    @Test
    fun theDigestOnDiskIsTheFrameOverRegularFilesOnly() =
        scratch { root ->
            write(root, MANIFEST_FILE, DEMO_MANIFEST)
            write(root, "nested/plugin.wasm", "one")
            val first = packageDigest(root)
            assertEquals(
                packageDigestOf(listOf(MANIFEST_FILE, "nested/plugin.wasm")) {
                    if (it == MANIFEST_FILE) DEMO_MANIFEST.encodeToByteArray() else "one".encodeToByteArray()
                },
                first,
            )

            symlink(Path("nested/plugin.wasm"), Path("$root/link.wasm"))
            symlink(Path("nested"), Path("$root/linked-dir"))
            assertEquals(first, packageDigest(root), "a link is not part of the package")

            write(root, "nested/plugin.wasm", "two")
            assertTrue(first != packageDigest(root), "a changed byte must change the digest")
        }

    @Test
    fun aUserPluginShadowsAProjectPluginWithANotice() =
        scratch { root ->
            val home = "$root/home"
            val repo = "$root/repo"
            write(home, "plugins/demo/current", "abc123456789")
            write(home, "plugins/demo/versions/abc123456789/plugin.toml", DEMO_MANIFEST)
            write(home, "plugins/demo/versions/abc123456789/plugin.wasm", "user")
            write(repo, ".cox/plugins/demo/plugin.toml", DEMO_MANIFEST)

            val found = discover(home, repo)

            val plugin = found.plugins.single()
            assertEquals(PluginSource.USER, plugin.source)
            assertIs<PackageState.Loaded>(plugin.state)
            assertEquals(listOf("project plugin \"demo\" is shadowed by the user plugin of the same id"), found.notices)
        }

    @Test
    fun aMalformedManifestOrAMissingCurrentIsListedAsSkipped() =
        scratch { root ->
            write(root, ".cox/plugins/bad/plugin.toml", "id = \"bad\"\nnot_a_field = true\n")
            createDirAll(Path("$root/plugins/broken"))
            write(root, "plugins/empty/current", "\n")

            val found = discover(root, root)

            assertEquals(listOf("bad", "broken", "empty"), found.plugins.map { it.id })
            val reasons = found.plugins.map { assertIs<PackageState.Skipped>(it.state).reason }
            assertTrue(reasons[0].isNotEmpty())
            assertTrue(reasons[1].startsWith("cannot read $root/plugins/broken/current: "), reasons[1])
            assertEquals("$root/plugins/empty/current is empty", reasons[2])
        }

    @Test
    fun dotDirectoriesFilesAndLinksAreNotPlugins() =
        scratch { root ->
            write(root, "plugins/.staging/x/plugin.toml", DEMO_MANIFEST)
            write(root, "plugins/stray", "")
            write(root, "elsewhere/demo/plugin.toml", DEMO_MANIFEST)
            symlink(Path("$root/elsewhere/demo"), Path("$root/plugins/demo"))

            assertEquals(Discovered(emptyList(), emptyList()), discover(root, null))
            assertEquals(Discovered(emptyList(), emptyList()), discover("$root/none", "$root/none"))
        }

    @Test
    fun aWasmPathEscapingThePackageIsSkipped() =
        scratch { root ->
            write(root, ".cox/plugins/demo/plugin.toml", DEMO_MANIFEST.replace("plugin.wasm", "../../etc/passwd"))

            val skipped = assertIs<PackageState.Skipped>(discover(root, root).plugins.single().state)

            assertEquals("wasm \"../../etc/passwd\" must be a path inside the package directory", skipped.reason)
        }

    @Test
    fun anIdThatIsNotTheDirectoryNameIsSkipped() =
        scratch { root ->
            write(root, ".cox/plugins/other/plugin.toml", DEMO_MANIFEST)

            val skipped = assertIs<PackageState.Skipped>(discover(root, root).plugins.single().state)

            assertEquals("plugin.toml id \"demo\" does not match directory \"other\"", skipped.reason)
        }

    /** Ported from `link_pointer_wins_over_current_and_pins_the_grant_digest`. */
    @Test
    fun aLinkPointerWinsOverCurrentAndPinsTheGrantDigest() =
        scratch { root ->
            val home = "$root/home"
            write(home, "plugins/demo/versions/abc123456789/plugin.toml", DEMO_MANIFEST)
            write(home, "plugins/demo/versions/abc123456789/plugin.wasm", "staged")
            write(home, "plugins/demo/current", "abc123456789")
            val dev = "$root/dev"
            write(dev, MANIFEST_FILE, DEMO_MANIFEST)
            write(dev, "plugin.wasm", "one")
            linkPackage(pluginDir(home, "demo"), dev)

            val plugin = discover(home, null).plugins.single()
            assertTrue(plugin.dev, "a link must win over the staged current")
            assertEquals(dev, plugin.dir)
            assertEquals(LINK_DIGEST, plugin.grantDigest())

            write(dev, "plugin.wasm", "two")
            assertEquals(LINK_DIGEST, discover(home, null).plugins.single().grantDigest(), "a rebuild keeps the key")
        }
}
