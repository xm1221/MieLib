# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added

- Pattern Studio (`tools/pattern-studio/`): zero-dependency Python local web tool + hex canvas (reusing MIT-licensed `PatternDrawing.js` from `hexcasting.cn`) with mtime-cached scanning, 0ms client-side signature/shape conflict checking, a searchable SVG pattern library with surgical in-place editing, one-click native folder picker & sibling-repo discovery for `.env` management, unified-diff preview, and safe writers for `.kt`/`.java` registries, `.json`/`.flatten.json5` lang files, and `ActionTags.kt` (development helper only; not packaged into mod jars).

- `MieRender` (`cn.xm1221.MieLib.render`): server-side custom world-rendering API (`add`, `remove`, `removeAll`, `get`, `findInRadius`, `findByOwner`, `captureVista`, `getVista`, `clearByPlayer`, `clearInRadius`) with `RenderShape` (`Polyline`, `Polygon`, `Surface`, `Vista`, `Window` backed by `WindowMesh` `Outline`/`Triangles`/`Grid` and optional `targetDimension`), `RenderStyle` (RGB or dynamic `FrozenPigment`, opacity — allowing up to `1.0` for `Window`, line width incl. `0` for borderless windows, glow intensity, per-viewer UUID filter), `RenderEntry` (temporary in-memory or permanent `SavedData`), RLE-compressed `VistaScene` block-snapshot capture, and live incremental `RemoteWindowSnapshot` capture for cross-dimension and beyond-render-distance windows.
- S2C render sync networking (`MsgRenderAddS2C`, `MsgRenderRemoveS2C`, `MsgRenderFullSyncS2C`, `MsgVistaSceneS2C`, `MsgRemoteWindowSnapshotS2C`), dimension-scoped `RenderShapeStore` + overworld `RenderGlobalData`, and `/mielib render clear|list` OP commands.
- Cross-loader Fabric & Forge client world renderer (`MieWorldRenderer`, `ShapeRenderer`, `VistaRenderer`, `WindowPortalRenderer`, `MieRenderTypes`) with fullbright additive + outer-halo glow rendering, polyline octagonal joint caps, two-pass `cutoutMipped` + `translucent` (incl. fluids, real sky/block lighting, column biome tints, and dimension sky/fog backdrop) `VertexBuffer` meshes for vistas and cross-dimension/long-distance portal windows, and true parallax free-form portal windows (Ear-Clipping triangulation + barycentric UV projection + zoom/mirror target axes + ping-pong double-buffered recursive window-in-window feedback, custom shape/vista visibility inside portal passes with exit-aperture self-occlusion suppression, and optional `VistaScene` / `RemoteWindowSnapshot` rendering).
- `MielibServerConfig` render limits (`renderMaxTempPerPlayer`, `renderMaxPermanentPerPlayer`, `renderMaxShapeExtent`, `renderMaxPointsPerShape`, `renderMaxAlpha`, `renderMaxDurationSeconds`, `renderMaxVistaSide`, `renderMaxVistaScenesPerPlayer`, `renderMaxVistaScenesTotal`, `renderSyncDistance`, `renderRemoteWindowRadius`).

