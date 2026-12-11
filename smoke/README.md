# Packaged Path Manager smoke

Run on Linux with Bash, `realpath`, GNU `timeout`, a local Docker Engine,
Java 21, and sbt. The first run needs access to Maven repositories and the
Docker registry. From the repository root:

```sh
./scripts/test-smoke.sh
```

The wrapper defaults to `path-manager/target/path-manager_0.1.0-SNAPSHOT_all.deb`
relative to the repository root. It reuses a readable package there or builds
one with `sbt Debian/packageBin`. To use a specific package, pass its absolute
path or a path relative to your current directory.
The wrapper delegates to `smoke/run`, which stages the standalone Scala harness
with sbt and runs it in Docker.
The harness extracts the release with `dpkg-deb` and runs the shipped Play
launcher with its packaged configuration. The images are pinned by digest.

## Platform template

By default the wrapper fetches the pinned revision of the private
`guardian/editorial-tools-platform` repository over SSH with your regular
Git credentials. It extracts only the template and removes the temporary
Git data when it exits. If your Git credentials use HTTPS, set
`PLATFORM_REPO_URL=https://github.com/guardian/editorial-tools-platform.git`.

To use an existing template instead, set `SMOKE_TEMPLATE`. This skips the Git
fetch. Both the override and an explicit package path can be caller-relative:

```sh
SMOKE_TEMPLATE=../editorial-tools-platform/cloudformation/composer-account/path-manager/cfn.yaml \
  ./scripts/test-smoke.sh path-manager/target/path-manager_0.1.0-SNAPSHOT_all.deb
```

Local and CI runs share `PLATFORM_REF` and `PLATFORM_TEMPLATE` in
[`.github/workflows/ci.yml`](../.github/workflows/ci.yml). To update the pin,
use the full commit SHA for a revision containing `PathsTable`, `SequenceTable`,
and their CloudFormation dependencies. Update the path there if it moved,
then run `./scripts/test-smoke.sh` without an override to verify the new pin.

## What the smoke checks

The harness creates a stack in MiniStack from the two DynamoDB
tables and their CloudFormation dependencies, using `Stage=CODE`. It checks
that both tables exist, seeds the sequence to a distinct value, and starts
the package with bootstrap disabled. Registration must return the next ID.

The smoke runs in a loopback-only network namespace with no host
ports, so it can run alongside the developer Compose stack. It exercises
HTTP registration and duplicate rejection, then reads back both records by
identifier and the canonical record by path. The harness has a shared
four-minute deadline, leaving time to report the failing phase, recent HTTP
response, and available app and backend logs before the shell's five-minute
container timeout.

Run the independent Scala formatting and fixture checks from `smoke/`:

```sh
sbt scalafmtCheckAll scalafmtSbtCheck test
```

These checks need no private template, Docker, or application package. The
package smoke covers the extracted launcher and HTTP behavior; installation
and deployment are separate checks.

## CI publication gate

Every run builds the package, runs the application and harness checks, and
uploads the candidate. Pushes to `main`, manual runs, and same-repository PRs
from actors other than Dependabot also run the packaged smoke. That job uses
`SMOKE_PLATFORM_SSH_KEY`, the private half of a read-only deploy key for
`guardian/editorial-tools-platform`, and fails if the key is missing.

Smoke and Riff-Raff publication download the same candidate by artifact ID.
Publication requires a valid artifact ID and a successful packaged smoke.
On eligible runs, the `CI` check requires build, smoke, and publication to
succeed. Fork and Dependabot PRs skip packaged smoke and publication; `CI`
reports their build result.
