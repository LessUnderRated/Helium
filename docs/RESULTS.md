# Results

## Minecraft 1.18.2 (Java 17), 69 mods

* Mods: Fabric API 0.77.0 (its modules count as mods), Sodium 0.4.1, Lithium 0.10.3, Starlight
  1.0.2, FerriteCore 4.2.1, ModernFix 5.18.0, ImmediatelyFast 1.1.12, Entity Culling 1.6.1,
  MoreCulling 0.8.2, LazyDFU 0.1.2, Krypton 0.1.9, Dynamic FPS 3.11.4, Mod Menu 3.2.5. That is
  69 mods counting nested ones.
* The version layout copies Zalith's: Fabric installed as a single merged version JSON.
* Same machine, renderer and method as the 26.3 section below. `tools/measure.py`, 3 rounds
  alternated, medians. "No sw render" leaves out the CPU of Mesa's software rasterizer threads,
  which a phone's GPU does instead. It is the closer proxy for phone CPU load.

| setup | time to loaded | startup CPU | startup CPU, no sw render | live heap | RSS | metaspace | classes loaded | JIT time |
|---|---|---|---|---|---|---|---|---|
| **Fabric** (Java 17) | 7.8 s | 30.6 s | 27.8 s | 138 MB | 1380 MB | 79 MB | 15,838 | 19.8 s |
| **Helium** (Java 17) | 5.8 s | 20.9 s | 18.3 s | 89 MB | 1054 MB | 71 MB | 14,403 | 13.6 s |
| **Helium + AppCDS** (Java 21, `-Dhelium.cds=true -Dhelium.java=21`, 2nd+ launch) | **3.7 s** | **15.7 s** | **12.6 s** | 89 MB | 953 MB | 8 MB + archive | 374 + shared | 9.8 s |

Helium compared with Fabric, same mods:

