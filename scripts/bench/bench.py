#!/usr/bin/env python3
"""Release benchmark for an Android app, driven from a computer over adb.

Project-agnostic: every project-specific value (application id, scenarios, thresholds,
result folder) lives in one JSON config file. Standard library only.

Commands
  run       measure the configured scenarios and write one JSON result file
  compare   compare two result files; exit 1 on a regression beyond the threshold
  import-kv turn an old key=value result file into the JSON result format
  list      list the result files in the result folder, oldest first

The tool never taps, swipes or types on the phone. It starts and stops the app, runs
the app's own instrumented benchmark class and reads system reports (dumpsys, logcat
lines matched by patterns from the config). Starting the app takes the screen away from
whoever holds the phone, so every device scenario needs --phone-is-free.

Exit codes: 0 ok, 1 regression, 2 usage or config error, 3 no phone, 4 app missing,
5 a scenario failed, 6 a guard refused to run (hot phone, low battery, screen off).
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import shlex
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

SCHEMA = 1


class BenchError(Exception):
    def __init__(self, code: int, msg: str):
        super().__init__(msg)
        self.code = code


# ----------------------------------------------------------------------------- config

def load_config(path: Path) -> dict:
    try:
        cfg = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise BenchError(2, f"cannot read config {path}: {e}")
    for key in ("project", "scenarios"):
        if key not in cfg:
            raise BenchError(2, f"config {path} has no '{key}'")
    cfg["_root"] = str(path.resolve().parent)
    return cfg


def results_dir(cfg: dict) -> Path:
    d = Path(cfg.get("results_dir", "results"))
    return d if d.is_absolute() else (Path(cfg["_root"]) / d).resolve()


# -------------------------------------------------------------------------------- adb

class Adb:
    def __init__(self, binary: str | None, serial: str | None):
        self.binary = binary or os.environ.get("ADB") or shutil.which("adb") or ""
        if not self.binary:
            for d in (os.environ.get("ANDROID_HOME", ""), str(Path.home() / "Android/Sdk")):
                cand = Path(d) / "platform-tools" / "adb"
                if d and cand.exists():
                    self.binary = str(cand)
                    break
        if not self.binary:
            raise BenchError(3, "adb not found (set ADB or ANDROID_HOME)")
        self.serial = serial or os.environ.get("ANDROID_SERIAL")

    def raw(self, *args: str, timeout: float = 120) -> str:
        cmd = shlex.split(self.binary) + (["-s", self.serial] if self.serial else []) + list(args)
        try:
            p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, errors="replace")
        except subprocess.TimeoutExpired:
            raise BenchError(5, f"adb timed out: {' '.join(args[:4])}")
        return (p.stdout + p.stderr).replace("\r", "")

    def shell(self, command: str, timeout: float = 120) -> str:
        return self.raw("shell", command, timeout=timeout)

    def pick_device(self) -> None:
        cmd = shlex.split(self.binary) + ["devices"]
        out = subprocess.run(cmd, capture_output=True, text=True).stdout
        devs = [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]
        if self.serial:
            if self.serial not in devs:
                raise BenchError(3, f"phone {self.serial} is not connected")
            return
        if len(devs) != 1:
            raise BenchError(3, f"need exactly one authorised phone (or --serial); found {len(devs)}")
        self.serial = devs[0]


# ---------------------------------------------------------------------------- metrics

def direction_for(name: str, cfg: dict) -> str:
    """'lower' or 'higher' is better. Config wins, then the name's suffix."""
    explicit = cfg.get("metric_direction", {})
    if name in explicit:
        return explicit[name]
    higher = ("_per_s", "_per_sec", "_fps", "_tok_s", "_score", "_rate", "_reused_tokens")
    return "higher" if name.endswith(higher) else "lower"


def unit_for(name: str) -> str:
    for suffix, unit in (("_ms", "ms"), ("_kb", "kB"), ("_bytes", "bytes"), ("_per_s", "1/s"),
                         ("_pct", "%"), ("_c", "C"), ("_tokens", "tokens"), ("_s", "s")):
        if name.endswith(suffix):
            return unit
    return ""


