#!/usr/bin/env python3
"""
hlaunch - a tiny, dependency-free Minecraft launcher for baking and testing Helium on a PC.

It reproduces the parts of Zalith Launcher 2's launch logic that matter to Helium
(inheritsFrom merging, library order "parent libs, child libs, client jar last",
locally present libraries without download URLs), so a version baked and tested here
behaves the same when copied to a phone.

  hlaunch.py install  --root R --mc 26.3 [--fabric 0.20.1]
  hlaunch.py mods     --root R --mc 26.3 --dest DIR  fabric-api sodium lithium ...
  hlaunch.py launch   --root R --version ID --game-dir DIR [--java J] [-- extra game args]
  hlaunch.py bake     --root R --mc 26.3 --fabric 0.20.1 --game-dir DIR --baker helium-baker.jar

Offline account only. Nothing here talks to Microsoft or Mojang auth servers.
"""
import argparse
import hashlib
import json
import os
import platform
import shutil
import subprocess
import sys
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
FABRIC_META = "https://meta.fabricmc.net/v2"
MODRINTH = "https://api.modrinth.com/v2"
UA = {"User-Agent": "helium-hlaunch/0.1 (+https://github.com/LessUnderRated/Helium)"}


def log(*a):
    print("[hlaunch]", *a, flush=True)


def fetch(url):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def fetch_json(url):
    return json.loads(fetch(url))


def download(url, dest, sha1=None):
    if os.path.exists(dest):
        if sha1 is None:
            return dest
        with open(dest, "rb") as f:
            if hashlib.sha1(f.read()).hexdigest() == sha1:
                return dest
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    data = fetch(url)
    if sha1 and hashlib.sha1(data).hexdigest() != sha1:
        raise RuntimeError("sha1 mismatch for " + url)
    tmp = dest + ".part"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, dest)
    return dest


def os_name():
    s = platform.system().lower()
    return {"darwin": "osx", "windows": "windows"}.get(s, "linux")


def rules_allow(rules):
    if not rules:
        return True
    allowed = False
    for r in rules:
        if "features" in r:
            continue
        osr = r.get("os")
        match = osr is None or osr.get("name") in (None, os_name())
        if match:
            allowed = r["action"] == "allow"
    return allowed


def maven_path(name):
    parts = name.split(":")
    group, artifact, version = parts[0], parts[1], parts[2]
    classifier = parts[3] if len(parts) > 3 else None
    fname = f"{artifact}-{version}" + (f"-{classifier}" if classifier else "") + ".jar"
    return "/".join(group.split(".") + [artifact, version, fname])


def natives_artifact(lib):
    """Pre-1.19 versions list LWJGL natives as a classifier jar ("natives": {"linux": ...})."""
    cls = lib.get("natives", {}).get(os_name())
    if not cls:
        return None
    return lib.get("downloads", {}).get("classifiers", {}).get(cls)


def lib_path(lib):
    a = lib.get("downloads", {}).get("artifact")
    if a and a.get("path"):
        return a["path"]
    return maven_path(lib["name"])


# ---------------------------------------------------------------------------- install

def install_vanilla(root, mc):
    vdir = os.path.join(root, "versions", mc)
    vjson = os.path.join(vdir, mc + ".json")
    if not os.path.exists(vjson):
        entry = next(v for v in fetch_json(MANIFEST)["versions"] if v["id"] == mc)
        os.makedirs(vdir, exist_ok=True)
        with open(vjson, "wb") as f:
            f.write(fetch(entry["url"]))
    v = json.load(open(vjson))
    jobs = [(v["downloads"]["client"]["url"], os.path.join(vdir, mc + ".jar"), v["downloads"]["client"]["sha1"])]
    for lib in v["libraries"]:
        if not rules_allow(lib.get("rules")):
            continue
        a = lib.get("downloads", {}).get("artifact")
        if a:
            jobs.append((a["url"], os.path.join(root, "libraries", a["path"]), a["sha1"]))
        n = natives_artifact(lib)
        if n:
            jobs.append((n["url"], os.path.join(root, "libraries", n["path"]), n["sha1"]))
    idx = v["assetIndex"]
    jobs.append((idx["url"], os.path.join(root, "assets", "indexes", idx["id"] + ".json"), idx["sha1"]))
    run_jobs(jobs)
    return v