- `SpellcastingGuiAccess` (`cn.xm1221.MieLib.client.SpellcastingGuiAccess` + `GuiSpellcasting.mielib()`): unified client session & embedding API on `GuiSpellcasting` (viewport overrides `hexSize`/`coordsOffset`, `tick` toggling, `MsgNewSpellPatternC2S` interception + `onDrawPattern` callback, `keepOpenOnStackClear`, `clearPatterns`, `setPatternType`/`setLastPatternType`, `clearStackDisplay`, `recalculateIotaDisplays`, `cancelStroke`, and read-only access to `handOpenedWith`, `patterns`, `cachedStack`, `isStrokeActive`, `isDrawing`, `wipPattern`).
- `SpellcastingClientEvents` (`cn.xm1221.MieLib.registry.SpellcastingClientEvents` + `MsgNewSpellPatternS2CMixin`): centralized `PRE`/`POST` listeners for `MsgNewSpellPatternS2C` on the client thread and post-update listeners for `GuiSpellcasting.recvServerUpdate`, avoiding duplicate client mixins across addons.
- `DrawPatternWorker.DrawPatternContext` & `DrawPatternHook.effect(..., ctx)`: passes `gui`, `index`, `pattern`, `isWip`, and `seed` to `DrawPatternWorker` (defaulting to the existing `seed` overloads for backwards compatibility), plus `DrawResult.withColor` / `copy` helpers.
- GenHexBook CI: `doc/genhexbook/mods.yml` lists Hex Casting and addons (Modrinth / Maven / CurseForge / URL, optional `enabled`, plus a gitignored `doc/genhexbook/mods-local/` jar drop-in). `.github/workflows/genhexbook-pages.yml` builds the Fabric jar, resolves that list, boots a headless Fabric server, runs `/genHexBook` with `-Dmielib.genhexbook.siteUrl=`, and deploys `site/` to Cloudflare Pages and/or GitHub Pages. Cloudflare is skipped when `CLOUDFLARE_API_TOKEN` or `CLOUDFLARE_ACCOUNT_ID` is unset; GitHub Pages uses `actions/deploy-pages` (or `peaceiris/actions-gh-pages` when `GENHEXBOOK_GH_PUBLISHER=peaceiris`). Docs: `docs/genhexbook.md`.
- `/genHexBook`: export Hex Casting Patchouli book (`thehexbook`) to a static site from the **live** action registry. The command now dumps a self-contained [hexdoc](https://pypi.org/project/hexdoc/) project (`<out>/hexdoc-project/`: `resources/` merged from `mods/*.jar`, `patterns-registry.json` from the live Action registry, `hexdoc.toml`, `.env`, companion `src/`), runs the real `hexdoc build --branch main`, and copies the result to `<out>/site/`; Markdown export and the `127.0.0.1` server are still available, and the Cloudflare Pages deploy hint now points at `<out>/site`. hexdoc is resolved via `-Dmielib.genhexbook.hexdoc=`, `PATH`, `-Dmielib.genhexbook.python=`, or a well-known venv; a bilingual install hint is printed when it is missing. The in-house HTML renderer (`HtmlRenderer`, `PatternSvg`) and `-Dmielib.genhexbook.revealGreat` are removed. Companion package: `doc/genhexbook/` (also shipped inside the jar). Docs: `docs/genhexbook.md`.
- HexCLI: optional HTTP JSON endpoint for browser frontends (off by default). `-Dmielib.hexcli.http=true` (plus HexCLI itself, so also `-Dmielib.hexcli=true`; alternative server config keys `enableHexCliHttp` / `hexCliHttpPort` / `hexCliHttpBind` / `hexCliHttpCors`) starts a JDK `HttpServer` with `GET /v1/health` and `POST /v1/rpc`, a thin adapter over the existing `HexCliOps` (same commands, same token as the TCP remote, `server.submit(...).get(...)` for all game work). Binds `127.0.0.1` by default (explicit `InetAddress.getByName`, not `getLoopbackAddress()`), configurable CORS allowlist with `http://host:*` port wildcards, and writes `hexcli/http.json` (`host` / `port` / `token` / `protocol` / `version`) next to `client.json`, deleting it on stop. Also `HexCliIotas.toJson` now emits `value` for double/boolean/null iotas and `pattern: {startDir, angles}` for `PatternIota` (mini glyph rendering). Docs: `docs/hexcli-http.md` / `docs/hexcli-http.zh-CN.md` and a bilingual section in `HEXCLI.md`; protocol spec in HexSimulator `docs/PROTOCOL.md`.
- HexCLI one-click installer (`hexcli-installer` subproject, plain Java 17, no third-party dependencies): `install` downloads and sha512-verifies the Fabric server launcher and every runtime mod from the embedded manifest (idempotent, `--mod-override name=path` for local jars), writes `eula.txt` / `server.properties` only when absent, and generates `start-server` / `connect` / `start-and-connect` scripts; `verify` re-checks all hashes. Bootstrap scripts (`hexcli-installer/dist/install.sh`, `install.ps1`, `install.bat`) fetch a private Temurin JRE 17 into `./runtime` (sha256-checked, system Java and PATH untouched), and `:hexcli-installer:packageDist` builds the Linux/macOS/Windows archives. `hexcli-installer/tools/gen-manifest.py` generates the manifest from `manifest/mods.lock.json` (Modrinth) plus the built MieLib jar, with a `--check` drift mode; `.github/workflows/hexcli-release.yml` builds, smoke-tests and publishes it on `hexcli-v*` tags. The archives are written by `hexcli-installer/tools/PackageDist.java` (JDK-only, fixed timestamps and modes, so the same inputs give byte-identical archives); `.gitignore` now un-ignores `hexcli-installer/dist/` (the Python template's `dist/` rule was hiding the bootstrap scripts). See the new "一键安装包" section in `HEXCLI.md`.
- HexCLI installer: download progress bars (in-place bar with percent / MB / speed on a terminal, 25% steps when redirected, `HEXCLI_PROGRESS=0|1`; `install.sh` uses curl `--progress-bar` / wget `--show-progress` and `install.ps1` a streamed bar for the JRE); selectable Java (`--java` / `-Java` / `HEXCLI_JAVA` accept an executable or a JDK/JRE home, must be 17+, then `JAVA_HOME` if 17+, then `./runtime`, then Temurin); selectable download source (`--mirror official|bmclapi` / `--download-source` / `HEXCLI_MIRROR`, custom `--url-rewrite from=to` / `HEXCLI_URL_REWRITE`, `--github-proxy` / `HEXCLI_GITHUB_PROXY` also used for the Temurin JRE, `--adoptium-api`, `--no-fallback`; official URLs are tried after a failing mirror and mod hashes are still checked against the manifest). `install.sh` now takes the JRE checksum from the `package` entry of the Adoptium response (macOS lists the `.pkg` installer first, which made the checksum check fail).
- `CastingVM.replaceEnv(next: CastingEnvironment)` (`cn.xm1221.MieLib.vm`) replaces `env` on the existing VM and runs `triggerCreateEvent` with the current image user data, so later `executeInner`, `postExecution`, and `postCast` see the new environment. Callers should call it from a Before `CastingVMWorker` and must not cancel just to swap the env.
- HexCLI (now part of MieLib, in `common` / `fabric` / `forge`; no separate mod id or jar): run Hex code in hexParse syntax on a headless dedicated server via `/hexcli run <code>` or raw `> <code>` console lines; persistent stack/ravenmind across commands, `/hexcli stack`, `/hexcli reset`, `/hexcli tick <n>`, `/hexcli wait [quiet] [timeout]`; observes every `CastingEnvironment` on the server (root vs spawned) and logs stack, mishaps and media used.
- HexCLI public env registration API (`cn.xm1221.MieLib.hexcli.api`: `HexCliAPI.registerEnv`, `EnvSpec`, `CasterKind`, `HexCliEnvContext`/`HexCliEnvFactory`), built-in `mielib:packaged` env (cypher/trinket/artifact), `hexcli env list` / `hexcli env use <id|auto>`, profile `envData`, and an unshipped `hexcli_example` addon source set (`:fabric:runHexcliExampleServer`) demonstrating the soft-dependency pattern.
- HexCLI on Forge (`:forge:runHexcliServer`); dev runs `:fabric:runHexcliServer` / `:fabric:runHexcliExampleServer` / `:forge:runHexcliServer`.
- MieLib server config option `enableHexCli` (default `false`) and launch argument `-Dmielib.hexcli=true` to enable HexCLI.
- `HEXCLI.md` at the repo root (moved from `hexcli/README.md`).
- HexCLI standalone terminal client (`hexcli-client` Gradle subproject, plain Java 17, not a mod and not in any mod jar): `:hexcli-client:fatJar` produces `hexcli-client-<version>-all.jar`; connects over loopback to the server's HexCLI remote endpoint (`hexcli/client.json`, random token), JLine REPL with history, multi-line input, tab completion, colored stack rendering, `stack` / `reset` / `env` / `profile` / `media` / `tick` / `wait` / `cmd` / `run` / `cast` / `help` / `quit` commands (bare words matched on the first word, before falling back to hex code), async cast/print events, automatic reconnect, and `--exec <code>` for scripting.
- HexCLI remote server (`cn.xm1221.MieLib.hexcli.remote`): loopback-only newline-delimited JSON protocol with token handshake, structured `run` replies (iotas as JSON with type/text/color/rich segments/children), push events for spawned casts and prints, and `HexCliOps` shared by the console commands and the remote endpoint.
- MieLib server config option `hexCliPort` (default `0` = pick a free port) and launch argument `-Dmielib.hexcli.port=<n>`.
- `HexCliIotas`: entity iotas now render as `<type> "<name>" @ x, y, z #<uuid8>` instead of the Inline placeholder, in console output, ravenmind text and JSON.
- `mielib.utils.extractNestedJar` buildSrc helper (extracts jar-in-jar dependencies such as hexParse's yclib into the dev runtime).

- HexCLI terminal client: `run --step <code>` / `cast --step <code>` steps through the top-level iotas one at a time on the server (`step.begin` / `step.next` / `step.abort`; Enter = next, `c` = continue, `q` = abort, stops on a mishap); `run --file <path>` / `cast --file <path>` casts a UTF-8 `.hexparse` file (combinable with `--step`, path completion), top-level `-f, --file <path>` option, a general `--xxx` option convention for commands, and `docs/examples/hexcli/demo.hexparse`.

### Fixed

- Portal window entity & block-entity rendering (`WindowPortalRenderer`): matched offscreen `PortalBufferPair` dimensions to `mainRenderTarget` so `LevelRenderer`'s internal `entityTarget.clear()` + `bindWrite(false)` no longer shifts/scales entities and block entities under a mismatched viewport; synced `PoseStack.last().normal()` and `RenderSystem.setInverseViewRotationMatrix` with the portal view rotation in 1.20.1; and updated `PortalCamera` with distance-based `detached` state (so the player entity is visible through windows) and full 3D roll orientation for billboards.
- Portal window renderer (`WindowPortalRenderer`): deferred offscreen portal rendering until `ReceivingLevelScreen` closes and the player's spawn chunk is compiled, removed per-frame `LevelRenderer.needsUpdate()` starvation, instantiated a fresh `PortalCamera` per portal (without `thirdPerson` raycasts) to avoid racing with `LevelRenderer.setupRender`'s background chunk update, restored `VertexSorting` and `InverseViewRotationMatrix`, and added finite/non-degenerate basis and matrix guards before `prepareCullFrustum` to prevent infinite loops in `Frustum.offsetToFullyIncludeCameraCube`.
- `RenderShape.Window.fromTag`: migrated legacy `0.0.4` saved NBT entries missing `mesh`/`planar` tags to a 4-vertex `WindowMesh.Outline` quad with `isPlanar = true` instead of an empty mesh.

- HexCLI dev runtime: `fabric/hexcli-extra-mods/miehex-fabric-nojij.jar` is added to the Loom runtime only when that local E2E jar is present. A clean checkout (CI) no longer fails configuring `:fabric` because the gitignored file is missing.
- `/genHexBook` hexdoc dump: the project is now `git init`-ed with an empty commit (hexdoc requires a repository); `resources/` is wiped before each dump (re-runs reported `dumped 0`); only `en_us`/`zh_cn` language files survive the merge (invalid tags such as cloth-config's `en_ud` and Patchouli's broken `zh_cn.json` aborted the build); and `patterns-registry.json` exports addon patterns only, since hexdoc-hexcasting already ships the `hexcasting:` ones (`Duplicate pattern id`). The bilingual install hint is now only shown when hexdoc is actually missing, not on any build failure.
- HexCLI crashed on startup with `NoSuchMethodError: 'void io.yukkuric.hexparse.hooks.GreatPatternUnlocker.setDirty()'` in production (the dev runtime resolves it). `GreatPatternUnlocker` inherits `SavedData.setDirty()`, but the direct call was compiled against hexParse's obfuscated override, which hexParse 1.12.0 no longer declares. The call now goes through `((SavedData) un).setDirty()` (remapped to the vanilla method), which works with any hexParse version.
- `GuiSpellcastingMixin` no longer marks the whole `@WrapOperation` as `remap = false`. `GuiSpellcasting.render` is `Screen.render` and must be remapped; only the `RenderLib.drawPatternFromPoints` invoke target stays unmapped. Fabric was looking up a method literally named `render` and failing to load.

### Changed
- Before `CastingVMWorker`s can skip the original `executeInner` with `CastingVMCall.setResult` and without `cancel`. A result already set by Before is kept; `cancel` still stops later Before workers and still requires a result.
- HexCLI preloads base Hex `Mishap` first (then common subclasses, esp. `MishapEvalTooMuch`) on `SERVER_STARTED`. HexOP Delay's Gambit recovers from `StackOverflowError` (delay-0 recursion) by `new MishapEvalTooMuch()`; if `Mishap.<clinit>` first runs during that SOE recovery the JVM permanently poisons the base class (`NoClassDefFoundError: Could not initialize class …Mishap`) and every mishap dies. Preload on a healthy stack avoids that. (`Mishap.<clinit>` itself only constructs Companion — no dedicated-server / fake-player init bug.)
- HexCLI crash messages call out mishap-class NCDFE / SOE from recursive delay-0 schedules and say to restart if already poisoned.

- HexCLI terminal client: cast resolution `ESCAPED` is yellow (EVALUATED green; ERRORED / others red).
- **Hex Casting dependency bumped 0.11.3 → 0.11.4** (and its required **Inline 1.20.1-1.0.1 → 1.20.1-1.2.2**). 0.11.4 ships real JVM `default` methods on `ConstMediaAction` (`operate` / `getMediaCost` / `executeWithOpCount`), which fixes `AbstractMethodError` from addons compiled with newer Kotlin `jvm-default` (notably HexOverpowered Delay's Gambit / `OpScheduleCall`). No MieLib mixin needed.
- HexCLI remote: broadcast of async cast/print events no longer NPEs when the write queue had a null stream (delayed HexOP casts can now reach a connected client).
- HexCLI: cast crashes (including `AbstractMethodError`) return a clear error line to the client, not only a server log.


- HexCLI terminal client: each mishap is shown once, prefixed with its step (`! step N: ...`), instead of again as a caster chat `message:`; garbage iotas render as `<garbage>`; list iotas render inline on one line (`[a, [b, c], d]`, per-type element colors, bright depth-colored brackets, `… (+N)` past 500 elements, no manual wrapping); colors too dark for a dark terminal are lightened; truecolor output when the terminal advertises it.
- **HexCLI is off by default** and must be enabled explicitly (`-Dmielib.hexcli=true`, which wins, or `enableHexCli = true` in the MieLib server config); it also needs hexParse installed. Nothing is registered while it is off.
- **HexCLI env ids are now `mielib:staff` / `mielib:circle` / `mielib:packaged` / `mielib:auto`** (bare paths such as `staff` still default to the `mielib` namespace). `HexCliAPI.MOD_ID` is replaced by `HexCliAPI.NAMESPACE` (= `mielib`).
- HexCLI moved from the standalone `hexcli` subproject into MieLib's `common` (loader-agnostic, Architectury events / `@ExpectPlatform` fake player) plus `fabric` / `forge` implementations; `hexcli/` and the `hexcli` mod id are gone, the example addon is the Fabric `example` source set.
- The `> <code>` console shortcut mixin now lives in `cn.xm1221.MieLib.mixin.hexcli.DedicatedServerConsoleMixin` (registered under `server` in `mielib-common.mixins.json`) and only rewrites input while HexCLI is active.
- hexParse is an optional (soft) dependency of MieLib: Fabric `suggests`, Forge non-mandatory dependency, compile-only in `common`.
- **BREAKING**: `IotaDisplayWorker` is now tag-only: constructor is `IotaDisplayWorker(type: IotaType<*>, priority: Int)`, default hook gate is `open fun ifEffect(data: Tag): Boolean = true`, and effect entry is `abstract fun effect(data: Tag, prev: IotaDisplayCall): IotaDisplayCall`.
- Migration: replace `effect(iota: Iota?)` with `effect(data, prev)`, read values from the `KEY_DATA` tag, write needed display info in your iota's `serialize()`, and keep fields of `prev` you don't change.
- `IotaDisplayHook` now executes as `effect(full, initial)`, and workers only run for tags whose `type === worker.type`.
- The `IotaType` mixin is now client-only and wraps static `IotaType.getDisplay` / `getDisplayWithMaxWidth` / `getColor` instead of abstract `display(Tag)`.
- `HookWorkerRegistry` now caches sorted worker order.
- `DrawPatternWorker.ifEffect` / `effect` are now `open` with defaults (`true` / identity) instead of `abstract`.

### Added

- Maven publication for `publishToMavenLocal` (mielib-common / mielib-fabric / mielib-forge).
- `MieIotas.tryDeserialize(full, level)` / `MieIotas.tryDeserialize(type, data, level)` (server cached via Architectury `LifecycleEvent.SERVER_STARTED` / `SERVER_STOPPED`, with `GarbageIota` fallback).
- `IotaDisplayHook.hasWorkersFor` / `displayOf` / `colorOf`.
- Iota display color override support.
- `HookWorkerRegistry.isEmpty()`.
- `DrawPatternWorker` seed-aware overloads: `ifEffect(result, seed)` / `effect(result, seed)`.
- `DrawPatternHook.effect(..., seed)`.

### Removed

- `Tag.toIota(type)` (it deserialized with a null `ServerLevel`).

### Fixed

- Infinite recursion between wrapped `getColor`/`getDisplay` and `IotaDisplayCall.init`.
- Mixin incorrectly targeting abstract `IotaType.display(Tag)`.
- NPE from `!!` when a worker returned null and dead `if (res != null)` branch.
- Iotas being deserialized on the client with a null world (e.g. entity/list iotas could NPE).
- Worker list being re-sorted on every render call.

## [0.0.1] - 2026-10-21

### Added

- Initial version.
- `CastingVMHook` / `CastingVMWorker` / `CastingVMCall` API for extending `CastingVM.executeInner` from addons (MieHex:Revolution etc.).
- `AGENT.md`, the overarching agent guide for working in this repository (including the hook contract).
- Client `DrawPatternHook` / `DrawPatternWorker` registry; a single `GuiSpellcasting` `WrapOperation` on `RenderLib.drawPatternFromPoints` lets addons rewrite `drawLast`/`tail`/`head`/`flowIrregular` (workers run in ascending priority).
- Client `IotaDisplayHook` / `IotaDisplayWorker` registry for overriding iota display text.
- `PriorityWorker` interface and `HookWorkerRegistry<W>` shared registry backing `CastingVMHook`, `DrawPatternHook`, and `IotaDisplayHook` (`ordered()` + `fold`).

### Fixed

- `CastingVM.executeInner`'s original method is now called **exactly once** on the success path and **zero times** when a Before worker cancels; previously it could be called two or three times per cast.
- Before-stage cancellation no longer silently falls back to `original.call(...)`. A Before `cancel` without a result now throws instead of effectively un-cancelling the hook.
- After workers now run even when a Before worker cancelled the original call, so cleanup/logging hooks are not skipped. The After phase starts with `cancelled` cleared (the result is kept), so a Before-stage cancel no longer truncates the After chain after the first worker; only an After-stage `cancel` stops later After workers.
- After-stage `cancel` no longer re-invokes the original method; it adopts the current `result` and stops later After workers.
- A missing final `CastResult` now fails loudly with `IllegalStateException` rather than returning `null`.

### Changed

- Hook execution order is now **ascending `priority`**, with ties broken by the id string, instead of registration order.
- `CastingVMCall.cancel()` is now `cancel(result: CastResult)`; `result` has a private setter and a new `setResult(result)` is available for After workers that only want to rewrite the return value.
- `CastingVMWorker` has a single `execute(...)` entry point; the separate `beforeExecute` / `afterExecute` abstract methods were removed in favour of the `isAfter` constructor parameter.
- Workers now receive the `CastingVM` instance (`vm`), allowing hooks to read/modify the VM image and environment.
- `CastingVMHook` KDoc updated to describe the actual pipeline.
- Duplicate `CastingVMHook.register` ids **overwrite** the previous worker (with a warn log) instead of throwing, so addons can replace a hook flexibly.
- `CastingVMWorker` / `DrawPatternWorker` / `IotaDisplayWorker` implement `PriorityWorker`; constructors unchanged for source compatibility.
- `DrawPatternHook` / `IotaDisplayHook` now use the same `ConcurrentHashMap` + overwrite-warn + id-tiebreak behaviour as `CastingVMHook` (was silent overwrite / unordered ties).
- `CastingVMHook.execute` semantics unchanged; only ordering lookup moved to `HookWorkerRegistry.ordered()`.
