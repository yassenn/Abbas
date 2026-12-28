# Release benchmark (adb-driven, project-agnostic)

One tool, `bench.py` (Python 3, standard library only), and one config file,
`bench.config.json`, which holds every project-specific value: application id,
scenarios, thresholds, result folder. To use it in another project, copy this folder
and edit the config.

## Rule

Run it before every major release, on the same phone, cool and idle, and compare with
the previous release's file. A release with an unexplained regression does not ship.

```bash
python3 scripts/bench/bench.py run --label release --phone-is-free
```

```bash
python3 scripts/bench/bench.py compare docs/perf/releases/<previous>.json docs/perf/releases/<new>.json
```

`compare` prints a before/after table and exits 1 when any metric is worse by more than
its threshold (10 % by default, per-metric overrides in the config). `--strict` also
fails when a metric measured before is missing now. `run --compare <file>` does both.

## What it measures

| Scenario type | Measures | How |
|---|---|---|
| `package` | installed APK size | `pm path` + `stat` |
| `cold_start` | cold start time, N runs | `am force-stop`, `am start -W` |
| `warm_start` | return to the app from the home screen | home intent, `am start -W` |
| `memory` | idle memory after a cold start (total PSS, native, Java, graphics) | `dumpsys meminfo` |
| `frames` | launch frame times and janky share | `dumpsys gfxinfo` |
| `instrument` | whatever the app's own instrumented benchmark class reports as numeric `key=value` (for Alal: `SpeedBenchTest`: model load, first token, tokens per second, voice) | `am instrument` |
| `logcat` | numbers from one log line matched by a pattern, after an `am` trigger | `logcat -d` |
| `host_cmd` | `name=number` lines printed by a command on this computer (host benchmarks of the Rust core) | subprocess |

Only numbers are kept. Text from the phone never enters a result file, apart from keys
named in a scenario's `keep_text` (for example the model id).

## Safety

- It never taps, swipes or types. It starts and stops the app, so it takes the screen:
  device scenarios refuse to run without `--phone-is-free`.
- Guards refuse a hot phone (battery above 38 C or any thermal status), a battery under
  30 % and a dark screen; `--force` overrides and records a warning in the result.
- `instrument` needs the app's test APK installed; it is off in the default config.

## Result files

One JSON file per run in `docs/perf/releases/` (schema 1): project, label, app version,
device, phone state before and after, and for each metric the unit, the better
direction, every run, median, min, max and p90. Old `key=value` files from
`scripts/phone-speed-bench.sh` convert with `bench.py import-kv <file>`.

## Tests

```bash
python3 scripts/bench/tests/test_bench.py
```

The tests use a stand-in for adb, so they need no phone.
