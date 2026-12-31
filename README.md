# Live Mod Manager v1.0.0

**Enable, disable, reload & install Mindustry mods live — zero game restarts!** *(Powered by HotWire engine.)*

HotWire lets you hot-load, hot-unload, hot-reload, install from GitHub, and auto-reload local mod builds without closing Mindustry.

> **Platform requirement:** Desktop JVM only (`Mindustry v160.9+`, Java 25 bundled JRE). Android and iOS are **not** supported.

---

## Features

- **Zero-Restart Live Toggle:** Enable, disable, reload, install, and remove Java, Rhino JS, and HJSON/data mods at runtime. Intercepts `Vars.mods` (`HotwireModsProxy`) so even the built-in Mods dialog applies changes live without exiting the game.
- **Deep Teardown & Global Hook Restoration:** Tracks and unwinds `Events` (copy-on-write), `Timer.Task`, `Time.runs`, `TaskQueue` (`Core.app.post`), `Http.exec`, `Groups.*`, `Net` packets/listeners, `CommandHandler`, `Vars.ui.*`, `InputHandler`, `EntityMapping`, `CacheLayer`, `SaveVersion.customChunks`, `LAssembler.customParsers`, `Sounds`/`Musics`/`Shaders`, `KeyBind`, `Fonts`, `I18NBundle`, `FileTree`, `TechTree`, `Content`, and `ClassLoader`s.
- **Unified `FloorRenderer` Environment Atlas:** Automatically stitches hot-loaded mod `PageType.environment` sprite pages onto the shared `grass1` GPU texture so mod floors and walls render properly instead of showing `env-error`.
- **CrashGuard & Async Isolation:** Wraps lifecycle calls, event listeners, timers, `Core.app.post` (`GuardedTaskQueue`), and `Http.exec` (`GuardedHttpExecutorService`) so late background callbacks from unloaded mods never crash the game to desktop.
- **In-Game Safety:** Automatically exits an active match back to the main menu before unloading a content mod to prevent `ArrayIndexOutOfBoundsException` in `Teams.updateTeamStats`. Protects multiplayer sync by keeping content mods locked while connected to a server.
- **GitHub Browser & Local Install:** Pre-flight ZIP/JAR safety validation (`ArchiveValidator`: corrupt archives, ZIP-slip, entry count, size limit, self-overwrite protection) with automatic rollback on failed updates.
- **Dev Mode Auto-Reload:** Polls watched mod archives or external build outputs with write-stability debouncing and hot-reloads automatically.
- **Profiles, Batch Queue & Undo:** Built-in `Vanilla`, `MP-Safe`, and `All` presets plus persistent custom profiles, multi-mod batch atlas packing, and Undo stack.
- **Risk Scanner & Conflict Detector:** Pure-Java constant-pool scanner showing hook/override/bundle conflicts and risk badges.
- **17 Localizations:** Complete 119-key bundle parity across `en`, `ru`, `es`, `zh`, `ar`, `tr`, `fr`, `de`, and more.

## Controls

- Open **HotWire** from the Main Menu, the standard Mods dialog, Settings, or press **`F8`**.
- Press **`Ctrl+F`** inside HotWire to focus the active search bar.

## Known Limitations

- **Desktop JVM only / Java 25:** Built with `--release 25` to match Mindustry `v160.9` bundled JRE. Custom launchers running Java 17/21 will not load this JAR.
- **Arbitrary mod threads & `Unsafe`:** Pure-Java teardown interrupts live mod-owned threads and resets `contextClassLoader`, but cannot forcibly stop arbitrary third-party `ExecutorService` pools or intercept `sun.misc.Unsafe` mutations without a `-javaagent`. Some mods may still retain their unloaded `ClassLoader` in memory until restarted.
- **ThreadLocal scrubbing:** Full `ThreadLocalMap` inspection requires `--add-opens java.base/java.lang=ALL-UNNAMED`; otherwise HotWire logs a single warning and skips it safely.
- **Content mod hot-unload:** Disabling a content mod during an active match safely resets to the main menu (unsaved match progress will be lost).

## Reporting Bugs

Please include the relevant crash report from `crashes/crash-report-*.txt` and `last_log.txt`, along with the list of enabled mods and the HotWire Journal stacktrace (`Journal` -> `Copy Log`).

---

## Кратко (RU)

**Live Mod Manager** — менеджер живой загрузки, выгрузки и перезагрузки модов для **Mindustry Desktop JVM (`v160.9+`, Java 25)** без перезапуска игры.

- Открывается из главного меню, окна модов, настроек или по клавише **`F8`** (`Ctrl+F` — поиск).
- **Только для ПК** (Android/iOS не поддерживаются).
- Перед выгрузкой контент-мода во время активного матча автоматически возвращает в главное меню (чтобы избежать краша `Teams.updateTeamStats`).

## License

MIT License — see [LICENSE](LICENSE).
