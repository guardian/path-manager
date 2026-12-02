# Packaged Path Manager smoke

Run from the repository root on Linux with a local Docker Engine, Java 21,
sbt, and a checkout of `guardian/editorial-tools-platform`:

```sh
sbt 'pathManager / clean' compile test Debian/packageBin
SMOKE_TEMPLATE=/absolute/path/to/editorial-tools-platform/cloudformation/composer-account/path-manager/cfn.yaml \
  smoke/run.sh path-manager/target/path-manager_0.1.0-SNAPSHOT_all.deb
```

If you already have the candidate `.deb`, pass it directly to `smoke/run.sh`.
The entry point stages the standalone Scala harness with sbt and runs it in
Docker. The Scala runner extracts the release with `dpkg-deb` and runs the
shipped Play launcher with its packaged configuration. The images are pinned
by digest. Initial setup needs access to Maven repositories and the Docker
registry.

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

These checks need no Docker or application package. The package smoke
covers the extracted launcher and HTTP behavior; installation and deployment
are separate checks.

## CI publication gate

The build uploads one package to GitHub Actions. The smoke and Riff-Raff
publication jobs both download that same artifact by ID, and the download
action validates the artifact archive digest by default. Publication requires
the build, harness checks, and packaged smoke to succeed. The `CI` check reports
the whole pipeline's result.

The platform commit SHA and template path are pinned in
[`.github/workflows/ci.yml`](../.github/workflows/ci.yml). To update the pin,
choose a full commit SHA containing the imported `PathsTable` and `SequenceTable`
definitions. Set `SMOKE_PLATFORM_SSH_KEY` in Path Manager to the private half of
a read-only deploy key for `guardian/editorial-tools-platform`.

Fork and Dependabot PRs fail before the build because they cannot use the
deploy key.
