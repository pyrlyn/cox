package cox.pluginhost

import cox.protocol.contentDigest
import fs.listDir
import fs.symlink
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The archive's `plugin_install_url_*` tests, below the command line.
class ArchiveFetchTest {
    @Test
    fun aGzippedArchiveUnpacksToTheTreeThatWasPacked() =
        scratch { root ->
            demoFiles().forEach { (path, text) -> write("$root/pack", path, text) }
            val (source, downloads) = archiveOf(gzTarOf("$root/pack"))

            fetched(
                "$root/home",
                source,
                downloads,
            ) { assertEquals(packageDigest("$root/pack"), packageDigest(it.root)) }

            assertEquals(listOf(source.url), downloads.asked)
        }

    @Test
    fun aReleaseArchiveWithOneTopDirectoryIsTheTreeInsideIt() =
        scratch { root ->
            val tar =
                tarOf(
                    TarEntry("demo-0.1/", type = '5'),
                    TarEntry("demo-0.1/$MANIFEST_FILE", MANIFEST_BODY),
                    TarEntry("demo-0.1/plugin.wasm", "wasm"),
                )
            val (source, downloads) = archiveOf(tar)

            fetched("$root/home", source, downloads) {
                assertTrue(it.root.endsWith("/demo-0.1"), it.root)
                assertEquals(listOf("plugin.toml", "plugin.wasm"), listDir(Path(it.root)).sorted())
            }
        }

    @Test
    fun aHashThatDiffersIsRefusedBeforeAnythingIsUnpacked() =
        scratch { root ->
            val tar = tarOf(TarEntry(MANIFEST_FILE, MANIFEST_BODY))
            val url = "https://example.test/p.tar.gz"
            val source = checkedArchive(url, contentDigest("other bytes".encodeToByteArray()))
            var left = emptyList<String>()

            val said =
                message {
                    fetchWith("$root/home", source, MapDownloads(mapOf(url to tar)), inspect = { staging, _ ->
                        left = listDir(Path(staging.path))
                    })
                }

            assertContains(said, "sha256 mismatch")
            assertContains(said, "nothing was unpacked")
            assertEquals(emptyList(), left, "not even the archive was written")
        }

    @Test
    fun aSymlinkEntryIsRefusedAndNothingIsExtracted() =
        scratch { root ->
            val tar =
                tarOf(
                    TarEntry(MANIFEST_FILE, MANIFEST_BODY),
                    TarEntry("evil", type = '2', link = "$root/outside"),
                )
            val (source, downloads) = archiveOf(tar)
            var left = emptyList<String>()

            val said =
                message {
                    fetchWith("$root/home", source, downloads, inspect = { staging, _ ->
                        left =
                            listDir(Path(staging.path))
                    })
                }

            assertContains(said, "not a plain file or directory")
            assertFalse("tree" in left, left.toString())
        }

    @Test
    fun aHardLinkEntryIsRefusedToo() =
        scratch { root ->
            val tar = tarOf(TarEntry(MANIFEST_FILE, MANIFEST_BODY), TarEntry("again", type = '1', link = MANIFEST_FILE))
            val (source, downloads) = archiveOf(tar)

            assertContains(message { fetchWith("$root/home", source, downloads) }, "not a plain file or directory")
        }

    @Test
    fun anEntryThatLeavesStagingIsRefused() =
        scratch { root ->
            for (name in listOf("../escape", "a/../../escape", "$root/absolute")) {
                val (source, downloads) = archiveOf(tarOf(TarEntry(name, "x")))

                val said = message { fetchWith("$root/home", source, downloads) }

                assertContains(said, "leaves the staging directory")
                assertFalse(exists("$root/escape"), name)
                assertFalse(exists("$root/absolute"), name)
            }
        }

    @Test
    fun anArchiveWithoutAManifestIsRefused() =
        scratch { root ->
            val (source, downloads) = archiveOf(tarOf(TarEntry("readme", "hi")))

            assertContains(message { fetchWith("$root/home", source, downloads) }, "no plugin.toml")
        }

    @Test
    fun anArchiveThatIsNotATarIsRefused() =
        scratch { root ->
            val (source, downloads) = archiveOf("not an archive".encodeToByteArray())

            assertContains(message { fetchWith("$root/home", source, downloads) }, "tar cannot read the archive")
        }

    @Test
    fun stagingIsGoneOnceTheInstallIsDoneWhateverItDid() =
        scratch { root ->
            val home = "$root/home"
            val (source, downloads) = archiveOf(tarOf(TarEntry(MANIFEST_FILE, MANIFEST_BODY)))
            val tmp = pluginsRoot(home) + "/.staging"

            fetched(home, source, downloads) { assertTrue(exists(tmp), "while it is in use") }
            assertFalse(exists(tmp), "after a success")
            message { fetchWith(home, source, MapDownloads(emptyMap())) }
            assertFalse(exists(tmp), "after a refusal")
        }
}