def summarise(runs: list[float]) -> dict:
    s = sorted(runs)
    p90 = s[min(len(s) - 1, int(round(0.9 * (len(s) - 1))))]
    return {"n": len(s), "median": statistics.median(s), "min": s[0], "max": s[-1], "p90": p90,
            "runs": runs}


class Collector:
    def __init__(self, cfg: dict):
        self.cfg = cfg
        self.values: dict[str, list[float]] = {}
        self.text: dict[str, str] = {}

    def add(self, name: str, value: float) -> None:
        self.values.setdefault(name, []).append(float(value))

    def metrics(self) -> dict:
        out = {}
        for name, runs in self.values.items():
            m = summarise(runs)
            m["unit"] = unit_for(name)
            m["better"] = direction_for(name, self.cfg)
            out[name] = m
        return out


# ----------------------------------------------------------------------------- guards

def device_state(adb: Adb) -> dict:
    bat = adb.shell("dumpsys battery")
    temp = re.search(r"^\s*temperature:\s*(\d+)", bat, re.M)
    level = re.search(r"^\s*level:\s*(\d+)", bat, re.M)
    thermal = re.search(r"Thermal Status:\s*(\d+)", adb.shell("dumpsys thermalservice"))
    awake = "mWakefulness=Awake" in adb.shell("dumpsys power")
    return {
        "battery_temp_c": int(temp.group(1)) / 10 if temp else None,
        "battery_level_pct": int(level.group(1)) if level else None,
        "thermal_status": int(thermal.group(1)) if thermal else None,
        "screen_awake": awake,
    }


def check_guards(state: dict, cfg: dict, force: bool) -> list[str]:
    g = cfg.get("guards", {})
    problems = []
    t, lvl, th = state["battery_temp_c"], state["battery_level_pct"], state["thermal_status"]
    if t is not None and t > g.get("max_battery_temp_c", 38):
        problems.append(f"battery is {t} C (limit {g.get('max_battery_temp_c', 38)})")
    if lvl is not None and lvl < g.get("min_battery_level_pct", 30):
        problems.append(f"battery level {lvl}% (minimum {g.get('min_battery_level_pct', 30)})")
    if th is not None and th > g.get("max_thermal_status", 0):
        problems.append(f"thermal status {th} (limit {g.get('max_thermal_status', 0)})")
    if g.get("require_screen_awake", True) and not state["screen_awake"]:
        problems.append("screen is off (start times are not comparable)")
    if problems and not force:
        raise BenchError(6, "refusing to measure: " + "; ".join(problems) + " (use --force to override)")
    return problems


# -------------------------------------------------------------------------- scenarios

def launcher(adb: Adb, app: str) -> str:
    out = adb.shell(f"cmd package resolve-activity --brief {app}").strip().splitlines()
    comp = out[-1].strip() if out else ""
    if "/" not in comp:
        raise BenchError(4, f"{app} has no launcher activity (is it installed?)")
    return comp


def start_and_time(adb: Adb, comp: str) -> dict:
    out = adb.shell(f"am start -W -n {comp}")
    return {k: int(v) for k, v in re.findall(r"^(TotalTime|WaitTime):\s*(\d+)", out, re.M)}


def go_home(adb: Adb) -> None:
    adb.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")


def sc_cold_start(adb, app, sc, col, cfg):
    comp = launcher(adb, app)
    for _ in range(sc.get("repeats", 5)):
        adb.shell(f"am force-stop {app}")
        time.sleep(sc.get("pause_s", 1.5))
        t = start_and_time(adb, comp)
        if "TotalTime" in t:
            col.add("cold_start_ms", t["TotalTime"])
        if "WaitTime" in t:
            col.add("cold_start_wait_ms", t["WaitTime"])
    go_home(adb)


