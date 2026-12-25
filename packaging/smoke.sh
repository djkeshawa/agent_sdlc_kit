#!/bin/sh
set -eu

here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd -P)
repo=$(dirname -- "$here")
dist=${DIST:-$repo/dist}
tls_url=${SMOKE_TLS_URL:-https://example.com}
image=${IMAGE:-sdlc:smoke}

case $(uname -s) in Linux) os=linux ;; Darwin) os=macos ;; *) os=unknown ;; esac
case $(uname -m) in x86_64 | amd64) arch=x64 ;; aarch64 | arm64) arch=arm64 ;; *) arch=unknown ;; esac
bundle=${1:-$dist/sdlc-$os-$arch}
[ -x "$bundle/bin/sdlc" ] || { echo "smoke: no bundle at $bundle (run packaging/build.sh first)" >&2; exit 1; }
bundle=$(CDPATH='' cd -- "$bundle" && pwd -P)

# Under the repository: Docker Desktop mounts only the folders it shares, and /tmp is often not one.
work=$dist/.smoke
rm -rf "$work"
mkdir -p "$work/repo" "$work/path" "$work/out"
target=$work/repo

failures=0
pass() { echo "  PASS  $1"; }
fail() { echo "  FAIL  $1"; failures=$((failures + 1)); }
skip() { echo "  SKIP  $1"; }

git -C "$target" init -q -b main
printf '# demo\n' > "$target/README.md"
git -C "$target" add README.md
git -C "$target" -c user.name=smoke -c user.email=smoke@example.com -c commit.gpgsign=false \
  -c core.hooksPath=/dev/null commit -q -m "chore: smoke fixture"

for tool in sh git dirname readlink; do
  ln -s "$(command -v "$tool")" "$work/path/$tool"
done
printf '# PROJ-1 Smoke\n\n## Area\n\n### TS-01 a scenario\n' > "$work/out/test-design.md"

# $envs is split into words by the shell: no spaces in its values.
envs=
run_bundle() {
  # shellcheck disable=SC2086
  (cd "$target" && env -i PATH="$work/path" HOME="$work/out" $envs "$bundle/bin/sdlc" "$@")
}
run_image() {
  flags=
  for kv in $envs; do flags="$flags -e $kv"; done
  # shellcheck disable=SC2086
  docker run --rm -i $flags -v "$target:/repo:ro" "$image" "$@"
}

call() {
  if out=$("$@" 2>&1 </dev/null); then rc=0; else rc=$?; fi
}

checks() {
  runner=$1
  call "$runner" help
  if [ "$rc" -eq 0 ] && printf '%s' "$out" | grep -q '^usage:'; then pass "help"; else fail "help (exit $rc): $out"; fi

  call "$runner" status
  if [ "$rc" -eq 0 ] && printf '%s' "$out" | grep -q '^Branch: main'; then pass "status reads the repository with no .agent/"
  else fail "status (exit $rc): $out"; fi

  call "$runner" config check
  if [ "$rc" -le 1 ] && printf '%s' "$out" | grep -q 'problem(s)\|OK'; then pass "config check runs on the built-in defaults (exit $rc)"
  else fail "config check (exit $rc): $out"; fi

  # nothing sets a language here: the guard must still read a name with an umlaut
  if out=$(printf '%s' '{"tool_name":"Bash","tool_input":{"command":"echo x > /etc/Z\u00fcrich.txt"},"cwd":"."}' | "$runner" hook pre-tool-use --for claude 2>&1); then rc=0; else rc=$?; fi
  if [ "$rc" -eq 2 ] && printf '%s' "$out" | grep -q '/etc/Zürich.txt` is outside the repository'; then pass "the guard reads a name with an umlaut"
  else fail "a name with an umlaut (exit $rc): $out"; fi

  # all the self tests in the bundle; the quick ones in the image, which holds the same bundle: all of them once more
  # was half of this test's time
  if [ "$runner" = run_image ]; then call "$runner" selftest --quick; else call "$runner" selftest; fi
  if [ "$rc" -eq 0 ]; then pass "selftest: $(printf '%s\n' "$out" | tail -1)"
  else fail "selftest (exit $rc): $(printf '%s\n' "$out" | tail -20)"; fi

  envs="JIRA_BASE_URL=$tls_url JIRA_USER=smoke@example.com JIRA_TOKEN=smoke-not-a-token"
  call "$runner" jira get SMOKE-1
  envs=
  if printf '%s' "$out" | grep -qi 'tls\|ssl\|handshake\|certificate\|pkix\|cipher'; then fail "TLS to $tls_url: $out"
  elif [ "$rc" -eq 4 ] && printf '%s' "$out" | grep -q 'Remote call failed: [0-9]'; then pass "TLS to $tls_url (the server answered: $(printf '%s' "$out" | cut -c 21-60)...)"
  elif [ "${SMOKE_REQUIRE_TLS:-0}" = 1 ]; then fail "TLS to $tls_url could not be checked (exit $rc): $out"
  else skip "TLS to $tls_url could not be checked, no network? ($out)"; fi
}

echo "Bundle: $bundle ($(cat "$bundle/VERSION" 2>/dev/null || echo '?'))"
if env -i PATH="$work/path" sh -c 'command -v java' >/dev/null 2>&1; then
  fail "java is on the stripped PATH; the test would prove nothing"
else
  pass "no java on the PATH the bundle runs with"
fi
checks run_bundle
if "$bundle/runtime/bin/java" --list-modules | grep -q '^java.desktop@'; then
  call run_bundle mindmap --file "$work/out/test-design.md" --out "$work/out/mindmap.png"
  if [ "$rc" -eq 0 ] && [ "$(od -An -c -N4 "$work/out/mindmap.png" 2>/dev/null | tr -d ' ')" = '211PNG' ]; then pass "mindmap draws a PNG"
  else fail "mindmap (exit $rc): $out"; fi
fi

echo "Image: $image"
if [ "${SKIP_DOCKER:-0}" = 1 ]; then
  echo "  SKIPPED: SKIP_DOCKER=1."
elif ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "  SKIPPED: no Docker daemon is reachable. The image was NOT tested."
else
  if [ "${SMOKE_BUILD:-1}" != 0 ]; then
    version=$(cat "$bundle/VERSION" 2>/dev/null || echo unknown)
    docker build -q -f "$here/Dockerfile" --build-arg SDLC_VERSION="$version" -t "$image" "$repo" >/dev/null
  fi
  echo "  size: $(docker image inspect "$image" --format '{{.Size}}' | awk '{printf "%.1f MB", $1 / 1000000}') (image store's figure)"
  call docker run --rm --entrypoint id "$image" -u
  if [ "$out" != 0 ]; then pass "runs as a non-root user (uid $out)"; else fail "runs as root"; fi
  checks run_image
  call docker run --rm -v "$target:/repo:ro" --entrypoint sh "$image" -c 'touch /repo/x'
  if [ "$rc" -ne 0 ]; then pass "the repository was mounted read-only"; else fail "the repository mount was writable"; fi
fi

rm -rf "$work"
if [ "$failures" -eq 0 ]; then echo "SMOKE PASSED"; else echo "SMOKE FAILED ($failures)"; exit 1; fi
