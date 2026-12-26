#!/usr/bin/env bash
# Security audit of a packaged Linux desktop app. Project-agnostic: everything about the app is an argument.
#
#   scripts/desktop-audit.sh --app <launcher> --package <unpacked folder> --report <file.md> [options]
#
# It runs the app only on a scratch data folder and, when bubblewrap works here, in a network namespace of
# its own, so that a connection the app tries is recorded and still goes nowhere.
#
#   --app FILE            the launcher to run
#   --package DIR         the unpacked package: its libraries, permissions and contents are checked
#   --report FILE         where the report goes
#   --data-env NAME       variable that points the app at its data (default XDG_DATA_HOME)
#   --env NAME=VALUE      set for every run (repeat)
#   --write-run "ARGS"    a run that stores the test phrase in the data folder (repeat)
#   --local-run "ARGS"    a run that must not use the network, for example a local chat (repeat)
#   --proxy-run "ARGS"    a run whose proxy is set and dead; it may contact only the proxy (repeat)
#   --proxy HOST:PORT     that proxy (default 127.0.0.1:9)
#   --start-seconds N     also start the app plainly for N seconds (0 = no; needs a display)
#   --phrase TEXT         stored by the write runs; must never be seen in plaintext (repeat)
#   --secret TEXT         must never be in arguments or environment (repeat)
#   --deps FILE           lines "group:name:version" to list, instead of the jar names
#   --advisories          look those up at api.osv.dev: sends library names and versions, nothing else
#   --allow-text REGEX    package text and file names that are known to be fine
#   --crash-check         crash the started app on purpose: it must not dump its memory. Needs a display. An app that
#                         does dump it may leave a crash report with the system (/var/crash, coredumpctl)
#
# Exit code: 0 no failed check, 1 at least one failed, 2 wrong use. Needs bash, python3, readelf; strace for
# everything about what the app does while it runs (those checks are reported as not run without it).
set -uo pipefail
die() { echo "desktop-audit: $*" >&2; exit 2; }
app="" package="" report="" data_env=XDG_DATA_HOME proxy=127.0.0.1:9 start=0 crash=0 deps="" advisories=0 allow='$^'
envs=() write=() localruns=() proxyruns=() phrases=() secrets=()
while (($#)); do
  case "$1" in
    --app) app=$2; shift 2;; --package) package=$2; shift 2;; --report) report=$2; shift 2;;
    --data-env) data_env=$2; shift 2;; --env) envs+=("$2"); shift 2;; --write-run) write+=("$2"); shift 2;;
    --local-run) localruns+=("$2"); shift 2;; --proxy-run) proxyruns+=("$2"); shift 2;; --proxy) proxy=$2; shift 2;;
    --start-seconds) start=$2; shift 2;; --phrase) phrases+=("$2"); shift 2;; --secret) secrets+=("$2"); shift 2;;
    --deps) deps=$2; shift 2;; --advisories) advisories=1; shift;; --allow-text) allow=$2; shift 2;; --crash-check) crash=1; shift;;
    -h|--help) sed -n '2,32p' "$0"; exit 0;; *) die "unknown option $1";;
  esac
done
[[ -x $app && -d $package && -n $report ]] || die "--app, --package and --report are needed (see --help)"
app=$(readlink -f "$app"); package=$(readlink -f "$package"); mkdir -p "$(dirname "$report")"; report=$(readlink -f "$report")
work=$(mktemp -d); chmod 700 "$work"; trap 'rm -rf "$work"' EXIT
mkdir -p "$work/data" "$work/tmp" "$work/cwd" "$work/traces"
results="$work/results"; : > "$results"
note() { printf '%s\t%s\t%s\n' "$1" "$2" "${3//$'\n'/; }" >> "$results"; }   # PASS|FAIL|INFO|SKIP, check, detail

wrap=()
if command -v bwrap >/dev/null && bwrap --dev-bind / / --unshare-net true 2>/dev/null; then
  wrap=(bwrap --dev-bind / / --unshare-net --die-with-parent)
  note INFO "Network during the audit" "the app ran in its own network namespace: nothing it tried could leave"
