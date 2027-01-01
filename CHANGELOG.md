# Changelog

## v1.1.3 (2027-01-01)

- Closed all 5 lifecycle & ownership audit findings:
  - Always clears `TechTree.context` in `finally` inside `ContentHotSwapper.initializeNewContent()`.
  - Sets `Vars.content.setCurrentMod(mod)` (and clears `TechTree.context`) around `mod.init()` and targeted lifecycle event replay so late-registered sub-content/tech nodes are owned by the mod.
  - Commits `Core.bundle` snapshot diff again after `mod.init()` / lifecycle replay so late localization keys are restored on unload.
  - Wraps `finishModSpritePack` / `finishBatchSpritePack` (`createIcons` + `AtlasPackEvent`) in `journal.commitDiff()`.
  - Deduplicated Stage C enable logic between `hotEnable()` and `hotEnableBatch()` via shared `runInitAndReplay()`.

## v1.1.2 (2027-01-01)

- **Fixed `MultiCrafter` (e.g. `Project Factorization`) recipes breaking on hot-update / hot-reload:**
  - Sets `Vars.content.setCurrentMod(mod)` around `Content.init()` / `postInit()` and records newly registered sub-content (such as `MultiCrafter`'s `Recipe` objects built from `jsonRecipes`) in `RegistrationJournal` so they are properly attributed to the owning mod and cleanly removed on unload instead of colliding with stale recipes pointing to unloaded items/liquids.

## v1.1.1 (2027-01-01)

- **Removed disable/delete block on Live Mod Manager itself:**
  - Players can now disable or remove **Live Mod Manager** normally from both Mindustry's built-in **Mods** dialog and Live Mod Manager's own card (no more `"Protected"` lock).
  - Disabling sets `mod-hotwire-enabled = false` and marks restart required (`requiresReload = true` only for self).
  - Removing deletes the archive immediately (or schedules `deleteOnExit()` if Windows locks the running JAR) and triggers the standard Mindustry restart prompt.

## v1.1.0 (2027-01-01)

Major systemic stability upgrade covering all 6 core protection layers:

- **Reversible unified environment atlas (`AtlasHotPatcher`)**: saves the immutable vanilla `grass1` texture and original region UVs before the first stitch, tracks active environment mod owners, and restores vanilla cleanly while reclaiming `unifiedEnvTexture` VRAM when the last environment mod unloads.
- **Pre-flight compatibility detector (`ModRiskScanner`)**: flags older Java mods targeting Mindustry `< 154`, known removed Arc/Mindustry v160 APIs (e.g. `ObjectIntMap$Keys.toArray() -> Seq`, `ModsDialog$ModInfo`), and broken JS `require("planet")`; displayed in the `Journal` Inspector.
- **`GlobalStateAuditor` Auto-Heal + `Audit` button (`Journal`)**: adds `auditAllUnloaded()` and `auditAndHealMod()` (auto-cleaning safe collections on teardown) plus a live **Audit** button in the `Journal` tab.
- **Arc `Timer.Task` cleanup (`ThreadCleanup`)**: cancels scheduled `arc.util.Timer.Task` instances owned by unloaded mods on `Timer.instance()`.
- **Vanilla content mutation snapshot (`VanillaContentSnapshot`)**: captures baseline `Block`, `UnitType`, and `Item` primitive stats once before hot-loading and restores drifted vanilla stats when the last content mod is unloaded.
- **Automated verification (`IdeasVerificationTest` / `verify-ideas.mjs`)**: covers `GlobalStateAuditor` (positive control + 0-leak teardown for `AsyncCore`, `NetServer`, `Administration`, `Styles`), `ModRiskScanner` compat detection, `VanillaContentSnapshot`, and `ThreadCleanup.cancelModTimerTasks`.

## v1.0.5 (2027-01-01)

- Added `GlobalStateAuditor` — automatically scans Mindustry/Arc global registries and hook tables after every mod unload and surfaces any lingering references as warnings (`Vars.asyncCore.processes`, `NetServer` handlers & `invalidHandler`, `Administration` filters, `Styles`, `Shaders`, `Sounds`, `Musics`, `Groups`, `CacheLayer.all`, `EntityMapping`, `LAssembler.customParsers`, `SaveVersion.customChunks`, `Renderer` hooks, `Vars.control.input`, `Core.input.processors`, `Core.app.listeners`, `Events`).
- Closed top system-wide hook teardown gaps:
  - `Vars.asyncCore.processes`: resets and removes mod-owned `AsyncProcess` entries.
  - `Vars.netServer`: removes mod-owned `customPacketHandlers`, `customBinaryPacketHandlers`, `logicClientDataHandlers`, and restores `invalidHandler`.
  - `Vars.netServer.admins`: removes mod-owned `chatFilters` and `actionFilters`.
  - `mindustry.ui.Styles`: captures and restores baseline static style/drawable fields overwritten by mods.
  - `AtlasHotPatcher`: refreshes `Renderer.loadFluidFrames()` during world/HUD visual reloads.

## v1.0.4 (2027-01-01)

- Fixed vanilla floor/wall textures breaking or turning black after hot-loading environment content mods:
  - Immediately syncs `FloorRenderer`'s cached `texture` and `error` fields to the newly stitched unified texture (`RegistryRestorer.syncFloorRendererTexture()`).
  - Reloads vanilla content whose regions moved onto the new unified texture so copied `TextureRegion`s (e.g. `edgeRegions`) never keep stale UVs or references to the disposed previous texture.
  - Preserves exact GL state (`Blending.disabled` + clear `mixcol`) when reading the previous environment texture via offscreen `FrameBuffer`.
  - Prevents `unloadModSprites` from replacing live `FloorRenderer` environment regions with regions from the separate `vanillaAtlas` `Texture` object (which caused `env-error` tiles).
- Cleaned up the startup log line in `HotwireMod` (removed hardcoded `v1.0.0`).

## v1.0.3 (2026-12-31)

- Fixed `ArrayIndexOutOfBoundsException` in `FloorRenderer.drawLayer()` when hot-enabling or hot-disabling content mods that modify `CacheLayer.all` (e.g. `asthosus`, `azimut`, `new-horizon`) by synchronously resyncing `FloorRenderer.cache` via `RegistryRestorer.resyncFloorRendererCache()`.
- Added a VRAM size warning in `AtlasHotPatcher` when the stitched unified `FloorRenderer` texture exceeds 256 MB.

## v1.0.2 (2026-12-31)

- Added post-`ClientLoadEvent` listener adoption so `CrashGuard` also wraps event listeners registered *inside* `ClientLoadEvent` (e.g. `Informatis v1.9.3` `WaveWindow` `NoSuchMethodError` on `WorldLoadEvent`), quarantining incompatible mods instead of crashing to desktop.
- Rebindable hotkey now defaults to **`Shift + \`** (configurable in **Settings → Live Mod Manager**, with `Reset` button and `Esc` cancel).

## v1.0.1 (2026-12-31)

UI polish, unified branding, built-in bug reporting, and repo cleanup.

### Changes
- Renamed all user-facing UI text to **Live Mod Manager** / **Live Mods** across all 17 localization bundles.
- Added built-in **Report Bug** dialog (always accessible in the bottom-left footer):
  - **Open on GitHub** pre-fills a structured Issue using `.github/ISSUE_TEMPLATE/`.
  - **Send to Discord** sends rich diagnostics (Mindustry/mod version, OS, Java, GPU, heap memory, game state/map, locale, ClassLoaders, quarantine, recent actions, latest crash/stacktrace) through a rate-limited Cloudflare Worker proxy — zero raw webhook URLs in the JAR or repo.
  - **Copy Report** copies the Markdown snapshot to the clipboard.
- Added `◀` / `▶` horizontal scroll arrows to the **Profiles** strip (`Mods`) and **Inspect Mod** bar (`Journal`).
- Fixed button text wrapping in `Journal` (`ALL`, `WARN`, `ERR`, `Export`), the conflicts banner (`Journal`), and the `Report Bug` dialog layout.
- Fixed mod card icon sizing so the Watch (`Eye`) button stays cleanly centered inside its frame.
- Header version is now read dynamically from `mod.hjson`.
- Added screenshots to `README.md` and removed internal test suites/test mods from the public repository.

## v1.0.0 (2026-12-31)

Initial public release of **Live Mod Manager** (HotWire engine) for Mindustry `v160.9+` (Desktop JVM, Java 25).

### Highlights
- Live enable, disable, reload, install, and remove for Java, Rhino JS, and HJSON/data mods with zero restarts via `HotwireModsProxy`.
- Copy-on-write `arc.Events` teardown preventing `NullPointerException: items[i] is null` during mid-event unload or `CrashGuard` rollback.
- Full delayed-callback isolation: `arc.util.Time.runs` / `EntityGroup.timeRuns` purging (`removePendingTimeRuns`), `GuardedTaskQueue` (`Core.app.post`), and `GuardedHttpExecutorService` (`arc.util.Http.exec`).
- Unified `FloorRenderer` environment atlas stitching (`mergeEnvironmentPagesIntoFloorTexture`) so hot-loaded content mods' floors and walls share the single GPU texture with vanilla `grass1`.
- Automatic safe exit to main menu before unloading a content mod during an active match (`Teams.updateTeamStats` crash protection).
- Full Mindustry `v160.9` registry restoration (`Groups.*`, `Net` packets with non-null `NO_OP_PACKET_PROV`, `CommandHandler`, `Vars.ui.*`, `InputHandler`, `EntityMapping`, `CacheLayer`, `SaveVersion.customChunks`, `LAssembler.customParsers`, `Sounds`/`Musics`/`Shaders`, `KeyBind`, `Fonts`, `Core.assets.loadQueue`).
- Security & integrity hardening: `ArchiveValidator` (corrupt ZIP, ZIP-slip, entry/size caps, self-overwrite block) enforced on both local `hotInstall` and background `HotwireModsProxy.importMod`, plus automatic rollback on failed updates.
- Matte Black & Emerald 4-tab UI (`Mods`, `Browse`, `Dev Mode`, `Journal`), `F8` hotkey, `Ctrl+F` search focus, stacked HUD toasts, `escapeMarkup` protection, cached conflict detection, risk scanner, custom profiles, batch queue, and undo stack.
- 17 localized bundles with full 119-key parity.
- Automated verification suite covering engine integration, global registries, chaos/fuzz, and a 66-step real-OpenGL GUI stress test.