def install_assets(root, mc):
    v = json.load(open(os.path.join(root, "versions", mc, mc + ".json")))
    idx = json.load(open(os.path.join(root, "assets", "indexes", v["assetIndex"]["id"] + ".json")))
    jobs = []
    for obj in idx["objects"].values():
        h = obj["hash"]
        jobs.append((f"https://resources.download.minecraft.net/{h[:2]}/{h}",
                     os.path.join(root, "assets", "objects", h[:2], h), h))
    run_jobs(jobs, workers=16)


def install_fabric(root, mc, loader):
    vid = f"fabric-loader-{loader}-{mc}"
    vdir = os.path.join(root, "versions", vid)
    vjson = os.path.join(vdir, vid + ".json")
    if not os.path.exists(vjson):
        os.makedirs(vdir, exist_ok=True)
        with open(vjson, "wb") as f:
            f.write(fetch(f"{FABRIC_META}/versions/loader/{mc}/{loader}/profile/json"))
    v = json.load(open(vjson))
    jobs = []
    for lib in v["libraries"]:
        url = lib.get("url", "https://maven.fabricmc.net/").rstrip("/") + "/" + maven_path(lib["name"])
        jobs.append((url, os.path.join(root, "libraries", maven_path(lib["name"])), lib.get("sha1")))
    run_jobs(jobs)
    return vid


def run_jobs(jobs, workers=8):
    with ThreadPoolExecutor(workers) as ex:
        for f in [ex.submit(download, *j) for j in jobs]:
            f.result()


def mods(root, mc, dest, slugs, loader="fabric"):
    os.makedirs(dest, exist_ok=True)
    for slug in slugs:
        q = urllib.parse.urlencode({"loaders": json.dumps([loader]), "game_versions": json.dumps([mc])})
        vers = fetch_json(f"{MODRINTH}/project/{slug}/version?{q}")
        if not vers:
            log(f"no {loader} build of {slug} for {mc}; skipped")
            continue
        f = next((x for x in vers[0]["files"] if x.get("primary")), vers[0]["files"][0])
        download(f["url"], os.path.join(dest, f["filename"]), f["hashes"].get("sha1"))
        log(f"{slug}: {f['filename']}")


# ---------------------------------------------------------------------------- launch

def load_version(root, vid):
    return json.load(open(os.path.join(root, "versions", vid, vid + ".json")))


def merged(root, vid):
    """Zalith 2 semantics: child overrides mainClass/id/...; libraries = parent + child;
    child's arguments.jvm is discarded; client jar is the parent's if it exists."""
    child = load_version(root, vid)
    if "inheritsFrom" not in child:
        return child, os.path.join(root, "versions", vid, vid + ".jar")
    parent = load_version(root, child["inheritsFrom"])
    m = dict(parent)
    for k in ("assetIndex", "assets", "id", "mainClass", "minecraftArguments", "releaseTime", "time", "type"):
        if child.get(k):
            m[k] = child[k]
    m["libraries"] = parent["libraries"] + child.get("libraries", [])
    if "arguments" in parent and "arguments" in child:
        game = list(parent["arguments"].get("game", []))
        for a in child["arguments"].get("game", []):
            if a not in game:
                game.append(a)
        m["arguments"] = {"game": game, "jvm": parent["arguments"].get("jvm", [])}
    pjar = os.path.join(root, "versions", parent["id"], parent["id"] + ".jar")
    return m, pjar if os.path.exists(pjar) else os.path.join(root, "versions", vid, vid + ".jar")


def unique_libs(libs):
    """First version of each group:artifact(:classifier) wins; entries repeating that same
    version are kept (pre-1.19 versions list LWJGL twice: once plain, once with natives)."""
    seen, out = {}, []
    for lib in libs:
        p = lib["name"].split(":")
        key = ":".join(p[:2] + p[3:])
        if key in seen and seen[key] != p[2]:
            continue
        seen[key] = p[2]
        out.append(lib)
    return out