else
  note INFO "Network during the audit" "bubblewrap is not usable here: attempts were recorded, not contained"
fi
have_strace=0; command -v strace >/dev/null && have_strace=1

# run LABEL SECONDS ARGS: one traced run on the scratch folders. SECONDS 0 = until it ends (at most 5 minutes).
run() {
  local label=$1 seconds=$2 args=$3 pid rc=0
  local -a argv trace=()
  read -ra argv <<< "$args"
  ((have_strace)) && trace=(strace -f -qq -y -s 8192 -o "$work/traces/$label"
    -e trace=connect,bind,listen,sendto,sendmsg,sendmmsg,openat,open,write,pwrite64,writev,pwritev,execve -e signal=none)
  (cd "$work/cwd" && exec env "$data_env=$work/data" TMPDIR="$work/tmp" "${envs[@]}" "${trace[@]}" "${wrap[@]}" "$app" "${argv[@]}") \
    > "$work/out.$label" 2>&1 &
  pid=$!
  # What the processes show to others while they run.
  for ((i = 0; i < (seconds > 0 ? seconds : 300) * 2; i++)); do
    kill -0 "$pid" 2>/dev/null || break
    for p in $(pgrep -f -- "$app" 2>/dev/null); do
      [[ $(readlink "/proc/$p/exe" 2>/dev/null) == "$package"/* ]] || continue   # the app itself, not this script
      { tr '\0' '\n' < "/proc/$p/cmdline"; tr '\0' '\n' < "/proc/$p/environ"; } >> "$work/seen.$label" 2>/dev/null
    done
    sleep 0.5
  done
  if kill -0 "$pid" 2>/dev/null; then
    # Only what this run started: the tracer's own children.
    pkill -TERM -P "$pid" 2>/dev/null; sleep 1; kill -TERM "$pid" 2>/dev/null
  fi
  wait "$pid" 2>/dev/null; rc=$?
  return "$rc"
}

n=0; labels_local=() labels_proxy=()
for a in "${write[@]}"; do n=$((n+1)); run "write$n" 0 "$a" && note PASS "Run: $a" "finished" || note FAIL "Run: $a" "$(grep -m1 -iE 'fail' "$work/out.write$n" || echo "exit code not 0")"; labels_local+=("write$n"); done
n=0
for a in "${localruns[@]}"; do n=$((n+1)); run "local$n" 0 "$a" && note PASS "Run: $(sed 's#/[^ ]*/##g' <<< "$a")" "$(grep -vE '^\s*$' "$work/out.local$n" | tail -2 | sed 's#/[^ ]*/##g' | paste -sd ' ')" || note FAIL "Run: $(sed 's#/[^ ]*/##g' <<< "$a")" "$(tail -1 "$work/out.local$n")"; labels_local+=("local$n"); done
n=0
for a in "${proxyruns[@]}"; do n=$((n+1)); run "proxy$n" 0 "$a" && note PASS "Run: $a" "$(tail -1 "$work/out.proxy$n")" || note FAIL "Run: $a" "$(tail -1 "$work/out.proxy$n")"; labels_proxy+=("proxy$n"); done
if ((start > 0)); then
  if [[ -n ${DISPLAY:-}${WAYLAND_DISPLAY:-} ]]; then run start "$start" ""; labels_local+=(start)
    if grep -qE 'Exception|Error:' "$work/out.start"; then note FAIL "Plain start" "errors in the output"; else note PASS "Plain start" "ran $start s with no errors"; fi
  else note SKIP "Plain start" "no display"; fi
fi

if ((crash)) && [[ -n ${DISPLAY:-}${WAYLAND_DISPLAY:-} ]]; then
  (cd "$work/cwd" && exec env "$data_env=$work/data" TMPDIR="$work/tmp" "${envs[@]}" "${wrap[@]}" "$app") > "$work/out.crash" 2>&1 & pid=$!
  sleep 5; victim=""
  for p in $(pgrep -f -- "$app"); do [[ $(readlink "/proc/$p/exe" 2>/dev/null) == "$package"/* ]] && victim=$p; done
  [[ -n $victim ]] && kill -SEGV "$victim"; sleep 3; kill "$pid" 2>/dev/null; wait "$pid" 2>/dev/null; rc=$?
  left=$(find "$work/cwd" "$work/tmp" -name 'hs_err*' -o -name 'core*' | wc -l)
  if [[ -z $victim ]]; then note SKIP "Crash" "the app's process was not found"
  elif ((rc >= 128 || left)); then note FAIL "Crash" "ended by a signal ($rc) that lets the system store its memory, $left files left"
  else note PASS "Crash" "ended with code $rc, no memory dump and no error file"; fi
fi

for v in work results package proxy deps advisories allow have_strace HOME; do export "A_$v=${!v}"; done
A_local="${labels_local[*]}" A_proxyl="${labels_proxy[*]}" \
A_phrases=$(printf '%s\n' "${phrases[@]}") A_secrets=$(printf '%s\n' "${secrets[@]}") A_app="$app" \
python3 -I - <<'PY'
import os, re, stat, subprocess, sys, zipfile, json, urllib.request
E = lambda k: os.environ.get('A_' + k, '')
work, package = E('work'), E('package')
phrases = [p for p in E('phrases').split('\n') if p]
secrets = [p for p in E('secrets').split('\n') if p]
rows = []
def note(state, check, detail=''): rows.append((state, check, ' '.join(str(detail).split('\n'))))
def some(items, n=8):
    items = sorted(set(items)); return ', '.join(items[:n]) + (f' and {len(items) - n} more' if len(items) > n else '')

# 1. permissions of what the app stored
data = os.path.join(work, 'data'); tops = os.listdir(data); loose = []; count = 0
for top in tops:
    root = os.path.join(data, top)
    if stat.S_IMODE(os.stat(root).st_mode) & 0o077: loose.append(f'{top} is {oct(stat.S_IMODE(os.stat(root).st_mode))[2:]}')
    for d, _, files in os.walk(root):
        for f in files:
            count += 1; mode = stat.S_IMODE(os.lstat(os.path.join(d, f)).st_mode)
            if mode & 0o077 and stat.S_IMODE(os.stat(root).st_mode) & 0o077: loose.append(f'{f} is {oct(mode)[2:]}')
if not tops: note('SKIP', 'Permissions of the app data', 'the runs stored nothing')
else: note('FAIL' if loose else 'PASS', 'Permissions of the app data', some(loose) or f'{count} files, reachable by their owner only')

# 2. the test phrase in plaintext
forms = [(p, p.encode()) for p in phrases] + [(p, p.encode('utf-16-le')) for p in phrases] + [(p, p.encode('utf-16-be')) for p in phrases]
hits = []; looked = 0
for base in ('data', 'tmp', 'cwd'):
    for d, _, files in os.walk(os.path.join(work, base)):
        for f in files:
            blob = open(os.path.join(d, f), 'rb').read(); looked += 1
            hits += [f'{base}/{f}' for _, b in forms if b in blob]
for f in os.listdir(work):
    if f.startswith('out.'):
        blob = open(os.path.join(work, f), 'rb').read(); looked += 1
        hits += [f'program output ({f[4:]})' for _, b in forms if b in blob]
if phrases: note('FAIL' if hits else 'PASS', 'Test phrase in files or output', some(hits) or f'not found in {looked} files (data, temp, working folder, output)')
else: note('SKIP', 'Test phrase in files or output', 'no phrase given')
hits = []
for f in os.listdir(work):
    if f.startswith('seen.'):
        text = open(os.path.join(work, f), errors='replace').read()
        hits += [f[5:] for p in phrases + secrets if p in text]
note('FAIL' if hits else 'PASS', 'Secrets in process arguments or environment', some(hits) or 'none seen')

# 3. what the traced runs did
def trace(label):
    path = os.path.join(work, 'traces', label)
    return open(path, errors='replace') if os.path.exists(path) else []
if E('have_strace') != '1':
    for c in ('Network with default settings', 'Listening ports', 'Dead proxy', 'Libraries loaded', 'Test phrase in any write'): note('SKIP', c, 'strace is not installed')
else:
    inet = re.compile(r'(connect|sendto|sendmsg|sendmmsg|bind)\(.*?sa_family=AF_INET6?, sin6?_port=htons\((\d+)\).*?(?:inet_addr\("([^"]*)"\)|inet_pton\(AF_INET6, "([^"]*)")')
    listen = re.compile(r'listen\((\d+)(<[^>]*>)?')
    opened = re.compile(r'open(?:at)?\((?:[^,"]*, )?"([^"]*\.so(?:\.[0-9.]+)?)"[^)]*\)\s*=\s*(-?\d+)')
    wrote = re.compile(r'(?:write|pwrite64|writev|pwritev|sendto|sendmsg)\((\d+<[^>]*>)?')
    def text_forms(p):  # as strace prints bytes
        def esc(b):
            out = ''; 
            for i, c in enumerate(b):
                nxt = b[i + 1] if i + 1 < len(b) else 0
                out += chr(c) if 32 <= c < 127 and c not in (34, 92) else ('\\%03o' % c if 48 <= nxt <= 55 else '\\%o' % c)
            return out
        return [esc(p.encode()), esc(p.encode('utf-16-le'))]
    pf = [t for p in phrases for t in text_forms(p)]
    net, ports, plain, libs, relative = [], [], [], set(), set()
    labels = E('local').split(); proxies = E('proxyl').split()
    phost, pport = E('proxy').rsplit(':', 1); stray, reached = [], 0
    lookups = []
    for label in labels + proxies:
        for line in trace(label):
            m = inet.search(line)
            if m:
                call, port, host = m[1], int(m[2]), m[3] or m[4]
                if call == 'bind' and port == 0: pass
                elif label in proxies:
                    if (host.replace('::ffff:', ''), str(port)) == (phost, pport) and call == 'connect': reached += 1
                    elif port == 53: lookups.append(f'{label}: DNS query to {host}')
                    else: stray.append(f'{label}: {call} {host}:{port}')
                else: net.append(f'{label}: {call} {host}:{port}')
            # nscd alone proves nothing: programs ask it for the user's name. A host lookup also reads these files.
            if label in proxies and re.search(r'connect\(.*(io\.systemd\.Resolve|systemd/resolve)', line): lookups.append(f'{label}: asked the system resolver')
            if label in labels and re.search(r'connect\(.*(nscd/socket|io\.systemd\.Resolve|systemd/resolve)', line) and 'nscd' not in line: net.append(f'{label}: asked the system resolver')
            if label in proxies and re.search(r'open(?:at)?\(.*"/etc/(resolv\.conf|hosts)"', line): lookups.append(f'{label}: read {re.search(chr(34) + "(/etc/[^" + chr(34) + "]*)", line)[1]}, as a host lookup does')
            m = listen.search(line)
            if m and 'UNIX' not in (m[2] or ''): ports.append(f'{label}: {(m[2] or "socket")}')
            m = opened.search(line)
            if m:
                if not m[1].startswith('/'): relative.add(m[1])
                elif int(m[2]) >= 0: libs.add(os.path.normpath(m[1]))
            if pf and any(t in line for t in pf) and 'execve' not in line:
                w = wrote.search(line)
                if w: plain.append(f'{label}: {w[1] or "a file"}')
    note('FAIL' if net else 'PASS', 'Network with default settings', some(net) or f'no connection or lookup tried in {len(labels)} runs')
    note('FAIL' if ports else 'PASS', 'Listening ports', some(ports) or 'none opened')
    if proxies:
        bad = stray + lookups
        note('FAIL' if bad or not reached else 'PASS', 'Dead proxy', some(bad) or (f'{reached} attempts, all to the proxy; no direct connection, no local lookup' if reached else 'the runs never tried the proxy'))
    else: note('SKIP', 'Dead proxy', 'no proxy run given')
    if phrases: note('FAIL' if plain else 'PASS', 'Test phrase in any write', some(plain) or 'no system call wrote it, not even to a file deleted later')
    system = ('/usr/', '/lib/', '/lib64/', '/etc/')
    odd = [l for l in libs if not l.startswith(package + '/') and not l.startswith(system)]
    note('FAIL' if odd else 'PASS', 'Libraries loaded', (some(o.replace(work + '/', '').replace(E('HOME'), '~') for o in odd) + ' loaded from outside the package and the system folders') if odd else f'{len(libs)} files, all from the package or the system folders')
    note('FAIL' if relative else 'PASS', 'Libraries looked for in the working folder', some(relative) or 'none')

# 4. native libraries and package permissions
weak, paths, noexec = {}, [], []; elf = 0; writable = []; suid = []
for d, dirs, files in os.walk(package):
    for f in files + dirs:
        p = os.path.join(d, f); s = os.lstat(p)
        if stat.S_ISLNK(s.st_mode): continue
        if s.st_mode & 0o002: writable.append(f)
        if s.st_mode & 0o6000: suid.append(f)
    for f in files:
        p = os.path.join(d, f)
        if os.path.islink(p) or open(p, 'rb').read(4) != b'\x7fELF': continue
        elf += 1
        out = subprocess.run(['readelf', '-lWd', p], capture_output=True, text=True).stdout
        kind = open(p, 'rb').read(18)[16]
        syms = subprocess.run(['readelf', '-W', '--dyn-syms', p], capture_output=True, text=True).stdout
        if 'GNU_RELRO' not in out: weak.setdefault('no RELRO', []).append(f)
        elif not re.search(r'BIND_NOW|Flags:.*NOW', out): weak.setdefault('RELRO only partial (no BIND_NOW)', []).append(f)
        if '__stack_chk_fail' not in syms: weak.setdefault('no stack protector symbol (normal for tiny or Rust libraries)', []).append(f)
        if kind != 3: weak.setdefault('not position independent', []).append(f)
        if re.search(r'GNU_STACK.* RWE', out): noexec.append(f)
        for r in re.findall(r'R(?:UN)?PATH\).*\[(.*)\]', out):
            for part in r.split(':'):
                if not part.startswith('$ORIGIN'): paths.append(f'{f}: "{part}"')
note('FAIL' if noexec else 'PASS', 'Executable stack', some(noexec) or f'none in {elf} binaries')
note('FAIL' if paths else 'PASS', 'Library search paths', some(paths) or 'only folders beside the library itself')
hard = [k for k in weak if k in ('no RELRO', 'not position independent')]
for k, v in weak.items(): note('FAIL' if k in hard else 'INFO', 'Hardening: ' + k, f'{len(v)}: {some(v, 6)}')
note('FAIL' if writable or suid else 'PASS', 'Package permissions', some(writable + suid) or 'nothing world-writable, no setuid files')

# 5. package contents
allow = re.compile(E('allow').encode()); keys = re.compile(rb'-----BEGIN [A-Z ]*PRIVATE KEY-----\s*[A-Za-z0-9+/]{40}|AKIA[0-9A-Z]{16}\b|\bgh[pousr]_[A-Za-z0-9]{36}|\bAIza[0-9A-Za-z_-]{35}|\bxox[abprs]-[0-9]{8,}|\bsk-[A-Za-z0-9]{32,}|\bhf_[A-Za-z0-9]{34}')
home = re.compile(re.escape(E('HOME')).encode() + rb'/[\x21-\x7e]{0,60}')
found, homes, tests = [], {}, []
def look(name, blob):
    for m in keys.finditer(blob):
        if not allow.search(m[0]): found.append(name)
    h = home.findall(blob)
    if h: homes[name] = len(h)
def test_name(n): return not re.search(E("allow"), n) and re.search(r'(^|/)(test|tests|fixtures)/|Test(Kt)?\.class$|\.(gguf|kdf|db|env|pem|p12|jks|keystore)$', n) and not re.search(r'^(org|com|kotlin|javax?|okhttp3|androidx)/', n)
for d, _, files in os.walk(package):
    for f in files:
        p = os.path.join(d, f)
        if os.path.islink(p): continue
        rel = os.path.relpath(p, package)
        if '/legal/' in rel: continue
        if test_name(rel): tests.append(rel)
        if f.endswith('.jar'):
            with zipfile.ZipFile(p) as z:
                for i in z.infolist():
                    if i.is_dir(): continue
                    if test_name(i.filename): tests.append(f + '!' + i.filename)
                    look(f.split('-')[0] + '!' + i.filename, z.read(i))
        else: look(f, open(p, 'rb').read())
note('FAIL' if found else 'PASS', 'Keys in the package', some(found) or 'none (well-known key formats)')
note('FAIL' if tests else 'PASS', 'Test data in the package', some(tests) or 'none by name')
note('FAIL' if homes else 'PASS', 'Personal paths in the package', (f'the build folder\'s path is in {len(homes)} files: ' + some(homes)) if homes else 'none')

# 6. dependencies
libs = []
if E('deps') and os.path.isfile(E('deps')): libs = sorted({l.strip() for l in open(E('deps')) if l.count(':') == 2})
else:
    for d, _, files in os.walk(package): libs += [f[:-4] for f in files if f.endswith('.jar')]
rel = os.path.join(package, '')
java = next((os.path.join(d, 'release') for d, _, fs in os.walk(package) if 'release' in fs), None)
if java: note('INFO', 'Java runtime', ' '.join(l.strip() for l in open(java) if l.startswith(('JAVA_VERSION=', 'IMPLEMENTOR=', 'JAVA_RUNTIME_VERSION='))))
advis = []
if E('advisories') == '1' and E('deps'):
    try:
        q = [{'package': {'ecosystem': 'Maven', 'name': ':'.join(l.split(':')[:2])}, 'version': l.split(':')[2]} for l in libs]
        r = urllib.request.Request('https://api.osv.dev/v1/querybatch', json.dumps({'queries': q}).encode(), {'Content-Type': 'application/json', 'User-Agent': 'dependency-check'})
        answers = json.load(urllib.request.urlopen(r, timeout=30))['results']
        for l, a in zip(libs, answers):
            for v in a.get('vulns', []):
                d = json.load(urllib.request.urlopen(urllib.request.Request('https://api.osv.dev/v1/vulns/' + v['id'], headers={'User-Agent': 'dependency-check'}), timeout=30))
                advis.append(f"{l}: {v['id']} {(d.get('database_specific') or {}).get('severity', '')} {d.get('summary', '')}")
        note('FAIL' if advis else 'PASS', 'Known vulnerabilities', '; '.join(advis) or f'none for {len(libs)} libraries at osv.dev')
    except Exception as e: note('SKIP', 'Known vulnerabilities', f'the lookup failed: {type(e).__name__}')
else: note('SKIP', 'Known vulnerabilities', 'not asked for (--advisories with --deps)')
with open(E('results'), 'a') as f:
    for r in rows: f.write('\t'.join(r) + '\n')
open(os.path.join(work, 'libs'), 'w').write('\n'.join(libs))
PY
[[ $? -eq 0 ]] || note FAIL "The audit itself" "a part of it stopped with an error"

fails=$(grep -c '^FAIL' "$results" || true)
{
  echo "# Desktop security audit"; echo
  echo "$(date -u +%FT%TZ), $(basename "$app"), $(grep -c '^PASS' "$results") passed, $fails failed, $(grep -c '^SKIP' "$results") not run."; echo
  echo "| Result | Check | Detail |"; echo "| --- | --- | --- |"
  sed 's/|/\\|/g' "$results" | awk -F'\t' '{printf "| %s | %s | %s |\n", $1, $2, $3}'
  echo; echo "## Libraries"; echo; sed 's/^/- /' "$work/libs" 2>/dev/null; echo
} > "$report"
cut -c1-300 "$results" | column -t -s $'\t' -l 3 2>/dev/null || cat "$results"
echo "report: $report"
((fails == 0))