def sc_warm_start(adb, app, sc, col, cfg):
    comp = launcher(adb, app)
    start_and_time(adb, comp)
    time.sleep(sc.get("settle_s", 2))
    for _ in range(sc.get("repeats", 5)):
        go_home(adb)
        time.sleep(sc.get("pause_s", 1.5))
        t = start_and_time(adb, comp)
        if "TotalTime" in t:
            col.add("warm_start_ms", t["TotalTime"])
    go_home(adb)


MEMINFO_ROWS = {"TOTAL PSS": "mem_total_pss_kb", "TOTAL": "mem_total_pss_kb",
                "Native Heap": "mem_native_heap_kb", "Java Heap": "mem_java_heap_kb",
                "Graphics": "mem_graphics_kb", "Code": "mem_code_kb"}


def parse_meminfo(text: str) -> dict:
    out: dict[str, int] = {}
    summary = text.split("App Summary", 1)
    body = summary[1] if len(summary) == 2 else text
    for label, name in MEMINFO_ROWS.items():
        m = re.search(rf"^\s*{re.escape(label)}:?\s+(\d+)", body, re.M)
        if m and name not in out:
            out[name] = int(m.group(1))
    return out


def sc_memory(adb, app, sc, col, cfg):
    comp = launcher(adb, app)
    for _ in range(sc.get("repeats", 3)):
        adb.shell(f"am force-stop {app}")
        time.sleep(1)
        start_and_time(adb, comp)
        time.sleep(sc.get("settle_s", 8))
        for name, v in parse_meminfo(adb.shell(f"dumpsys meminfo {app}")).items():
            col.add(name.replace("mem_", "mem_idle_"), v)
    go_home(adb)


def parse_gfxinfo(text: str) -> dict:
    out = {}
    m = re.search(r"Total frames rendered:\s*(\d+)", text)
    if m:
        out["frames_total"] = int(m.group(1))
    m = re.search(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)", text)
    if m:
        out["frames_janky_pct"] = float(m.group(1))
    for p in (50, 90, 95, 99):
        m = re.search(rf"{p}th percentile:\s*(\d+)ms", text)
        if m:
            out[f"frame_p{p}_ms"] = int(m.group(1))
    return out


def sc_frames(adb, app, sc, col, cfg):
    """Frame statistics of the launch and the first idle seconds (no scrolling: no input)."""
    comp = launcher(adb, app)
    for _ in range(sc.get("repeats", 3)):
        adb.shell(f"am force-stop {app}")
        time.sleep(1)
        adb.shell(f"dumpsys gfxinfo {app} reset")
        start_and_time(adb, comp)
        time.sleep(sc.get("settle_s", 5))
        for name, v in parse_gfxinfo(adb.shell(f"dumpsys gfxinfo {app}")).items():
            if name != "frames_total":
                col.add("launch_" + name, v)
    go_home(adb)


def sc_package(adb, app, sc, col, cfg):
    paths = re.findall(r"^package:(\S+)", adb.shell(f"pm path {app}"), re.M)
    total = 0
    for p in paths:
        m = re.search(r"^(\d+)\s*$", adb.shell(f"stat -c %s {p}"), re.M)
        total += int(m.group(1)) if m else 0
    if total:
        col.add("apk_size_bytes", total)


def sc_instrument(adb, app, sc, col, cfg):
    """Runs the app's own instrumented benchmark class and collects numeric key=value."""
    runner = sc.get("runner", f"{app}.test/androidx.test.runner.AndroidJUnitRunner")
    if runner.split("/")[0] not in adb.shell("pm list instrumentation"):
        raise BenchError(5, f"test APK for {runner} is not installed")
    extras = " ".join(f"-e {shlex.quote(k)} {shlex.quote(str(v))}" for k, v in sc.get("args", {}).items())
    prefix = sc.get("prefix", "")
    skip = {"class", "current", "id", "numtests", "stream", "test", "stack"}
    ok = True
    for _ in range(sc.get("repeats", 1)):
        out = adb.shell(f"am instrument -w -r {extras} -e class {sc['class']} {runner}",
                        timeout=sc.get("timeout_s", 1800))
        ok = ok and "\nOK (" in out
        for k, v in re.findall(r"^INSTRUMENTATION_STATUS: ([A-Za-z0-9_]+)=(.*)$", out, re.M):
            if k in skip:
                continue
            if re.fullmatch(r"-?\d+(\.\d+)?", v.strip()):
                col.add(prefix + k, float(v))
            elif k in sc.get("keep_text", []):
                col.text[prefix + k] = v.strip()
    if not ok:
        raise BenchError(5, f"instrumented benchmark {sc['class']} did not finish cleanly")