* **−32% startup CPU** (−34% without the software renderer's share). With AppCDS on Java 21 it is
  **−49%** (−55%).
* **−31% JIT time, −49 MB live heap, −326 MB resident memory.**
* Loaded 26% faster; with AppCDS, 52% faster.
* Title-screen idle CPU without the software renderer: 23.9% Fabric, 22.8% Helium, 23.3% Helium +
  AppCDS, which is within noise. As expected, Helium doesn't change per-frame cost. See the README.

Functional check: the title screen shows "Minecraft 1.18.2 (69 Mods)". A survival world is
created and joined. F3 shows `1.18.2 (1.18.2-helium/helium)`, Zink over Vulkan, Sodium 0.4.1
and ModernFix 5.18.0, and Entity Culling's stats are live. Bake report: 0 errors. The warnings
are ModernFix code that only runs in a Fabric-only path (an error dialog when the Continuity
mod is installed, and clearing Fabric's mapping tables).

Found along the way: **Memory Leak Fix 1.1.5** (Modrinth's newest build for 1.18.2) crashes
1.18.2 under plain Fabric. Helium's bake report flagged it as an ERROR before launch.

![1.18.2 title screen](img/title-1.18.2.png)
![1.18.2 in world, F3](img/in-world-f3-1.18.2.png)

## Minecraft 26.3 (Java 25), 55 mods

### Setup

* Minecraft **26.3**, Java 25 (Temurin 25.0.5), `-Xmx2G`, G1 GC
* Renderer: **Zink (OpenGL on Vulkan)**. The Vulkan driver is Mesa's lavapipe, a software driver,
  so this is the same stack shape as Zink on a phone's Vulkan driver, minus a real GPU. Minecraft
  26.3 then picked its own Vulkan backend; both run on lavapipe.
* 4 vCPU Xeon @ 2.3 GHz cloud container, headless X server (Xvfb)
* Mods: Fabric API 0.169.0 (49 modules), Sodium 0.9.4, Lithium 0.26.5, Mod Menu 21.0.2,
  FerriteCore 9.0.0, which is 55 mods in total including Fabric API's modules
* `fabric` is Fabric Loader 0.20.1 with those mods. `helium` is the same instance baked by Helium.
  `vanilla` has no mods at all.
* `tools/measure.py`, 3 rounds, versions alternated, median shown. Title screen at a 30 FPS cap.

### Startup and memory

| setup | time to loaded | CPU to get there | JIT compile time | class load time | classes loaded | live heap | metaspace |
|---|---|---|---|---|---|---|---|
| vanilla (no mods) | 8.9 s | 30.5 s | 18.7 s | 6.7 s | 24,248 | 210 MB | 106 MB |
| **Fabric** + 55 mods | 11.8 s | 42.9 s | 28.4 s | 9.9 s | 28,958 | 235 MB | 127 MB |
| **Helium** + same 55 mods | 9.4 s | 30.4 s | 18.8 s | 7.5 s | 27,238 | 190 MB | 118 MB |
| **Helium + AppCDS** (`-Dhelium.cds=true`, 2nd+ launch) | **6.2 s** | **24.0 s** | 15.0 s | 3.9 s | 1,204 + shared | 189 MB | 15 MB + shared archive |

Helium compared with Fabric, same mods:

* **−29% CPU** to start (30.4 vs 42.9 CPU-seconds). With AppCDS it is **−44%** (24.0).
* **−34% JIT-compile time.** Fabric's own code (Knot, Mixin, ASM, the SAT solver, the remapper)
  runs often enough at startup to get compiled. Under Helium none of it runs.
* **−24% class-loading time.** With AppCDS it is −61%.
* **−45 MB of live heap.** No Mixin class model, no Knot caches, no mod-resolution data.
  (Helium is lower than vanilla here because FerriteCore is one of the mods and cuts vanilla's
  own memory use.)
* **1,720 fewer classes loaded.** Fabric's loader, Mixin and ASM classes are absent.
* Time to loaded: 9.4 s against 11.8 s; 6.2 s with AppCDS.

With AppCDS the first launch is slower than normal, once, while the archive is recorded
(about 46 s here instead of 9 s). Every launch after that is faster. The archive is about 140 MB
and is rebuilt automatically if the version's jars change.

### Idle CPU (title screen, 30 FPS cap)

| vanilla | Fabric | Helium |
|---|---|---|
| 108% | 103% | 95% |

This test machine renders on the CPU (lavapipe), so drawing frames dominates idle CPU. The
differences here are within noise and are **not** a measurement of Helium. On a phone the GPU
draws the frames, and idle CPU there should be measured on the device. As explained in the
README, Helium does not change the per-frame cost of mod code. It removes loader overhead and
gives back memory, which lowers GC work over a play session.

### Functional checks (Helium version, no Fabric Loader on the class path)

* Bake: 0 errors, 0 warnings. 10,818 Minecraft classes: 820 carry Mixin or Fabric patches, the
  rest are byte-identical to vanilla. Mixins also patch two vanilla libraries (Brigadier,
  DataFixerUpper). Their patched copies replace the originals in the version. Eleven classes that
  Mixin and MixinExtras only ever generate in memory are captured into the runtime jar.
* Title screen shows "Minecraft 26.3 (55 Mods)". Mod Menu lists the mods with their names,
  icons, authors and licenses, all read through Helium's `ModContainer` API.
* All 55 mods' resource packs load (`fabric-resource-loader`), and `main`, `client` and
  `preLaunch` entrypoints run (Sodium's pre-launch workaround detection runs before the game, as
  on Fabric).
* A new survival world is created and joined. The integrated server runs Fabric API's registry
  sync and networking, Lithium is active, and the F3 screen shows
  `Minecraft 26.3 (26.3-helium/helium)`, `Terrain Rendering: ext_multidraw (sodium)` and
  `Sodium Renderer (0.9.4+mc26.3)`.

![title screen](img/title.png)
![mod menu](img/modmenu.png)
![in world, F3](img/in-world-f3.png)

## Not yet verified

* **Playing on a phone.** Baking has run on a Galaxy S26 in Zalith Launcher 2 (26.3, 53 mods,
  8.2 s, 0 errors). The first launch of the baked version failed: Zalith's merged Fabric JSON
  carried Fabric Loader into it, which 0.1.2 fixes. A launch on the device with 0.1.2 is not yet
  confirmed.
* **AppCDS on Zalith's Android Java runtime.** If that runtime was built without CDS, the JVM
  refuses the flags and the game doesn't start. That is why it is opt-in. To remove it, re-bake
  without `-Dhelium.cds=true`.
* Larger mod packs, and Kotlin or other language-adapter mods (supported in code, not tested).
