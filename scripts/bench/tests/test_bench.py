#!/usr/bin/env python3
"""Tests for bench.py. Run: python3 scripts/bench/tests/test_bench.py (no phone needed)."""
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import bench  # noqa: E402

FAKE = f"{sys.executable} {HERE / 'fake_adb.py'}"


def config(tmp: Path, scenarios) -> Path:
    cfg = {"project": "fake", "app_id": "fake.app", "results_dir": "results",
           "regression_threshold_pct": 10, "metric_threshold_pct": {"apk_size_bytes": 5},
           "scenarios": scenarios}
    p = tmp / "cfg.json"
    p.write_text(json.dumps(cfg))
    return p


def run(argv):
    out, err = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
        code = bench.main(argv)
    return code, out.getvalue(), err.getvalue()


ALL = [
    {"name": "package", "type": "package"},
    {"name": "cold", "type": "cold_start", "repeats": 3, "pause_s": 0},
    {"name": "warm", "type": "warm_start", "repeats": 2, "pause_s": 0, "settle_s": 0},
    {"name": "mem", "type": "memory", "repeats": 1, "settle_s": 0},
    {"name": "frames", "type": "frames", "repeats": 1, "settle_s": 0},
    {"name": "inapp", "type": "instrument", "class": "x.Bench",
     "runner": "fake.app.test/androidx.test.runner.AndroidJUnitRunner", "keep_text": ["model"]},
    {"name": "log", "type": "logcat", "tag": "BenchTag", "repeats": 1, "poll_s": 0,
     "trigger": "am start -W -n {app}/.MainActivity", "pattern": r"first_token_ms=(?P<first_token_ms>\d+)"},
    {"name": "host", "type": "host_cmd", "command": "echo search_p50_ms=1.5; echo noise", "prefix": "host_"},
]


class BenchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        os.environ.pop("FAKE_ADB_START_MS", None)
        os.environ.pop("FAKE_ADB_TEMP", None)
        # bench sleeps a second between force-stop and start in some scenarios
        bench.time.sleep = lambda s: None

    def measure(self, label, scenarios=ALL, extra=()):
        cfg = config(self.tmp, scenarios)
        code, out, err = run(["--config", str(cfg), "run", "--label", label, "--adb", FAKE,
                              "--phone-is-free", *extra])
        path = Path(out.strip().splitlines()[0]) if out.strip() else None
        return code, path, out, err, cfg

    def test_full_run_collects_every_scenario(self):
        code, path, _, err, _ = self.measure("a")
        self.assertEqual(code, 0, err)
        r = json.loads(path.read_text())
        m = r["metrics"]
        self.assertEqual(r["app"]["version_name"], "2.0.19")
        self.assertEqual(r["app"]["version_code"], 279)
        self.assertEqual(m["cold_start_ms"]["runs"], [400, 400, 400])
        self.assertEqual(m["warm_start_ms"]["n"], 2)
        self.assertEqual(m["apk_size_bytes"]["median"], 52000000)
        self.assertEqual(m["mem_idle_total_pss_kb"]["median"], 150000)
        self.assertEqual(m["mem_idle_native_heap_kb"]["median"], 30000)
        self.assertEqual(m["launch_frames_janky_pct"]["median"], 5.0)
        self.assertEqual(m["launch_frame_p90_ms"]["median"], 12)
        self.assertEqual(m["tokens_per_s"]["better"], "higher")
        self.assertEqual(m["ttft_cold_ms"]["better"], "lower")
        self.assertEqual(m["first_token_ms"]["median"], 321)
        self.assertEqual(m["host_search_p50_ms"]["median"], 1.5)
        self.assertEqual(r["info"]["model"], "fake-model")
        self.assertNotIn("note", m)

    def test_requires_phone_is_free(self):
        cfg = config(self.tmp, ALL[:2])
        code, _, err = run(["--config", str(cfg), "run", "--adb", FAKE])
        self.assertEqual(code, 2)
        self.assertIn("--phone-is-free", err)

    def test_hot_phone_is_refused(self):
        os.environ["FAKE_ADB_TEMP"] = "420"
        code, _, _, err, _ = self.measure("hot", ALL[:2])
        self.assertEqual(code, 6)
        self.assertIn("battery is 42.0", err)
        code, path, _, _, _ = self.measure("hot", ALL[:2], extra=["--force"])
        self.assertEqual(code, 0)
        self.assertTrue(json.loads(path.read_text())["warnings"])

    def test_compare_fails_on_regression_and_passes_when_same(self):
        _, a, _, _, cfg = self.measure("before", ALL[:2])
        _, same, _, _, _ = self.measure("same", ALL[:2])
        os.environ["FAKE_ADB_START_MS"] = "600"
        _, slow, _, _, _ = self.measure("slow", ALL[:2])
        code, out, _ = run(["--config", str(cfg), "compare", str(a), str(same)])
        self.assertEqual(code, 0, out)
        code, out, _ = run(["--config", str(cfg), "compare", str(a), str(slow)])
        self.assertEqual(code, 1)
        self.assertIn("REGRESSION", out)
        self.assertIn("cold_start_ms", out)
        # the faster direction is an improvement, not a regression
        code, out, _ = run(["--config", str(cfg), "compare", str(slow), str(a)])
        self.assertEqual(code, 0)
        self.assertIn("improved", out)

    def test_higher_is_better_metric(self):
        def res(v):
            return {"schema": 1, "metrics": {"tokens_per_s": {"median": v, "better": "higher"}}}
        cfg = {"regression_threshold_pct": 10}
        _, reg, _ = bench.compare_results(res(20), res(17), cfg, None)
        self.assertEqual(reg, ["tokens_per_s"])
        _, reg, _ = bench.compare_results(res(20), res(25), cfg, None)
        self.assertEqual(reg, [])
        _, reg, _ = bench.compare_results(res(20), res(19), cfg, None)
        self.assertEqual(reg, [])

    def test_strict_fails_on_missing_metric(self):
        _, a, _, _, cfg = self.measure("full", ALL[:2])
        _, b, _, _, _ = self.measure("less", ALL[:1])
        self.assertEqual(run(["--config", str(cfg), "compare", str(a), str(b)])[0], 0)
        self.assertEqual(run(["--config", str(cfg), "compare", "--strict", str(a), str(b)])[0], 1)

    def test_import_kv(self):
        cfg = config(self.tmp, [])
        kv = self.tmp / "old.txt"
        kv.write_text("label=r3\ndevice=SM-X\napp_version=1.7.13-cpu\napp_start_runs_ms=501,348,729\n"
                      "app_start_median_ms=501\ntokens_per_s=25.1\nmodel=Qwen\n")
        code, out, _ = run(["--config", str(cfg), "import-kv", str(kv)])
        self.assertEqual(code, 0)
        r = json.loads(Path(out.strip()).read_text())
        self.assertEqual(r["metrics"]["cold_start_ms"]["median"], 501)
        self.assertEqual(r["metrics"]["tokens_per_s"]["median"], 25.1)
        self.assertEqual(r["app"]["version_name"], "1.7.13-cpu")
        self.assertEqual(r["info"]["model"], "Qwen")

    def test_failed_scenario_is_reported_and_others_kept(self):
        sc = [ALL[0], {"name": "inapp", "type": "instrument", "class": "x", "runner": "missing.test/r"}]
        code, path, _, _, _ = self.measure("f", sc)
        self.assertEqual(code, 5)
        r = json.loads(path.read_text())
        self.assertEqual(r["scenarios_run"], ["package"])
        self.assertEqual(r["scenarios_failed"][0]["name"], "inapp")


if __name__ == "__main__":
    unittest.main()
