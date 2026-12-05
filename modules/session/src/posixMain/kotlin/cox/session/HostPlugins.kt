package cox.session

import cox.pluginhost.FsRoots
import cox.pluginhost.HostProgramFiles
import cox.pluginhost.PluginError
import cox.pluginhost.PluginLoader
import cox.pluginhost.computeMounts
import cox.pluginhost.discover
import cox.pluginhost.pluginDataBase
import cox.provider.KitTransport
import cox.sandbox.PosixPathProbe
import cox.sandbox.confine
import fs.FsException
import fs.bytesIfExists
import fs.joinPath
import kotlinx.io.IOException

/**
 * Plugins as macOS and Linux run them: discovered on disk, each module read from its package, each granted `fs` root
 * passed through the one confinement guard, `cox_http` sent by a client that never follows a redirect, and each
 * external agent checked on disk and started as a piped child.
 */
internal fun hostPlugins(): PluginParts =
    PluginParts(
        discover = ::discover,
        module = { dir, path ->
            val file = joinPath(dir, path)
            try {
                bytesIfExists(file) ?: throw PluginError.Load("$file is missing")
            } catch (unreadable: IOException) {
                throw PluginError.Load("$file: ${unreadable.message}", unreadable)
            } catch (unreadable: FsException) {
                throw PluginError.Load("$file: ${unreadable.message}", unreadable)
            }
        },
        mounts = { manifest, coxHome, workspace ->
            val roots =
                FsRoots(workspace, pluginDataBase(coxHome)) { base, input ->
                    confine(PosixPathProbe, listOf(base), base, input)
                }
            computeMounts(manifest.id, manifest.wasi, manifest.capabilities.fs, roots)
        },
        loader = PluginLoader(),
        http = KitTransport.withoutRedirects(),
        agents = AgentParts(HostProgramFiles, KitAgentSpawner, HostGit),
    )
