# Changelog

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
