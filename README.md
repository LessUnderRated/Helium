# Helium

**Fabric mods with no mod loader running while you play.**

Helium converts a working Fabric instance into a plain Minecraft version. All of Fabric's
work (mod resolution, remapping, access wideners, every Mixin) is done **once, ahead of
time**. The game then starts like vanilla: the JVM's own class loader, no bytecode
transformer, no Mixin, no ASM, no remapper. The only Helium code present at play time is a
~100 KB runtime that answers Fabric Loader API calls from a precomputed manifest.

It was built for **Android launchers (Zalith Launcher 2)**, where every CPU-second at
startup and every MB of heap ends up as heat. It works the same on PC.

```
            once, after you change mods                     every time you play
 ┌──────────────────────────────────────────┐      ┌─────────────────────────────────────┐
 │ Fabric instance + helium-baker.jar       │      │ "26.3-helium" version               │
 │  Fabric resolves mods, remaps the game,  │ ──►  │  java -cp <baked jars> HeliumMain   │
 │  initializes Mixin, then the baker asks  │ bake │   └─ runs preLaunch entrypoints     │
 │  Fabric for the final bytes of every     │      │   └─ net.minecraft.client.main.Main │
 │  class and writes them to plain jars.    │      │       └─ (baked hook) main/client   │
 │  The game never opens; the process exits.│      │          entrypoints, as on Fabric  │
 └──────────────────────────────────────────┘      └─────────────────────────────────────┘
```

Status: **working prototype.** Tested in-world on Zink over Vulkan, with **no Fabric Loader on the
class path**, on two Minecraft versions:

* **1.18.2** (Java 17): 69 mods, including Sodium, Lithium, Starlight, FerriteCore, ModernFix,
  ImmediatelyFast, Entity Culling, MoreCulling, LazyDFU, Krypton and Dynamic FPS.
* **26.3** (Java 25): 55 mods, including Sodium, Lithium, FerriteCore and Mod Menu.

The mod counts include Fabric API's modules. Both bake with 0 errors. Baking has also run on a
phone (Galaxy S26, Zalith Launcher 2). See [docs/RESULTS.md](docs/RESULTS.md), and
[docs/ANDROID-TUNING.md](docs/ANDROID-TUNING.md) for everything else that lowers heat.

| CPU-seconds to start / live heap | Fabric | Helium | Helium + AppCDS |
|---|---|---|---|
| 1.18.2, 69 mods | 30.6 s / 138 MB | 20.9 s (−32%) / 89 MB | 15.7 s (−49%), Java 21 |
| 26.3, 55 mods | 42.9 s / 235 MB | 30.4 s (−29%) / 190 MB | 24.0 s (−44%) |

---

## Using it with Zalith Launcher 2 (no launcher rebuild needed)

Zalith shows any `versions/<id>/<id>.json` folder as a version and accepts libraries that
already exist on disk. Helium writes exactly that, so **Zalith does not need to be rebuilt.**

1. In Zalith, install a **Fabric** version for your Minecraft version (as usual), e.g.
   `fabric-loader-0.20.1-26.3`.
2. Put your mods in that version's `mods` folder (with Zalith's default version isolation:
   `.minecraft/versions/fabric-loader-0.20.1-26.3/mods/`), **plus `helium-baker.jar`**.
3. **Launch that Fabric version once.** No window opens. The baker runs at Fabric's
   pre-launch stage and writes the new version, then the game process exits with code 0. A
   typical mod list takes 15–60 s. This is the only time the Fabric machinery runs.
4. Back in Zalith's version list there is a new version **`26.3-helium`**. Select it, set its
   renderer to **Zink** in that version's settings (Zalith renderer settings are per
   version), and play.

Re-bake whenever you add, remove or update a mod, or change a mod setting that controls which
Mixins apply: launch the Fabric version again. If nothing changed, the baker notices in under a
second and exits. Keep the Fabric version as your "bake profile". You never have to play on it.

Your `config/` folder and `options.txt` are copied into the Helium version's game folder the
first time, so the Helium version starts with the same settings.

### Bake on the phone, not on a PC
Some mods decide at Mixin-apply time which patches to use, based on the machine they are
running on (GPU driver, available features). Baking on the device you play on lets those
decisions see the real hardware. A PC bake does work (see below), but bake on the phone if a
mod behaves differently on mobile GPUs.