def sc_logcat(adb, app, sc, col, cfg):
    """Starts something with an am command from the config, then waits for one logcat line.

    The pattern's named groups become metrics. Only numbers are kept, so a line that also
    carried text could not leak into a result file.
    """
    pattern = re.compile(sc["pattern"])
    tag = sc.get("tag", "*")
    for _ in range(sc.get("repeats", 3)):
        if sc.get("cold", True):
            adb.shell(f"am force-stop {app}")
            time.sleep(1)
        adb.raw("logcat", "-c")
        adb.shell(sc["trigger"].replace("{app}", app))
        deadline = time.time() + sc.get("timeout_s", 60)
        found = None
        while time.time() < deadline and not found:
            time.sleep(sc.get("poll_s", 1))
            for line in adb.raw("logcat", "-d", "-s", f"{tag}:V").splitlines():
                m = pattern.search(line)
                if m:
                    found = m
                    break
        if not found:
            raise BenchError(5, f"logcat scenario '{sc['name']}': no matching line in time")
        for k, v in found.groupdict().items():
            if v is not None and re.fullmatch(r"-?\d+(\.\d+)?", v):
                col.add(k, float(v))
    go_home(adb)


def sc_host_cmd(adb, app, sc, col, cfg):
    """Runs a command on this computer and reads 'name=number' lines from its output."""
    for _ in range(sc.get("repeats", 1)):
        cwd = (Path(cfg["_root"]) / sc.get("cwd", ".")).resolve()
        p = subprocess.run(sc["command"], shell=True, cwd=cwd,
                           capture_output=True, text=True, timeout=sc.get("timeout_s", 1800))
        if p.returncode != 0:
            raise BenchError(5, f"host command failed ({p.returncode}): {sc['command']}")
        for k, v in re.findall(r"^([A-Za-z0-9_]+)=(-?\d+(?:\.\d+)?)\s*$", p.stdout, re.M):
            col.add(sc.get("prefix", "") + k, float(v))


SCENARIOS = {"cold_start": sc_cold_start, "warm_start": sc_warm_start, "memory": sc_memory,
             "frames": sc_frames, "package": sc_package, "instrument": sc_instrument,
             "logcat": sc_logcat, "host_cmd": sc_host_cmd}
NEEDS_PHONE = set(SCENARIOS) - {"host_cmd"}
TAKES_SCREEN = NEEDS_PHONE - {"package"}


# --------------------------------------------------------------------------- commands

