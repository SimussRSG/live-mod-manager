# Live Mod Manager

![icon](icon.png)

Manage your Mindustry mods **without restarting the game**. Enable, disable, reload, and install mods right while Mindustry is open.

> **Desktop only** — works with **Mindustry v160.9+** on Windows, Linux, and macOS (Java 25 bundled JRE). Android and iOS are not supported.

---

## What it does

Normally, Mindustry closes and asks you to restart every time you toggle or install a mod. **Live Mod Manager** removes that wait:

- **Instant on/off & reload** — turn Java, JS, and content mods on or off and reload them live. Even the built-in Mods menu works without restarting.
- **Built-in mod browser** — search and install mods directly from GitHub without leaving the game.
- **Crash protection** — if a mod breaks while loading or running, it is automatically isolated and disabled so your game keeps running.
- **Profiles & batch queue** — save your favorite mod setups (plus built-in *Vanilla*, *MP-Safe*, and *All* presets) and switch between them in one click.
- **Dev Mode auto-reload** — watch a local mod `.jar`/`.zip` and automatically reload it whenever you rebuild.
- **Undo & conflict warnings** — quickly undo your last toggle and spot conflicting mods before they cause issues.
- **17 languages** — English, Русский, Español, 中文, العربية, Türkçe, Français, Deutsch, and more.

## Installation

1. Download **`live-mod-manager-1.0.0.jar`** from the [Releases](https://github.com/SimussRSG/live-mod-manager/releases/latest) page.
2. Put it in your Mindustry `mods/` folder (or import it via the in-game Mods menu).
3. Launch Mindustry once — from then on, you can manage mods live!

## How to open

- Click **Live Mods** in the Main Menu, inside the standard **Mods** dialog, or in **Settings** (`Live Mod Manager`).
- Or press **`F8`** anytime (even in-game).
- Press **`Ctrl+F`** inside the manager to jump to the search bar.

## Good to know

- **Multiplayer safety:** While connected to a server, content mods are locked from toggling so you don't get desynced; client-only UI mods stay toggleable.
- **In-game content mods:** Turning off a content mod during an active match safely exits back to the main menu first so the game doesn't crash (save your map before disabling).
- **Reporting issues:** If something misbehaves, please open an issue with your `crashes/crash-report-*.txt` file, `last_log.txt`, and the list of enabled mods.

---

## По-русски

**Live Mod Manager** позволяет включать, выключать, перезагружать и скачивать моды в **Mindustry** прямо во время работы игры — без постоянных перезапусков.

- **Только для ПК** (`Mindustry v160.9+`, Java 25). На Android/iOS не работает.
- **Установка:** скачайте `live-mod-manager-1.0.0.jar` из раздела [Releases](https://github.com/SimussRSG/live-mod-manager/releases/latest) и положите в папку `mods/`.
- **Открыть:** кнопка в главном меню, в окне модов, в настройках или клавиша **`F8`** (`Ctrl+F` — поиск).
- **Безопасность:** в мультиплеере контент-моды блокируются от переключения, а при отключении контент-мода во время матча игра аккуратно выходит в меню, чтобы не крашнуться.

## License

[MIT](LICENSE)
