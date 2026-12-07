#!/usr/bin/env python3
"""
measure.py - compare what different launch setups cost the CPU (= battery and heat).

For each version it starts the game, waits for resources to finish loading, then idles on
the title screen at a fixed frame cap and samples the JVM. Same JVM flags, same options.txt,
same machine for every run, alternating versions to spread out thermal / cache effects.

  measure.py --root R --java J --runs 3 --idle 60 vanilla=26.3:DIR fabric=fabric-loader-0.20.1-26.3:DIR helium=26.3-helium:DIR

Metrics
  ready_s        wall time from process start to the block atlas being built (game loaded)
  startup_cpu_s  CPU seconds the JVM burned to get there (all threads)
  idle_cpu_pct   average CPU use while idling at the title screen (100% = one core)
  *_no_sw_render the same without Mesa's software-rasterizer threads (a GPU does that on a phone)
  rss_mb         resident memory at the end of the idle window
  classes        classes loaded by the JVM
  heap_mb / metaspace_mb   after a forced full GC (live data only)
  classload_s    time the JVM spent loading/linking classes (includes Knot's transformers on Fabric)
  jit_s          time spent JIT-compiling (more bytecode run = more to compile)
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import hlaunch  # noqa: E402

READY = re.compile(r"textures/atlas/blocks\.png-atlas")
TICK = os.sysconf("SC_CLK_TCK")


def cpu_seconds(pid):
    with open(f"/proc/{pid}/stat") as f:
        parts = f.read().rsplit(")", 1)[1].split()
    return (int(parts[11]) + int(parts[12])) / TICK


def renderer_cpu_seconds(pid):
    """CPU of Mesa's software-rasterizer threads (llvmpipe/lavapipe). On a phone the GPU does this
    work, so total minus this is the closer proxy for the phone's CPU load."""
    total = 0.0
    for tid in os.listdir(f"/proc/{pid}/task"):
        try:
            with open(f"/proc/{pid}/task/{tid}/comm") as f:
                name = f.read().strip()
            if not name.startswith(("llvmpipe", "lavapipe", "lp:", "lvp")):
                continue
            with open(f"/proc/{pid}/task/{tid}/stat") as f:
                parts = f.read().rsplit(")", 1)[1].split()
            total += (int(parts[11]) + int(parts[12])) / TICK
        except OSError:
            pass
    return total


def rss_mb(pid):
    with open(f"/proc/{pid}/status") as f:
        for line in f:
            if line.startswith("VmRSS:"):
                return int(line.split()[1]) / 1024
    return 0


def jcmd(java, pid, *cmd):
    jc = os.path.join(os.path.dirname(java), "jcmd")
    return subprocess.run([jc, str(pid), *cmd], capture_output=True, text=True, timeout=60).stdout


def perf_counter(text, name):
    m = re.search(re.escape(name) + r"=(\d+)", text)
    return int(m.group(1)) if m else None


def write_options(game_dir, fps):
    os.makedirs(game_dir, exist_ok=True)
    p = os.path.join(game_dir, "options.txt")
    keep = {}
    if os.path.exists(p):
        for line in open(p):
            if ":" in line:
                k, v = line.rstrip("\n").split(":", 1)
                keep[k] = v
    keep.update({"onboardAccessibility": "false", "maxFps": str(fps), "enableVsync": "false",
                 "soundCategory_master": "0.0", "tutorialStep": "none", "joinedFirstServer": "true"})
    with open(p, "w") as f:
        for k, v in keep.items():
            f.write(f"{k}:{v}\n")