def cmd_run(args, cfg) -> int:
    wanted = [s for s in cfg["scenarios"] if s.get("enabled", True)]
    if args.only:
        names = set(args.only.split(","))
        wanted = [s for s in cfg["scenarios"] if s["name"] in names]
        if not wanted:
            raise BenchError(2, f"no scenario named {args.only}")
    for s in wanted:
        if s["type"] not in SCENARIOS:
            raise BenchError(2, f"scenario '{s['name']}': unknown type '{s['type']}'")
    col = Collector(cfg)
    result = {"schema": SCHEMA, "project": cfg["project"], "label": args.label,
              "started_at": dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds"),
              "scenarios_run": [], "scenarios_failed": [], "warnings": []}
    adb = None
    app = cfg.get("app_id", "")
    if any(s["type"] in NEEDS_PHONE for s in wanted):
        if any(s["type"] in TAKES_SCREEN for s in wanted) and not args.phone_is_free:
            raise BenchError(2, "these scenarios start the app on the phone: confirm nobody is "
                                "using it and pass --phone-is-free")
        adb = Adb(args.adb, args.serial)
        adb.pick_device()
        if not re.search(r"^package:", adb.shell(f"pm path {app}"), re.M):
            raise BenchError(4, f"{app} is not installed on the phone")
        pkg = adb.shell(f"dumpsys package {app}")
        vn = re.search(r"versionName=(\S+)", pkg)
        vc = re.search(r"versionCode=(\d+)", pkg)
        result["app"] = {"id": app, "version_name": vn.group(1) if vn else None,
                         "version_code": int(vc.group(1)) if vc else None}
        result["device"] = {"model": adb.shell("getprop ro.product.model").strip(),
                            "android": adb.shell("getprop ro.build.version.release").strip(),
                            "soc": adb.shell("getprop ro.soc.model").strip()}
        state = device_state(adb)
        result["state_before"] = state
        result["warnings"] += check_guards(state, cfg, args.force)
    status = 0
    for s in wanted:
        print(f"[bench] {s['name']} ({s['type']})", file=sys.stderr)
        try:
            SCENARIOS[s["type"]](adb, app, s, col, cfg)
            result["scenarios_run"].append(s["name"])
        except BenchError as e:
            print(f"[bench]   FAILED: {e}", file=sys.stderr)
            result["scenarios_failed"].append({"name": s["name"], "error": str(e)})
            status = 5
    if adb:
        result["state_after"] = device_state(adb)
    result["metrics"] = col.metrics()
    if col.text:
        result["info"] = col.text
    out_dir = Path(args.out) if args.out else results_dir(cfg)
    out_dir.mkdir(parents=True, exist_ok=True)
    version = (result.get("app") or {}).get("version_name") or "host"
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    path = out_dir / f"bench-{safe(version)}-{safe(args.label)}-{stamp}.json"
    path.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(path)
    if args.compare:
        rc = compare_files(Path(args.compare), path, cfg, args.threshold, strict=False)
        status = status or rc
    return status


def safe(s: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "-", s).strip("-") or "x"


def load_result(path: Path) -> dict:
    try:
        r = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise BenchError(2, f"cannot read result {path}: {e}")
    if r.get("schema") != SCHEMA or "metrics" not in r:
        raise BenchError(2, f"{path} is not a schema-{SCHEMA} result file")
    return r


def compare_results(before: dict, after: dict, cfg: dict, threshold: float | None) -> tuple[list, list, list]:
    """Returns (rows, regressions, missing). A row: name, before, after, change %, verdict."""
    default = threshold if threshold is not None else cfg.get("regression_threshold_pct", 10)
    per_metric = {} if threshold is not None else cfg.get("metric_threshold_pct", {})
    ignore = set(cfg.get("compare_ignore", []))
    rows, regressions = [], []
    for name, b in before["metrics"].items():
        if name in ignore or name not in after["metrics"]:
            continue
        a = after["metrics"][name]
        bv, av = b["median"], a["median"]
        if bv == 0:
            change = 0.0 if av == 0 else float("inf")
        else:
            change = (av - bv) * 100.0 / abs(bv)
        better = a.get("better") or direction_for(name, cfg)
        worse_by = change if better == "lower" else -change
        limit = per_metric.get(name, default)
        verdict = "REGRESSION" if worse_by > limit else ("improved" if worse_by < -limit else "same")
        rows.append((name, bv, av, change, verdict))
        if verdict == "REGRESSION":
            regressions.append(name)
    missing = [n for n in before["metrics"] if n not in after["metrics"] and n not in ignore]
    return rows, regressions, missing