### Options (JVM arguments of the Fabric version)
| property | default | meaning |
|---|---|---|
| `-Dhelium.id=NAME` | `<mc>-helium` | id of the version to create |
| `-Dhelium.root=DIR` | from the game jar's location | launcher folder that contains `versions/` and `libraries/` |
| `-Dhelium.branding=TEXT` | `helium` | client brand shown in F3 / sent to servers (`""` = vanilla's) |
| `-Dhelium.java=21` | Minecraft's | Java version the Helium version asks the launcher for. Zalith (automatic runtime) then picks its bundled Java 21. Use it with `helium.cds` on Minecraft versions that ship for Java 17 (1.18–1.20.4), whose Java 17 cannot build the AppCDS archive automatically. |
| `-Dhelium.cds=true` | off | add **AppCDS** to the version (Java 19+). The JVM records a class archive on the first launch (slower once), and later launches map classes from it instead of loading them. −20% more startup CPU on top of Helium. Opt-in because an Android Java runtime built without CDS refuses to start with these flags. |
| `-Dhelium.store=true` | off | store classes uncompressed: no inflate work when classes load, bigger jars |
| `-Dhelium.copyConfig=false` | on | don't seed the Helium game folder with `config/` and `options.txt` |
| `-Dhelium.logFilter=false` | on | don't write the Helium version's `log4j2.xml`. Helium's copy is Zalith's default plus a filter for Zalith's harmless GLFW event-wait error, which otherwise floods `latest.log` (tens of thousands of lines when the game closes). A log config you edited yourself is never replaced. |
| `-Dhelium.force=true` | off | re-bake even if the inputs are unchanged |
| `-Dhelium.bake.disable=true` | off | keep the baker installed but play on Fabric normally |
| `-Dhelium.bake.continue=true` | off | bake, then keep launching Fabric (for comparisons) |

## Baking (and testing) on a PC

`tools/hlaunch.py` is a small launcher written in Python with no dependencies. It reproduces
how Zalith merges versions and orders the class path:

```sh
./gradlew build                        # or: gradle build   -> baker/build/libs/helium-baker-0.1.5.jar
R=~/helium-test/.minecraft
python3 tools/hlaunch.py install --root $R --mc 26.3 --fabric 0.20.1 --assets
python3 tools/hlaunch.py mods    --root $R --mc 26.3 --dest $R/versions/fabric-loader-0.20.1-26.3/mods \
        fabric-api sodium lithium modmenu ferrite-core
python3 tools/hlaunch.py bake    --root $R --mc 26.3 --fabric 0.20.1 \
        --game-dir $R/versions/fabric-loader-0.20.1-26.3 --baker baker/build/libs/helium-baker-0.1.5.jar --java /path/to/java25
python3 tools/hlaunch.py launch  --root $R --version 26.3-helium --game-dir $R/versions/26.3-helium --java /path/to/java25
```

To move a PC bake to a phone, copy `versions/26.3-helium/` and `libraries/dev/helium/` into
Zalith's `.minecraft` folder.

`tools/measure.py` runs the vanilla, Fabric and Helium versions in turn and measures what each
costs. [docs/RESULTS.md](docs/RESULTS.md) has its output.

## The bake report

Every bake writes `versions/<id>/helium-bake-report.txt`:

* **ERROR**: something that will crash or misbehave under Helium. Examples: a mod calls a Fabric
  Loader internal class or method that Helium does not implement (every call into
  `net.fabricmc.loader.*` is checked against the runtime, method by method), or a Mixin failed to
  apply. A failed Mixin would also crash the game under Fabric, only later.
* **WARN**: code that only works if it never runs. Example: a mod that calls the Mixin runtime
  itself (`Mixins.addConfiguration`), which is not running under Helium.
* **INFO**: references to classes that don't exist. These are almost always optional
  integrations (`if (isModLoaded("x"))`) and compile-time annotations.

The current test set gives 0 errors and 0 warnings.

---

## What it actually saves, and what it can't

Helium removes **the loader's own costs**:

| work | Fabric, on every launch | Helium |
|---|---|---|
| scan, parse and resolve mods (with a SAT solver) | yes | no: frozen manifest |
| set up Mixin, read every mixin config, build the class model of every target | yes | no |
| for every class loaded: run it through the transformer chain, then ASM parse + rewrite if targeted | yes | no: classes are already final |
| custom class loader (Knot) in front of every game class | yes | no: the JVM's app class loader |
| Mixin, MixinExtras, ASM, tiny-remapper, mapping-io and SAT4J classes plus their caches in memory | yes | no: only the few Mixin callback classes baked code calls (`CallbackInfo`, ...) |
| Java's CDS / AppCDS for game classes | not usable through Knot | usable: plain class path |

Helium does **not** make a mod's own per-frame or per-tick code cheaper. Baked classes are the
same bytecode Fabric would have produced, so a Mixin that runs every frame costs the same. If
gameplay itself makes your phone hot, the remaining levers are the mods (Sodium, Lithium and
FerriteCore help; heavy mods hurt), render and simulation distance, and a frame cap. Helium makes
sure the loader adds nothing on top. [docs/RESULTS.md](docs/RESULTS.md) has the measured numbers,
including how close Helium gets to vanilla.

## Compatibility

* **Fabric mods**: yes. The full public Fabric Loader API (`FabricLoader`, `ModContainer`,
  metadata, versions, entrypoints, ObjectShare, language adapters) is implemented. Fabric's own
  game patches (entrypoint hook, branding) are baked into the game jar and answered by Helium.
* **Quilt**: untested. Quilt mods that only use the Fabric API surface may work when baked from a
  Fabric instance.
* **Forge / NeoForge**: no. Their runtime (ModLauncher, coremods, event bus, FML's own loading
  stages) has no "final bytes" moment to capture in the same way. Use Fabric ports of mods.
* **Mods that need the loader at play time**: mods that reflect into Knot, add Mixin
  configurations late, or ask the `MappingResolver` to map between namespaces other than the
  runtime one. The bake report flags the first two. The `MappingResolver` returns the input
  unchanged, which is right for runtime-namespace lookups (all of 26.x, which ships without
  obfuscation).
* **Minecraft versions**: tested on **26.3** (unobfuscated) and **1.18.2** (obfuscated, Fabric's
  intermediary names; the baked game keeps intermediary names, which is what mods expect). Other
  versions go through the same Fabric pipeline and should behave the same.
* **Mixin config plugins**: Mixin creates each config's plugin and calls `onLoad()` before any mod
  code runs, and some mods keep state there (ModernFix reads its config in it). Helium replays
  `onLoad()` at startup. Plugins that need Mixin's own services there (FerriteCore asks Mixin for a
  logger) are skipped with a one-line note; what they decide was already applied at bake time.