def run_once(root, java, label, version, game_dir, idle, fps, jvm, env, timeout=600):
    write_options(game_dir, fps)
    mods = os.path.join(game_dir, "mods")
    parked = []
    for f in (os.listdir(mods) if os.path.isdir(mods) else []):
        if f.startswith("helium-baker") and f.endswith(".jar"):  # don't bake while measuring Fabric
            os.replace(os.path.join(mods, f), os.path.join(mods, f + ".parked"))
            parked.append(os.path.join(mods, f))
    try:
        _, _, args = hlaunch.build_command(root, version, game_dir, java, jvm)
        logf = open(os.path.join(game_dir, f"measure-{label}.log"), "w")
        t0 = time.monotonic()
        p = subprocess.Popen(args, cwd=game_dir, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        ready = None
        for line in p.stdout:
            logf.write(line)
            if READY.search(line):
                ready = time.monotonic() - t0
                break
            if time.monotonic() - t0 > timeout:
                break
        if ready is None:
            p.kill()
            raise RuntimeError(f"{label}: game never finished loading, see {logf.name}")
        # drain output in the background so the pipe never blocks the game
        import threading
        threading.Thread(target=lambda: [logf.write(l) for l in p.stdout], daemon=True).start()
        time.sleep(3)  # let the title screen settle
        startup_cpu = cpu_seconds(p.pid)
        startup_gpu = renderer_cpu_seconds(p.pid)
        c0, g0, w0 = cpu_seconds(p.pid), renderer_cpu_seconds(p.pid), time.monotonic()
        time.sleep(idle)
        c1, g1, w1 = cpu_seconds(p.pid), renderer_cpu_seconds(p.pid), time.monotonic()
        rss = rss_mb(p.pid)
        jcmd(java, p.pid, "GC.run")
        perf = jcmd(java, p.pid, "PerfCounter.print")
        heap = jcmd(java, p.pid, "GC.heap_info")
        p.terminate()
        try:
            p.wait(20)
        except subprocess.TimeoutExpired:
            p.kill()
        used = re.findall(r"used (\d+)K", heap)
        hz = perf_counter(perf, "sun.os.hrt.frequency") or 1_000_000_000
        meta = perf_counter(perf, "sun.gc.metaspace.used")
        cls_time = perf_counter(perf, "sun.cls.time")
        jit_time = perf_counter(perf, "java.ci.totalTime")
        return {
            "ready_s": round(ready, 2),
            "startup_cpu_s": round(startup_cpu, 1),
            "startup_cpu_no_sw_render_s": round(startup_cpu - startup_gpu, 1),
            "idle_cpu_pct": round(100 * (c1 - c0) / (w1 - w0), 1),
            "idle_cpu_no_sw_render_pct": round(100 * ((c1 - c0) - (g1 - g0)) / (w1 - w0), 1),
            "rss_mb": round(rss),
            "classes": perf_counter(perf, "java.cls.loadedClasses"),
            "heap_mb": round(int(used[0]) / 1024) if used else None,
            "metaspace_mb": round(meta / 2**20) if meta else None,
            "classload_s": round(cls_time / hz, 1) if cls_time else None,
            "jit_s": round(jit_time / hz, 1) if jit_time else None,
        }
    finally:
        for b in parked:
            os.replace(b + ".parked", b)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", required=True)
    ap.add_argument("--java", default="java")
    ap.add_argument("--runs", type=int, default=2)
    ap.add_argument("--idle", type=int, default=45)
    ap.add_argument("--fps", type=int, default=30)
    ap.add_argument("--jvm", action="append", default=[])
    ap.add_argument("--out")
    ap.add_argument("setups", nargs="+", help="label=versionId:gameDir[|java[|jvmArg,jvmArg...]]")
    a = ap.parse_args()
    setups = []
    for s in a.setups:
        label, rest = s.split("=", 1)
        parts = rest.split("|")
        version, game_dir = parts[0].split(":", 1)
        java = parts[1] if len(parts) > 1 and parts[1] else a.java
        jvm = a.jvm + (parts[2].split(",") if len(parts) > 2 and parts[2] else [])
        setups.append((label, version, game_dir, java, jvm))
    env = dict(os.environ)
    results = {st[0]: [] for st in setups}
    for r in range(a.runs):
        for label, version, game_dir, java, jvm in setups:
            res = run_once(a.root, java, label, version, game_dir, a.idle, a.fps, jvm, env)
            print(f"[measure] run {r + 1} {label}: {res}", flush=True)
            results[label].append(res)
    keys = ["ready_s", "startup_cpu_s", "startup_cpu_no_sw_render_s", "idle_cpu_pct", "idle_cpu_no_sw_render_pct", "rss_mb", "classes", "heap_mb", "metaspace_mb", "classload_s", "jit_s"]
    print("\n| setup | " + " | ".join(keys) + " |")
    print("|---" * (len(keys) + 1) + "|")
    summary = {}
    for label, runs in results.items():
        med = {}
        for k in keys:
            vals = sorted(x[k] for x in runs if x[k] is not None)
            med[k] = vals[len(vals) // 2] if vals else None
        summary[label] = med
        print(f"| {label} | " + " | ".join(str(med[k]) for k in keys) + " |")
    if a.out:
        with open(a.out, "w") as f:
            json.dump({"runs": results, "median": summary}, f, indent=2)


if __name__ == "__main__":
    main()