def classpath(root, version):
    v, client = merged(root, version)
    cp = []
    # rules first, then de-duplicate: 1.18.2 lists an osx-only LWJGL before the one for other systems
    for lib in unique_libs([l for l in v["libraries"] if rules_allow(l.get("rules"))]):
        paths = [lib_path(lib)] if lib.get("downloads", {}).get("artifact") or "downloads" not in lib else []
        n = natives_artifact(lib)
        if n:
            paths.append(n["path"])
        for rel in paths:
            p = os.path.join(root, "libraries", rel)
            if p in cp:
                continue
            if os.path.exists(p):
                cp.append(p)
            else:
                log("missing library (skipped):", lib["name"])
    cp.append(client)
    return v, cp


def build_command(root, version, game_dir, java="java", jvm_extra=(), game_extra=()):
    v, cp = classpath(root, version)
    os.makedirs(game_dir, exist_ok=True)
    natives = os.path.join(game_dir, ".natives")
    os.makedirs(natives, exist_ok=True)
    # Like Zalith: take plain-string -XX: options from the version JSON (e.g. Helium's AppCDS flags)
    json_jvm = [a.replace("${library_directory}", os.path.join(root, "libraries"))
                for a in v.get("arguments", {}).get("jvm", []) if isinstance(a, str) and (a.startswith("-XX:") or a.startswith("-Xlog:"))]
    args = [java, "-Xmx2G", "-Djava.library.path=" + natives,
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + natives, *json_jvm, *jvm_extra,
            "-cp", os.pathsep.join(cp), v["mainClass"],
            "--username", "HeliumTester", "--version", version, "--gameDir", game_dir,
            "--assetsDir", os.path.join(root, "assets"), "--assetIndex", v["assetIndex"]["id"],
            "--uuid", "00000000-0000-0000-0000-000000000000", "--accessToken", "0",
            "--userType", "legacy", "--versionType", "release", *game_extra]
    return v, cp, args


def launch(root, version, game_dir, java="java", jvm_extra=(), game_extra=(), env=None, timeout=None):
    v, cp, args = build_command(root, version, game_dir, java, jvm_extra, game_extra)
    log("main class:", v["mainClass"], "| classpath entries:", len(cp))
    return subprocess.run(args, cwd=game_dir, env=env, timeout=timeout).returncode


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    i = sub.add_parser("install"); i.add_argument("--root", required=True); i.add_argument("--mc", required=True)
    i.add_argument("--fabric"); i.add_argument("--assets", action="store_true")
    m = sub.add_parser("mods"); m.add_argument("--root", required=True); m.add_argument("--mc", required=True)
    m.add_argument("--dest", required=True); m.add_argument("slugs", nargs="+")
    l = sub.add_parser("launch"); l.add_argument("--root", required=True); l.add_argument("--version", required=True)
    l.add_argument("--game-dir", required=True); l.add_argument("--java", default="java")
    l.add_argument("--jvm", action="append", default=[]); l.add_argument("rest", nargs="*")
    b = sub.add_parser("bake"); b.add_argument("--root", required=True); b.add_argument("--mc", required=True)
    b.add_argument("--fabric", required=True); b.add_argument("--game-dir", required=True)
    b.add_argument("--baker", required=True); b.add_argument("--java", default="java")
    b.add_argument("--jvm", action="append", default=[])
    a = ap.parse_args()

    if a.cmd == "install":
        install_vanilla(a.root, a.mc)
        if a.assets:
            install_assets(a.root, a.mc)
        if a.fabric:
            log("installed", install_fabric(a.root, a.mc, a.fabric))
    elif a.cmd == "mods":
        mods(a.root, a.mc, a.dest, a.slugs)
    elif a.cmd == "launch":
        sys.exit(launch(a.root, a.version, a.game_dir, a.java, a.jvm, a.rest))
    elif a.cmd == "bake":
        vid = install_fabric(a.root, a.mc, a.fabric)
        mdir = os.path.join(a.game_dir, "mods")
        os.makedirs(mdir, exist_ok=True)
        shutil.copy(a.baker, os.path.join(mdir, "helium-baker.jar"))
        sys.exit(launch(a.root, vid, a.game_dir, a.java, a.jvm))


if __name__ == "__main__":
    main()
