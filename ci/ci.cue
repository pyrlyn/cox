// The GitHub Actions workflows of cox. `.github/workflows/<name>.yml` is generated from `workflows.<name>` by
// `mise run ci:gen`; `mise run ci:check` fails when the two differ. Edit this file, never the YAML.
package ci

import "list"

// Third-party actions, pinned by commit; the tag is what the commit was when it was pinned.
_actions: {
	checkout: "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1"      // v7.0.1
	mise:     "jdx/mise-action@7e2b3c3d1450331892809a84e22e30e3f52c1e92"       // v5.5.0
	cache:    "actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9"         // v6.1.0
	restore:  "actions/cache/restore@55cc8345863c7cc4c66a329aec7e433d2d1c52a9" // v6.1.0
	stopRun:  "pyrlyn/ci/.github/actions/stop-run@\(_shared)"
}

// Pinned commit of pyrlyn/ci, which holds the parts of the comment command.
_shared: "6ef9d2e4bb1b1e1bcd3b33fad962d0de7e29d106"

// Minutes after which a hung job is cancelled.
_timeoutMinutes: 45

// Tool versions live in mise.toml and library versions in the catalog, so together they key every cache.
_toolchainHash: "${{ hashFiles('mise.toml', 'gradle/wrapper/gradle-wrapper.properties', 'gradle/libs.versions.toml') }}"

// Order: the checkers, then the two test jobs. A failed job stops the rest.
// A pull request starts CI once, when it is opened or marked ready for review; drafts and later pushes start
// nothing. Comment `/ci` or `run ci` on the pull request to run it for the last commit (`ci-command` below). GitHub
// does not count such a run on the pull request, so `manual-result` copies its result to the commit.
workflows: ci: {
	name: "ci"
	on: {
		pull_request: types: ["opened", "reopened", "ready_for_review"]
		push: branches:      ["main"]
		workflow_dispatch: {}
	}
	// A pull request and the manual runs on its branch share a group, so a new run replaces the old one.
	concurrency: {
		group:                "ci-${{ github.event_name == 'push' && github.ref || github.event.pull_request.head.label || format('{0}:{1}', github.repository_owner, github.ref_name) }}"
		"cancel-in-progress": true
	}
	permissions: contents: "read"

	_tools: [
		{uses: _actions.checkout},
		{
			name: "Install the tools pinned in mise.toml"
			uses: _actions.mise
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
			uses: _actions.cache
			with: {
				path: "~/.konan"
				key:  "konan-${{ runner.os }}-${{ runner.arch }}-\(_toolchainHash)"
			}
		},
		{
			name: "Cache Gradle downloads"
			uses: _actions.cache
			with: _gradleCache
		},
	]])

	// A test job starts after the checkers and, when it fails, stops the job beside it with `_stop`, its last step.
	_test: {
		needs:       "lint"
		permissions: {contents: "read", actions: "write"}
		...
	}
	_stop: {if: "failure()", uses: _actions.stopRun}

	jobs: lint: {
		name:              "lint and generated files"
		if:                "github.event_name != 'pull_request' || !github.event.pull_request.draft"
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": _timeoutMinutes
		steps: list.Concat([_tools, [
			{
				// Restore only: this job downloads a part of what the test jobs need, and a cache is never updated.
				name: "Restore Gradle downloads"
				uses: _actions.restore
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
			_stop,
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
			_stop,
		]])
	}

	jobs: "manual-result": {
		name:  "manual result"
		needs: ["lint", "check", "sandbox-landlock"]
		if:    "always() && github.event_name == 'workflow_dispatch'"
		permissions: statuses: "write"
		uses: "pyrlyn/ci/.github/workflows/ci-report.yml@\(_shared)"
		with: needs: "${{ toJSON(needs) }}"
	}
}

// Runs `ci` for the last commit of a pull request when somebody with write access comments `/ci`, `run ci` or
// `запусти ci`. The shared workflow checks the access and never runs code of the pull request. GitHub starts this
// workflow from the default branch.
workflows: "ci-command": {
	name: "CI command"
	on: issue_comment: types: ["created"]
	permissions: {}
	// One group per comment, so that a later comment never drops the command.
	concurrency: {
		group:                "ci-command-${{ github.event.comment.id }}"
		"cancel-in-progress": true
	}
	jobs: command: {
		permissions: {
			actions:         "write"
			contents:        "read"
			"pull-requests": "write"
			statuses:        "write"
		}
		uses: "pyrlyn/ci/.github/workflows/ci-command.yml@\(_shared)"
	}
}
