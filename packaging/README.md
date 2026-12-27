# Packaging

## Choose a portable download

- [sdlc.jar](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc.jar) needs Java 17+ and Git. It puts your own old bugs back and shows which ones your tests catch.
- [sdlc-pilot.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-pilot.zip) needs Java 21+ and Git 2.30+. It runs the local pilot without installation.
- [sdlc-team.zip](https://github.com/djkeshawa/agent_sdlc_kit/releases/latest/download/sdlc-team.zip) needs a full JDK 17+ and Git 2.30+. It includes the guided setup and team documentation.

The optional platform pilot ZIP includes its own runtime with the same pilot commands.
[Full platform bundles](#full-tool-without-a-jdk) include the full CLI and its runtime.

## The small start

`python3 -I packaging/start.py` builds `dist/sdlc.jar` with its SHA-256 file: the whole tool in one file, for
[the small start](../docs/14-small-start.md). It needs Python 3.10+ and JDK 21+, and downloads nothing. With
`--url https://…/sdlc.jar`, the address of the release it is made for, the launcher in a project can fetch the
program by itself. Test it with `python3 -I tests/e2e/start.py dist/sdlc.jar`.

## Local trial

For a first evaluation, build the [standalone pilot](pilot/START.md) with
`python3 packaging/pilot.py` from the repository root. This needs Python 3.10+,
JDK 21+ and Git 2.30+. It runs the demo and writes `dist/sdlc-pilot.zip` with a
matching SHA-256 file. Add `--bundle` for a platform ZIP with a local runtime.
Build on the target OS with a full JDK and its matching jmods. If packaged separately,
supply their directory with `--jmods /path/to/jmods`. Keep the runtime and its license files
together. Rebuild when updating the JDK. The runtime launches the verifier. Java builds
still need the project's own JDK. See the [team pilot guide](../docs/12-team-pilot.md).

The pilot offers `demo`, `doctor`, `scan`, `check`, offline `cases` and local
`review` planning commands. Its policy for supplementary tests is local to that JAR. Use the full distribution for mandates, CI reports, history,
coverage and the standard exit codes.

## Guided team installer

Build from a clean kit Git checkout using Python 3.10+ and a full JDK 17+ with
support for Java 17 compilation.

```sh
python3 -I packaging/installer.py
python3 -I tests/e2e/installer.py dist/sdlc-init.jar
```

Give colleagues `dist/sdlc-team.zip` and its SHA-256 file. The ZIP includes the
[quick start](init/START.md), launchers, the team guides, license and the installer.
The same installer is available separately as `dist/sdlc-init.jar`. Keep it outside
the target project. It uses the current checkout's tracked template files. Review the
kit source before distribution. Python is used only to build and test the package.

The installer runs from the target project root. A full JDK remains necessary for
the installed source launcher and Git hooks. The local pilot has its own runtime option.
The installer never commits or publishes a team's configuration.

## Full tool without a JDK

Two ways to run the tool with no Java installed and nothing copied into your repository:

- **a bundle** for your machine (`sdlc-linux-x64`, `sdlc-macos-arm64`): the tool, its own Java
  runtime, and a launcher;
- **a container image**: the same tool and runtime with `git`, for CI.

Both run against the git repository of the current folder.

## Run a bundle

Unpack it anywhere and put `bin` on your PATH (or link the launcher):

```sh
tar -xzf sdlc-linux-x64.tar.gz -C ~/.local/opt
ln -s ~/.local/opt/sdlc-linux-x64/bin/sdlc ~/.local/bin/sdlc
cd your-repository
sdlc status
sdlc selftest
```

You need `git` on the PATH. On macOS, a bundle downloaded with a browser is quarantined; clear
that once with `xattr -dr com.apple.quarantine sdlc-macos-arm64`.

## Run the image

```sh
docker run --rm -v "$PWD:/repo:ro" sdlc status
```

The image runs as a non-root user (uid 10001) in `/repo`. A read-only mount is enough for the
checks; commands that write `.sdlc/` (for example `analyse`, `verify`) need a writable mount.
Tokens go in as environment variables (`-e JIRA_TOKEN`), never baked into the image.

## Build

You need a JDK 21 or newer (`javac`, `jar`, `jlink`) for the platform you build for. Nothing is
downloaded.

```sh
packaging/build.sh                      # -> dist/sdlc-<os>-<arch>/ and dist/sdlc-<os>-<arch>.tar.gz
packaging/smoke.sh                      # bundle with no java on the PATH; image too if Docker runs
docker build -f packaging/Dockerfile -t sdlc .
```

`build.sh` makes a bundle for the machine it runs on only; jlink cannot build a runtime for
another operating system from here. CI builds Linux x64 and the image on Ubuntu
(`.github/workflows/package.yml`) and macOS arm64 on a macOS runner (the job `macos` of
`.github/workflows/selftest.yml`), runs the smoke test, and keeps the bundles as workflow
artifacts. It publishes nothing.

## What is in it

| | bundle | image |
|---|---|---|
| `bin/sdlc` launcher (POSIX sh) | yes | yes, on the PATH |
| `lib/sdlc.jar`, compiled from `template/.agent/src` for Java 17+ | yes | yes |
| Java runtime from `jlink`, with a class-data-sharing archive for faster start | yes | yes (Alpine, musl) |
| Modules `java.base`, `java.net.http`, `jdk.crypto.ec` | yes | yes |
| Module `java.desktop` (`sdlc mindmap` draws its PNG with it; `selftest` loads it) | yes | yes, but no fonts: `mindmap` fails in the image |
| `git` | no, use yours | yes |

Not in it: a compiler, a JDK, `jshell`, `java.logging`, the other JDK modules, man pages, and the
kit's templates, agent definitions and hooks (`template/.agent/templates`, `.github/agents`,
`.githooks`). The tool's own `selftest` needs none of them.

`jdk.crypto.ec` is not something the code imports, so `jdeps` does not list it. It provides the
elliptic-curve key exchange most HTTPS servers insist on; without it the TLS handshake fails.

Sizes from a Linux x64 build: bundle 72 MB unpacked, 39 MB as `.tar.gz`; image 92 MB
unpacked, 52 MB compressed (Alpine 9 MB, git 13 MB, the bundle 71 MB). Without `java.desktop`
the image would be 73 MB unpacked, 37 MB compressed.

## Limits today

The tool was written to live in `.agent/` of the repository it checks. Packaged, it uses the
built-in defaults when the repository has no `.agent/sdlc.yml` (stack `java-maven` unless set),
and `setup` and the IDE and git hooks still expect `.agent/`. `Sdlc.java` and `.agent/bin/sdlc`
are not used by the packaged tool.