* **Old launcher API**: `net.fabricmc.loader.launch.common.FabricLauncherBase` (used by Cardinal
  Components 4.x and other 1.18-era mods) is answered by Helium. Its class loader is the game's,
  and class bytes are the baked ones.
* **Manningham Mills (mm)**: its edits (enum additions, access changes) run inside Mixin at bake
  time and are baked in. Classes it generates and serves from its own URL are captured into the
  runtime jar. New enum entries get their constructor arguments from a map of live objects
  (`EnumExtender.POOL`) that mm fills while transforming the enum. Helium re-runs the mods' early
  risers at startup and refills that map, so extended enums load the same as on Fabric.
* **MixinExtras**: `MixinExtrasBootstrap.init()` is a no-op under Helium (its injectors already ran
  at bake time), so mods that call it from their pre-launch code (ImmediatelyFast) start normally.

## How it works (for contributors)

* `baker/`: a Fabric mod with a `preLaunch` entrypoint. At that point Fabric has resolved mods,
  remapped the game and bootstrapped Mixin. For every class of every Knot code source (game jar,
  mod jars, the libraries Fabric moved onto Knot) it asks Fabric for the pre-Mixin bytes (game
  patches, class tweakers, `@Environment` stripping), then calls `IMixinTransformer.transformClassBytes`.
  Mixin returns the very same array when nothing applied, and that is how real changes are told
  apart from re-serialization. Untouched classes are written byte-for-byte from the original.
  Afterwards it collects:
  * classes that only ever existed in memory: Mixin's synthetic classes (`Target$Anonymous$…`,
    `Args$…`) via `generateClass`, and MixinExtras' generated `Local*RefImpl` via
    `ClassGenUtils.getDefinitions()`;
  * the Mixin/MixinExtras runtime classes that baked code references (`CallbackInfo`, …),
    found by walking references from baked code with ASM;
  * the manifest: mods, metadata, entrypoints, language adapters, in Fabric's order.
  Then it writes a **flat** version JSON (no `inheritsFrom`): the baked game jar is the version
  jar, and patched vanilla libraries replace their originals in place. Zalith 2 appends a child
  version's libraries after the parent's and drops a child's JVM arguments, so a flat version is
  the only layout where the patched copies win.
* `runtime/`: `HeliumMain` (records the launch arguments, runs `preLaunch`, calls the vanilla
  main), `net.fabricmc.loader.impl.FabricLoaderImpl` (same class name as Fabric's, so
  `FabricLoader.getInstance()` resolves to it), and `…game.minecraft.Hooks`, which the baked
  Minecraft classes call to run `main` and `client` entrypoints. The public API sources are
  Fabric's own (Apache-2.0, see `NOTICE`), so mods link against them unchanged.
* `tools/`: `hlaunch.py` (PC launcher with Zalith's class path semantics) and `measure.py`.

## Building

JDK 21+ and Gradle 8+: `gradle build`. The outputs are `baker/build/libs/helium-baker-<v>.jar`
(the only file you need; it contains the runtime) and `runtime/build/libs/helium-runtime-<v>.jar`.

## License

Apache-2.0. See `LICENSE` and `NOTICE`.
