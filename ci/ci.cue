// The GitHub Actions workflows of cox. `.github/workflows/<name>.yml` is generated from `workflows.<name>` by
// `mise run ci:gen`; `mise run ci:check` fails when the two differ. Edit this file, never the YAML.
package ci

// Third-party actions, pinned by commit; the tag is what the commit was when it was pinned.
_actions: {
	checkout: "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1" // v7.0.1
	mise:     "jdx/mise-action@7e2b3c3d1450331892809a84e22e30e3f52c1e92"  // v5.5.0
	cache:    "actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9"    // v6.1.0
}

// Minutes after which a hung job is cancelled.
_timeoutMinutes: 45

// Tool versions live in mise.toml and library versions in the catalog, so together they key every cache.
_toolchainHash: "${{ hashFiles('mise.toml', 'gradle/wrapper/gradle-wrapper.properties', 'gradle/libs.versions.toml') }}"

workflows: ci: {
	name: "ci"
	on: {
		pull_request: {}
		push: branches: ["main"]
	}
	concurrency: {
		group:                "ci-${{ github.ref }}"
		"cancel-in-progress": true
	}
	permissions: contents: "read"

	jobs: check: {
		// macOS is checked on a developer Mac (`mise run check`); Windows tests wait for K11.
		name:              "check (linuxX64, mingwX64 compiled)"
		"runs-on":         "ubuntu-24.04"
		"timeout-minutes": _timeoutMinutes
		steps: [
			{uses: _actions.checkout},
			{
				name: "Install the tools pinned in mise.toml"
				uses: _actions.mise
			},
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
				with: {
					path: """
						~/.gradle/caches
						~/.gradle/wrapper
						"""
					key: "gradle-${{ runner.os }}-${{ runner.arch }}-\(_toolchainHash)"
				}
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
				name: "Script tests"
				run:  "mise run scripts:test"
			},
			{
				name: "Build, lint and test"
				run:  "./gradlew check --console=plain"
			},
		]
	}
}