def compare_files(before_p: Path, after_p: Path, cfg: dict, threshold: float | None, strict: bool) -> int:
    before, after = load_result(before_p), load_result(after_p)
    rows, regressions, missing = compare_results(before, after, cfg, threshold)

    def ident(r):
        return f"{(r.get('app') or {}).get('version_name', '?')} [{r.get('label', '')}] {(r.get('device') or {}).get('model', '')}"

    print(f"before: {ident(before)}\nafter:  {ident(after)}")
    if (before.get("device") or {}).get("model") != (after.get("device") or {}).get("model"):
        print("WARNING: different devices; the numbers are not comparable")
    print(f"{'metric':<34}{'before':>12}{'after':>12}{'change':>10}  verdict")
    for name, bv, av, change, verdict in rows:
        print(f"{name:<34}{bv:>12g}{av:>12g}{change:>+9.1f}%  {verdict}")
    for n in missing:
        print(f"{n:<34}{'(measured before, missing now)':>34}")
    if not rows:
        print("no metric in common")
        return 1 if strict else 0
    if regressions:
        print(f"\nREGRESSION in {len(regressions)} metric(s): {', '.join(regressions)}")
        return 1
    if strict and missing:
        print(f"\nSTRICT: {len(missing)} metric(s) missing")
        return 1
    print("\nno regression beyond the threshold")
    return 0


def cmd_compare(args, cfg) -> int:
    return compare_files(Path(args.before), Path(args.after), cfg, args.threshold, args.strict)


def cmd_import_kv(args, cfg) -> int:
    col = Collector(cfg)
    info = {}
    for line in Path(args.file).read_text(encoding="utf-8", errors="replace").splitlines():
        if "=" not in line:
            continue
        k, v = line.split("=", 1)
        k, v = k.strip(), v.strip()
        if k == "app_start_median_ms":
            continue
        if k == "app_start_runs_ms":
            for x in v.split(","):
                col.add("cold_start_ms", float(x))
        elif re.fullmatch(r"-?\d+(\.\d+)?", v) and re.fullmatch(r"[A-Za-z0-9_]+", k):
            col.add(k, float(v))
        else:
            info[k] = v
    result = {"schema": SCHEMA, "project": cfg["project"], "label": info.pop("label", args.label),
              "imported_from": Path(args.file).name,
              "app": {"id": cfg.get("app_id"), "version_name": info.pop("app_version", None)},
              "device": {"model": info.pop("device", None)},
              "metrics": col.metrics(), "info": info}
    out = Path(args.out) if args.out else results_dir(cfg) / f"bench-{safe(result['app']['version_name'] or 'unknown')}-{safe(result['label'])}-imported.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(out)
    return 0


def cmd_list(args, cfg) -> int:
    for p in sorted(results_dir(cfg).glob("bench-*.json"), key=lambda p: p.stat().st_mtime):
        try:
            r = load_result(p)
        except BenchError:
            continue
        print(f"{p.name}\t{(r.get('app') or {}).get('version_name')}\t{r.get('label')}\t{len(r['metrics'])} metrics")
    return 0


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", default=str(Path(__file__).with_name("bench.config.json")))
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--label", default="run")
    r.add_argument("--only", help="comma-separated scenario names")
    r.add_argument("--out", help="result folder (default: results_dir from the config)")
    r.add_argument("--compare", help="earlier result file to compare with after the run")
    r.add_argument("--threshold", type=float)
    r.add_argument("--serial")
    r.add_argument("--adb")
    r.add_argument("--phone-is-free", action="store_true")
    r.add_argument("--force", action="store_true", help="measure even when a guard objects")
    c = sub.add_parser("compare")
    c.add_argument("before")
    c.add_argument("after")
    c.add_argument("--threshold", type=float, help="one threshold in %% for every metric")
    c.add_argument("--strict", action="store_true", help="also fail when a metric is missing")
    i = sub.add_parser("import-kv")
    i.add_argument("file")
    i.add_argument("--label", default="imported")
    i.add_argument("--out")
    sub.add_parser("list")
    args = ap.parse_args(argv)
    try:
        cfg = load_config(Path(args.config))
        return {"run": cmd_run, "compare": cmd_compare, "import-kv": cmd_import_kv, "list": cmd_list}[args.cmd](args, cfg)
    except BenchError as e:
        print(f"bench: {e}", file=sys.stderr)
        return e.code


if __name__ == "__main__":
    sys.exit(main())
