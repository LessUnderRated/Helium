# Running cooler on Android (Zalith Launcher 2)

Helium removes the mod loader's own cost. What the phone spends while you play is mostly
decided by the Minecraft version, the mods, the renderer and a few settings. This page
collects the levers, and says for each one whether it was **measured** here, **verified** in
source code or documentation, or is a **community report**.

## 1. Minecraft version: 1.18.2 is much lighter than 26.x

26.x renders through a new backend layer and does more work per frame than 1.18.2. 1.18.2 is
the last version before several heavy client changes, and it has a mature set of Fabric
performance mods. Helium is tested on both. See [RESULTS.md](RESULTS.md) for 1.18.2 numbers.

## 2. A tested 1.18.2 mod set

All of these were baked by Helium 0.1.2 and run in-world under Helium on 1.18.2 (Zink over
Vulkan, Java 17), with no Fabric Loader at runtime. Versions are the newest 1.18.2 Fabric builds
on Modrinth (December 2026).

| mod | version | what it saves |
|---|---|---|
| Fabric API | 0.77.0+1.18.2 | (needed by most mods) |
| Sodium | 0.4.1 | the renderer: far less CPU per frame, fewer GL calls |
| Lithium | 0.10.3 | game logic / tick CPU |
| Starlight | 1.0.2 | light engine CPU (chunk loading) |
| FerriteCore | 4.2.1 | memory, so less GC work |
| ModernFix | 5.18.0 | memory, startup, bug fixes |
| ImmediatelyFast | 1.1.12 | batches immediate-mode drawing (HUD, text, entities) |
| Entity Culling | 1.6.1 | skips hidden entities and block entities |
| MoreCulling | 0.8.2 | more block-face culling |
| LazyDFU | 0.1.2 | skips DataFixerUpper's eager rule building at startup |
| Krypton | 0.1.9 | networking CPU (mostly matters on servers) |
| **Dynamic FPS** | 3.11.4 | **drops to a low frame rate when the game is in the background, paused or idle**; the biggest single saving in menus and when you switch apps |

**Avoid:**
* **Memory Leak Fix 1.1.5**, the newest build tagged for 1.18.2. It crashes on 1.18.2 under plain
  Fabric too. Measured here: a `@WrapOperation` in it finds no target in `Biome`. Helium's bake
  report flags it as an ERROR before you ever launch.
* Shader mods (Iris) and C2ME: more GPU load or more worker threads, so more heat.

Lithium and Krypton both redirect the same line in the entity tracker. Mixin keeps Krypton's and
logs a warning. That is harmless.

## 3. Zalith settings (verified in Zalith 2's source)

* **Sustained Performance Mode: on.** It calls Android's `setSustainedPerformanceMode(true)`, so
  the CPU and GPU run at steady clocks instead of boosting and then throttling.
* **Request Max Refresh Rate: off.** A 120 Hz panel that refreshes for a 60 FPS game is wasted power.
* **Zink VSync: on**, or a frame cap (below).
* **Resolution scale:** lowering it below 100% reduces GPU work quadratically. Try 70–80%.
* **Memory:** Zalith sets `-Xms` and `-Xmx` both to the slider value, and it removes any `-Xmx`,
  `-Xms` or `-XX:ActiveProcessorCount` you type yourself. 1.18.2 with FerriteCore and ModernFix
  needs far less than 26.x, so 1.5–2 GB is plenty. A bigger heap is not faster. Android may kill a
  large app in the background.
* **Java:** for a Java 17 version Zalith picks its bundled Java 17 automatically. A Helium version
  baked with `-Dhelium.java=21` asks for Java 21 instead, which also lets AppCDS work (section 5).

## 4. In-game settings (biggest first)

1. **Max framerate 30–60**, or VSync. Every frame not drawn is power saved. Community reports
   agree this is the largest single lever for heat.
2. **Render distance 6–8, simulation distance 5–6.** Fewer chunks to build, draw and tick.
3. **Clouds off, particles minimal, biome blend off**, entity shadows off, smooth lighting off or low.
4. Sodium 0.4.1 video settings:
   * **Chunk Update Threads: 1–2.** More threads load chunks faster, but they keep more cores
     busy, so more heat.
   * Animate Only Visible Textures: on.
   * Fog Occlusion: on.
   * Entity and particle culling: on.
   Sodium 0.4.1 has no "No Error Context" option. That option came later.

## 5. Helium options that help

* **Bake on the phone**, with the Fabric version as your bake profile (see the README).
* **AppCDS (`-Dhelium.cds=true`).** The JVM keeps a class archive and maps it on later launches.
  Measured on 26.3: −20% more startup CPU on top of Helium. On 1.18.2 it needs Java 21: bake with
  **`-Dhelium.cds=true -Dhelium.java=21`**. On a Java 17 version the baker warns and leaves AppCDS
  off. The first launch is slower once, while the archive is recorded.
  *Unverified on the phone:* whether Zalith's Java 21 build includes CDS. If it doesn't, the game
  does not start. Re-bake without the flag to undo.

## 6. Android side

* **Samsung Game Booster / Game Optimizing Service:** add Zalith to Game Launcher, then pick the
  *Battery saver* or *Standard* profile. Leave the Labs option "Alternate game performance
  management" off; Samsung says it raises temperature. (Samsung support pages)
* Charge while playing only if you must: charging plus gaming is the hottest state a phone can be in.
* Taking the case off while playing helps the phone shed heat.

## Sources

* Zalith Launcher 2 source: `Launcher.kt` (argument filtering, `-Xms`/`-Xmx`,
  `ActiveProcessorCount`), `GameLauncher.kt` (runtime choice), settings for sustained
  performance, refresh rate and resolution. https://github.com/ZalithLauncher/ZalithLauncher2
* Zalith Launcher 2 issue #1270: on Adreno 8xx the bundled Mesa (Turnip) is not supported, and Zink falls
  back to the system Vulkan driver. https://github.com/ZalithLauncher/ZalithLauncher2/issues/1270
* Modrinth API, for the 1.18.2 versions above. https://api.modrinth.com/v2/
* JEP 350 (dynamic CDS archives, JDK 13) and JDK-8261455 (`-XX:+AutoCreateSharedArchive`, JDK 19).
* Samsung game optimisation settings:
  https://www.samsung.com/au/support/apps-services/changing-the-game-optimisation-settings
* PojavLauncher issue #6432: community reports on FPS caps and heat.
  https://github.com/PojavLauncherTeam/PojavLauncher/issues/6432
