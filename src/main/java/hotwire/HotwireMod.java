package hotwire;

import arc.*;
import arc.input.*;
import arc.scene.ui.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.mod.*;

import hotwire.core.*;
import hotwire.ui.*;

/**
 * Entrypoint for HotWire v1.0.0 — Desktop JVM Live Mod Manager for Mindustry.
 */
public class HotwireMod extends Mod{

    private static HotwireEngine engine;
    private static HotwireDialog dialog;
    private static HotwireHudToast toast;

    public static HotwireEngine engine(){
        return engine;
    }

    public static HotwireDialog dialog(){
        return dialog;
    }

    public HotwireMod(){
        Log.info("[HotWire] Mod v1.0.0 constructed (Desktop JVM live mod manager).");
    }

    @Override
    public void init(){
        HotwireModsProxy proxy = HotwireModsProxy.install();
        engine = proxy.engine();
        engine.adoptStartupModListeners();
        Log.info("[HotWire] Engine initialized. Active mods: @, child ClassLoaders: @",
            Vars.mods.getMods().size, engine.classLoaderRegistry().childCount());

        if(!Vars.headless && Vars.ui != null){
            // Insert a first-priority ClientLoadEvent hook at index 0 so Java mods whose Mod.init()
            // ran alphabetically AFTER HotwireMod (e.g. mi2-utilities-java, mindustry-tool, new-horizon)
            // are adopted BEFORE their ClientLoadEvent listeners execute!
            var evMap = ModsReflect.getEventsMap();
            arc.struct.Seq<arc.func.Cons<?>> clientSeq = evMap.get(ClientLoadEvent.class, arc.struct.Seq::new);
            clientSeq.insert(0, (arc.func.Cons<ClientLoadEvent>)e -> engine.adoptStartupModListeners());

            Events.on(ClientLoadEvent.class, e -> {
                engine.markClientLoaded();
                Core.app.post(() -> {
                    // Adopt any listeners registered INSIDE ClientLoadEvent (e.g. Informatis WaveWindow -> WorldLoadEvent)
                    // so CrashGuard isolates late incompatible-API crashes instead of crashing to desktop.
                    engine.adoptStartupModListeners();
                    installUi();
                });
            });
            if(Vars.ui.menufrag != null){
                Core.app.post(this::installUi);
            }
        }
    }

    private boolean uiInstalled;

    private void installUi(){
        if(uiInstalled || Vars.ui == null) return;
        uiInstalled = true;

        dialog = new HotwireDialog(engine);
        toast = new HotwireHudToast();
        engine.setOnNotification(res -> {
            if(toast != null) toast.show(res);
            if(dialog != null && dialog.isShown()) dialog.refreshFromNotification();
        });

        // 1. Main Menu button
        if(Vars.ui.menufrag != null){
            Vars.ui.menufrag.addButton("Live Mods", Icon.refresh, () -> dialog.show());
        }

        // 2. Standard Mods Dialog shortcut
        if(Vars.ui.mods != null && Vars.ui.mods.buttons != null){
            Vars.ui.mods.buttons.button("Live Mods", Icon.refresh, () -> {
                Vars.ui.mods.hide();
                dialog.show();
            }).size(180f, 64f);
        }

        // 3. Settings category
        if(Vars.ui.settings != null){
            Vars.ui.settings.addCategory("Live Mod Manager", Icon.refresh, t -> {
                t.checkPref(HotkeyConfig.KEY_ENABLED, true);
                t.checkPref("hotwire-toasts", true);
                t.pref(new mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable.Setting("hotwire-hotkey-bind"){
                    @Override
                    public void add(mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable table){
                        table.table(row -> {
                            row.left();
                            row.add("Hotkey: ").padRight(8f);
                            arc.scene.ui.TextButton[] btnRef = new arc.scene.ui.TextButton[1];
                            arc.scene.ui.TextButton bindBtn = row.button(HotkeyConfig.formatBinding(), () -> {
                                if(HotkeyConfig.isCapturing()){
                                    HotkeyConfig.setCapturing(false);
                                    btnRef[0].setText(HotkeyConfig.formatBinding());
                                    return;
                                }
                                HotkeyConfig.setCapturing(true);
                                btnRef[0].setText("Press key... (Esc cancel)");
                            }).minWidth(200f).height(44f).padRight(6f).get();
                            btnRef[0] = bindBtn;

                            row.button("Reset", () -> {
                                HotkeyConfig.setCapturing(false);
                                HotkeyConfig.reset();
                                bindBtn.setText(HotkeyConfig.formatBinding());
                            }).minWidth(88f).height(44f);

                            bindBtn.update(() -> {
                                if(!HotkeyConfig.isCapturing() || Core.input == null) return;
                                if(Core.input.keyTap(KeyCode.escape)){
                                    HotkeyConfig.setCapturing(false);
                                    bindBtn.setText(HotkeyConfig.formatBinding());
                                    return;
                                }
                                for(KeyCode k : KeyCode.values()){
                                    if(k == KeyCode.unknown || k == KeyCode.anyKey || k == KeyCode.unset || k == KeyCode.escape) continue;
                                    if(HotkeyConfig.isModifier(k)) continue;
                                    // Skip mouse buttons
                                    if(k == KeyCode.mouseLeft || k == KeyCode.mouseRight || k == KeyCode.mouseMiddle
                                        || k == KeyCode.mouseBack || k == KeyCode.mouseForward) continue;
                                    if(Core.input.keyTap(k)){
                                        HotkeyConfig.save(k, Core.input.shift(), Core.input.ctrl(), Core.input.alt());
                                        HotkeyConfig.setCapturing(false);
                                        bindBtn.setText(HotkeyConfig.formatBinding());
                                        break;
                                    }
                                }
                            });
                        }).pad(6f).row();
                    }
                });
                t.pref(new mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable.Setting("hotwire-open"){
                    @Override
                    public void add(mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable table){
                        table.button(HotwireI18n.tr("hotwire.btn.open_manager", "Open Live Mod Manager"), Icon.refresh, () -> {
                            Vars.ui.settings.hide();
                            dialog.show();
                        }).minWidth(300f).height(54f).pad(8f).row();
                    }
                });
            });
        }

        // 4. Global rebindable hotkey (default: Shift + \)
        Events.run(Trigger.update, () -> {
            if(Core.scene != null && Core.scene.getKeyboardFocus() instanceof TextField) return;
            if(HotkeyConfig.isTriggered()){
                if(dialog.isShown()){
                    dialog.hide();
                }else{
                    dialog.show();
                }
            }
        });

        Log.info("[HotWire] UI hooks registered (Main Menu + Mods Dialog + Settings + Rebindable Hotkey + HUD Toast).");
    }
}
