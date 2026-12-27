// The CI workflow of cox. `.github/workflows/<name>.yml` is generated from `workflows.<name>` by
// `mise run ci:gen`; `mise run ci:check` fails when the two differ. Edit this file, never the YAML.
package ci

import (
	"list"

	"github.com/pyrlyn/ci/pipeline"
	shared "github.com/pyrlyn/ci/steps"
)

// Minutes after which a hung job is cancelled.
_timeoutMinutes: 45

// Tool versions live in mise.toml and library versions in the catalog, so together they key every cache.
_toolchainHash: "${{ hashFiles('mise.toml', 'gradle/wrapper/gradle-wrapper.properties', 'gradle/libs.versions.toml') }}"

// Order: the checkers, then the two test jobs. A failed job stops the rest.
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later pushes start
// nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit (ci-command.cue). GitHub
// does not count such a run on the pull request, so `manual-result` copies its result to the commit.
workflows: ci: {
	name: "ci"
	on: {
		pull_request: types: pipeline.#PullRequestTypes
		push: branches:      ["main"]
		workflow_dispatch: {}
	}
	concurrency: pipeline.#Concurrency & {#push: "ref"}
	permissions: contents: "read"

	_tools: [
		{uses: shared.#Actions.checkout.ref},
		{
			name: "Install the tools pinned in mise.toml"
			uses: shared.#Actions.mise.ref
		},
	]

	_gradleCache: {
		path: """
			~/.gradle/caches
			~/.gradle/wrapper
			"""
		key: "gradle-${{ runner.os }}-${{ runner.arch }}-\(_toolchainHash)"
	}

	// What every test job needs before Gradle runs: the sources, the pinned tools and the two caches.
	_setup: list.Concat([_tools, [
		{
			// The Kotlin/Native compiler and its LLVM toolchain; they change only with the Kotlin pin.
			name: "Cache Kotlin/Native"
			uses: shared.#Actions.cache.ref
			with: {
				path: "~/.konan"
				key:  "konan-${{ runner.os }}-${{ runner.arch }}-\(_toolchainHash)"
			}
		},
		{
			name: "Cache Gradle downloads"
			uses: shared.#Actions.cache.ref
			with: _gradleCache
		},
	]])

	// A test job starts after the checkers and, when it fails, stops the job beside it with `#StopRun`, its last step.
	_test: {
		needs:       "lint"
		permissions: pipeline.#StopPermissions
		...
	}

	jobs: lint: {
		name:              "lint and generated files"
		if:                pipeline.#NotDraft
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": _timeoutMinutes
		steps: list.Concat([_tools, [
			{
				// Restore only: this job downloads a part of what the test jobs need, and a cache is never updated.
				name: "Restore Gradle downloads"
				uses: shared.#Actions.cacheRestore.ref
				with: _gradleCache
			},
			{
				name: "Generated CI is up to date"
				run:  "mise run ci:check"
			},
			{
				name: "Scenario fixtures are up to date"
				run:  "mise run fixtures:check"
			},
			{
				name: "Model data is up to date"
				run:  "mise run models:check"
			},
			{
				// `./gradlew check` runs these again.
				name: "Lint"
				run:  "./gradlew ktlint detekt checkModuleGraph checkToolchainPins checkSourcesTracked --console=plain"
			},
		]])
	}

	jobs: check: _test & {
		// macOS is checked on a developer Mac (`mise run check`); Windows tests wait for K11.
		name:              "check (linuxX64 under bubblewrap, mingwX64 compiled)"
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": _timeoutMinutes
		// The sandbox tests fail when the host picks another backend, so a refused bubblewrap cannot pass as Landlock.
		env: COX_EXPECT_SANDBOX: "bwrap"
		steps: list.Concat([_setup, [
			{
				// Ubuntu 24.04 keeps unprivileged user namespaces behind AppArmor and ships no profile for bwrap.
				// The last line is the probe cox itself runs, so a refusal fails here with bwrap's own message.
				name: "Bubblewrap for the sandbox tests"
				run: """
					sudo apt-get update
					sudo apt-get install -y bubblewrap
					sudo sysctl -w kernel.apparmor_restrict_unprivileged_userns=0
					bwrap --unshare-user --unshare-pid --die-with-parent --ro-bind / / --proc /proc --dev /dev /bin/true
					"""
			},
			{
				name: "Script tests"
				run:  "mise run scripts:test"
			},
			{
				name: "Build, lint and test"
				run:  "./gradlew check --console=plain"
			},
			pipeline.#StopRun,
		]])
	}

	jobs: "sandbox-landlock": _test & {
		// A host without bubblewrap falls back to Landlock and the network filter, and must hold the same guarantees.
		name:              "sandbox tests (linuxX64 under Landlock)"
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": _timeoutMinutes
		env: COX_EXPECT_SANDBOX: "landlock"
		steps: list.Concat([_setup, [
			{
				name: "No bubblewrap"
				run: """
					sudo apt-get remove -y bubblewrap || true
					if command -v bwrap; then echo "bwrap still on PATH" && exit 1; fi
					"""
			},
			{
				name: "Sandbox and tool tests"
				run:  "./gradlew :sandbox:linuxX64Test :tools:linuxX64Test --console=plain"
			},
			pipeline.#StopRun,
		]])
	}

	jobs: "manual-result": pipeline.#ManualResult & {needs: ["lint", "check", "sandbox-landlock"]}
}
