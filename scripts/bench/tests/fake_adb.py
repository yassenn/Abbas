#!/usr/bin/env python3
"""A stand-in for adb, for the benchmark tool's own tests. Answers with canned reports.

FAKE_ADB_START_MS sets the start time it reports (default 400).
"""
import os
import sys

args = sys.argv[1:]
if args[:1] == ["-s"]:
    args = args[2:]
start_ms = os.environ.get("FAKE_ADB_START_MS", "400")

if args == ["devices"]:
    print("List of devices attached\nFAKE123\tdevice\n")
    sys.exit(0)
if args[:1] == ["logcat"]:
    if "-d" in args:
        print("01-01 00:00:00.000  1  1 I BenchTag: first_token_ms=321 note=ignored")
    sys.exit(0)
cmd = args[1] if args[:1] == ["shell"] and len(args) > 1 else ""
if cmd.startswith("pm path"):
    print("package:/data/app/x/base.apk")
elif cmd.startswith("stat -c %s"):
    print("52000000")
elif cmd.startswith("dumpsys package"):
    print("    versionCode=279 minSdk=28 targetSdk=36\n    versionName=2.0.19")
elif cmd.startswith("getprop ro.product.model"):
    print("FakePhone")
elif cmd.startswith("getprop"):
    print("17")
elif cmd == "dumpsys battery":
    print("  level: 80\n  temperature: " + os.environ.get("FAKE_ADB_TEMP", "300"))
elif cmd == "dumpsys thermalservice":
    print("Thermal Status: 0")
elif cmd == "dumpsys power":
    print("mWakefulness=Awake")
elif cmd.startswith("cmd package resolve-activity"):
    print("priority=0 preferredOrder=0\nfake.app/.MainActivity")
elif cmd.startswith("am start -W"):
    print(f"Status: ok\nTotalTime: {start_ms}\nWaitTime: {int(start_ms) + 20}\nComplete")
elif cmd.startswith("dumpsys meminfo"):
    print(" App Summary\n   Java Heap:    12000\n   Native Heap:    30000\n   Graphics:   8000\n   TOTAL PSS:   150000   TOTAL RSS: 200000")
elif cmd.startswith("dumpsys gfxinfo") and "reset" not in cmd:
    print("Total frames rendered: 100\nJanky frames: 5 (5.00%)\n50th percentile: 8ms\n90th percentile: 12ms\n95th percentile: 16ms\n99th percentile: 30ms")
elif cmd.startswith("pm list instrumentation"):
    print("instrumentation:fake.app.test/androidx.test.runner.AndroidJUnitRunner (target=fake.app)")
elif cmd.startswith("am instrument"):
    print("INSTRUMENTATION_STATUS: class=x\nINSTRUMENTATION_STATUS: tokens_per_s=21.5\n"
          "INSTRUMENTATION_STATUS: ttft_cold_ms=2000\nINSTRUMENTATION_STATUS: model=fake-model\n\nOK (1 test)")
sys.exit(0)
