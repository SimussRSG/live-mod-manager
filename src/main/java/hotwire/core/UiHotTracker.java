package hotwire.core;

import arc.*;
import arc.scene.*;
import arc.scene.event.EventListener;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.mod.Mods.*;
import mindustry.ui.dialogs.SettingsMenuDialog.*;
import mindustry.ui.fragments.MenuFragment.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Deep recursive UI tracker supporting BOTH Java mods and Rhino JS mods (like Time Control
 * and Extended UI+):
 * <ul>
 *   <li>Captures full recursive {@link Element} snapshots across {@code Core.scene.root},
 *       {@code Vars.ui.hudGroup}, {@code Vars.ui.paused}, {@code menufrag.customButtons},
 *       and {@code settings.getCategories()} — catching deeply nested widgets added inside
 *       vanilla containers like {@code "waves"} or {@code "coreinfo"}.</li>
 *   <li>Cleans parent {@link Table} {@link Cell}s on removal so no blank layout slots remain.</li>
 *   <li>Performs a deep ownership sweep on unload via {@link ModOwnershipResolver} (checking
 *       ClassLoader, {@code Element.visibility}, {@code Element.update}, and {@code EventListener}s)
 *       so even startup-loaded JS HUD widgets are cleanly removed.</li>
 * </ul>
 */
public final class UiHotTracker{

    // Vanilla named HUD/Menu root containers & labels that must NEVER be deleted themselves
    // (only their mod-added children and mod-attached hooks/update lambdas are removed)
    private static final ObjectSet<String> PROTECTED_VANILLA_NAMES = ObjectSet.with(
        "waves", "coreinfo", "overlaymarker", "minimap/position", "minimap", "position", "status",
        "statustable", "inputTable", "boss", "buttons", "hudfrag", "chatfrag", "consolefrag",
        "placement", "schematics", "inventory", "editor", "menu", "loading", "fps/ping"
    );

    public static final class UiSnapshot{
        final Set<MenuButton> menuButtons = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<SettingsCategory> settingsCategories = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Element> allSceneActors = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Element> hudActors = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<Element> pausedActors = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static boolean isHotwireUi(Element el){
        return el != null && el.getClass().getName().startsWith("hotwire.");
    }

    private static boolean isProtectedVanillaContainer(Element el){
        if(el == null) return false;
        if(Vars.ui != null && (el == Vars.ui.hudGroup || el == Vars.ui.paused)) return true;
        if(Core.scene != null && el == Core.scene.root) return true;
        String name = el.name;
        return name != null && PROTECTED_VANILLA_NAMES.contains(name);
    }

    private static void collectDescendants(Group root, Set<Element> out){
        if(root == null) return;
        SnapshotSeq<Element> kids = root.getChildren();
        Element[] snap = kids.begin();
        int len = kids.size;
        for(int i = 0; i < len; i++){
            Element el = snap[i];
            if(el == null) continue;
            if(out.add(el) && el instanceof Group g){
                collectDescendants(g, out);
            }
        }
        kids.end();
    }

    public UiSnapshot captureSnapshot(){
        UiSnapshot snap = new UiSnapshot();
        if(Vars.ui != null){
            if(Vars.ui.menufrag != null){
                Seq<MenuButton> btns = ModsReflect.getMenuCustomButtons(Vars.ui.menufrag);
                for(int i = 0; i < btns.size; i++) snap.menuButtons.add(btns.get(i));
            }
            if(Vars.ui.settings != null){
                Seq<SettingsCategory> cats = Vars.ui.settings.getCategories();
                for(int i = 0; i < cats.size; i++) snap.settingsCategories.add(cats.get(i));
            }
            if(Vars.ui.hudGroup != null){
                collectDescendants(Vars.ui.hudGroup, snap.hudActors);
            }
            if(Vars.ui.paused != null){
                collectDescendants(Vars.ui.paused, snap.pausedActors);
            }
        }
        if(Core.scene != null && Core.scene.root != null){
            collectDescendants(Core.scene.root, snap.allSceneActors);
        }
        return snap;
    }

    /**
     * Records only the top-most newly added {@link Element}s (if a new parent Table was added,
     * we record that parent instead of all its inner children; if a nested Table was added inside
     * an existing vanilla container like {@code "waves"}, we record that exact nested Table).
     */
    private static int recordTopMostNew(Group root, Set<Element> before, Seq<Element> dest){
        if(root == null) return 0;
        Set<Element> current = Collections.newSetFromMap(new IdentityHashMap<>());
        collectDescendants(root, current);

        int added = 0;
        for(Element el : current){
            if(before.contains(el) || isHotwireUi(el) || isProtectedVanillaContainer(el)) continue;
            // If parent is ALSO newly added (not in `before`), let the parent represent the subtree
            if(Core.scene != null){
            Element kf = Core.scene.getKeyboardFocus();
            if(kf != null && isSameOrDescendant(kf, el)){
                Core.scene.setKeyboardFocus(null);
            }
            Element sf = Core.scene.getScrollFocus();
            if(sf != null && isSameOrDescendant(sf, el)){
                Core.scene.setScrollFocus(null);
            }
        }
        Group parent = el.parent;
            if(parent != null && parent != root && !before.contains(parent) && current.contains(parent)){
                continue;
            }
            if(!dest.contains(el, true)){
                dest.add(el);
                added++;
            }
        }
        return added;
    }

    public int commitDiff(RegistrationJournal.ModRecord rec, UiSnapshot before){
        if(rec == null || before == null) return 0;
        int added = 0;
        boolean settingsAdded = false;

        if(Vars.ui != null){
            if(Vars.ui.menufrag != null){
                Seq<MenuButton> btns = ModsReflect.getMenuCustomButtons(Vars.ui.menufrag);
                for(int i = 0; i < btns.size; i++){
                    MenuButton b = btns.get(i);
                    if(!before.menuButtons.contains(b) && !rec.menuButtons.contains(b, true)){
                        rec.menuButtons.add(b);
                        added++;
                    }
                }
            }
            if(Vars.ui.settings != null){
                Seq<SettingsCategory> cats = Vars.ui.settings.getCategories();
                for(int i = 0; i < cats.size; i++){
                    SettingsCategory c = cats.get(i);
                    if(!before.settingsCategories.contains(c) && !rec.settingsCategories.contains(c, true)){
                        rec.settingsCategories.add(c);
                        added++;
                        settingsAdded = true;
                    }
                }
            }
            if(Vars.ui.hudGroup != null){
                added += recordTopMostNew(Vars.ui.hudGroup, before.hudActors, rec.hudActors);
            }
            if(Vars.ui.paused != null){
                added += recordTopMostNew(Vars.ui.paused, before.pausedActors, rec.pausedActors);
            }
        }
        if(Core.scene != null && Core.scene.root != null){
            added += recordTopMostNew(Core.scene.root, before.allSceneActors, rec.sceneActors);
        }

        if(settingsAdded && Vars.ui != null && Vars.ui.settings != null){
            ModsReflect.rebuildSettingsMenu(Vars.ui.settings);
        }
        return added;
    }

    /**
     * Removes {@code el} from its parent AND cleans its {@link Cell} if its parent is a {@link Table},
     * preventing ghost empty cells inside vanilla tables like {@code waves} or {@code coreinfo}.
     */
    @SuppressWarnings("rawtypes")
    public static boolean removeElementCleanly(Element el){
        if(el == null || isHotwireUi(el) || isProtectedVanillaContainer(el)) return false;
        // If an open mod-owned Dialog (e.g. Helium's HeModsDialog) is still shown, close it cleanly first
        // so Arc restores keyboard/scroll focus and stops dispatching clicks into the unloaded mod.
        if(el instanceof Dialog d && d.isShown()){
            try{
                d.clearActions();
                d.hide(null);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed hiding dialog '@': @", d.getClass().getSimpleName(), t.getMessage());
            }
        }
        if(Core.scene != null){
            Element kf = Core.scene.getKeyboardFocus();
            if(kf != null && isSameOrDescendant(kf, el)){
                Core.scene.setKeyboardFocus(null);
            }
            Element sf = Core.scene.getScrollFocus();
            if(sf != null && isSameOrDescendant(sf, el)){
                Core.scene.setScrollFocus(null);
            }
        }
        Group parent = el.parent;
        boolean cellRemoved = false;
        if(parent instanceof Table table){
            Seq<Cell> cells = table.getCells();
            for(int i = cells.size - 1; i >= 0; i--){
                Cell c = cells.get(i);
                if(c != null && c.get() == el){
                    cells.remove(i);
                    cellRemoved = true;
                }
            }
        }
        boolean removed = el.remove();
        if((removed || cellRemoved) && parent instanceof Table table){
            table.invalidateHierarchy();
        }
        return removed || cellRemoved;
    }

    public int unwindUi(LoadedMod mod, RegistrationJournal.ModRecord rec){
        String modName = mod != null ? mod.name : (rec != null ? rec.modName : null);
        ClassLoader modLoader = mod != null ? mod.loader : null;
        return unwindUi(modName, modLoader, rec);
    }

    public int unwindUi(RegistrationJournal.ModRecord rec, ClassLoader modLoader){
        return unwindUi(rec != null ? rec.modName : null, modLoader, rec);
    }

    public int unwindUi(String modName, ClassLoader modLoader, RegistrationJournal.ModRecord rec){
        int removed = 0;
        boolean menuChanged = false;
        boolean settingsChanged = false;

        if(rec != null){
            if(Vars.ui != null && Vars.ui.menufrag != null && !rec.menuButtons.isEmpty()){
                Seq<MenuButton> btns = ModsReflect.getMenuCustomButtons(Vars.ui.menufrag);
                for(int i = 0; i < rec.menuButtons.size; i++){
                    if(btns.remove(rec.menuButtons.get(i), true)){
                        removed++;
                        menuChanged = true;
                    }
                }
                rec.menuButtons.clear();
            }

            if(Vars.ui != null && Vars.ui.settings != null && !rec.settingsCategories.isEmpty()){
                Seq<SettingsCategory> cats = Vars.ui.settings.getCategories();
                for(int i = 0; i < rec.settingsCategories.size; i++){
                    if(cats.remove(rec.settingsCategories.get(i), true)){
                        removed++;
                        settingsChanged = true;
                    }
                }
                rec.settingsCategories.clear();
            }

            for(int i = 0; i < rec.hudActors.size; i++){
                if(removeElementCleanly(rec.hudActors.get(i))) removed++;
            }
            rec.hudActors.clear();

            for(int i = 0; i < rec.sceneActors.size; i++){
                if(removeElementCleanly(rec.sceneActors.get(i))) removed++;
            }
            rec.sceneActors.clear();

            for(int i = 0; i < rec.pausedActors.size; i++){
                if(removeElementCleanly(rec.pausedActors.get(i))) removed++;
            }
            rec.pausedActors.clear();
        }

        // Deep ownership sweep for BOTH Java mods (ClassLoader) AND Rhino JS mods (modName -> rhino.gen.<mod>_*)
        if(modName != null || modLoader != null){
            if(Vars.ui != null && Vars.ui.menufrag != null){
                Seq<MenuButton> btns = ModsReflect.getMenuCustomButtons(Vars.ui.menufrag);
                for(int i = btns.size - 1; i >= 0; i--){
                    MenuButton b = btns.get(i);
                    if(b != null && isMenuButtonOwned(b, modName, modLoader)){
                        btns.remove(i);
                        removed++;
                        menuChanged = true;
                    }
                }
                // Also sweep desktopButtons (and their submenus) for mods like claj that mutate desktopButtons directly
                Seq<MenuButton> desktopBtns = ModsReflect.getMenuDesktopButtons(Vars.ui.menufrag);
                if(desktopBtns != null){
                    for(int i = desktopBtns.size - 1; i >= 0; i--){
                        MenuButton b = desktopBtns.get(i);
                        if(b == null) continue;
                        if(isMenuButtonOwned(b, modName, modLoader)){
                            desktopBtns.remove(i);
                            removed++;
                            menuChanged = true;
                        }else if(b.submenu != null){
                            for(int j = b.submenu.size - 1; j >= 0; j--){
                                MenuButton sub = b.submenu.get(j);
                                if(sub != null && isMenuButtonOwned(sub, modName, modLoader)){
                                    b.submenu.remove(j);
                                    removed++;
                                    menuChanged = true;
                                }
                            }
                        }
                    }
                }
            }
            if(Vars.ui != null && Vars.ui.settings != null){
                Seq<SettingsCategory> cats = Vars.ui.settings.getCategories();
                for(int i = cats.size - 1; i >= 0; i--){
                    SettingsCategory c = cats.get(i);
                    if(c != null && (ModOwnershipResolver.belongsToMod(c.builder, modName, modLoader)
                        || ModOwnershipResolver.belongsToMod(c.table, modName, modLoader))){
                        cats.remove(i);
                        removed++;
                        settingsChanged = true;
                    }
                }
            }
            Set<Group> sweptRoots = Collections.newSetFromMap(new IdentityHashMap<>());
            if(Vars.ui != null && Vars.ui.hudGroup != null && sweptRoots.add(Vars.ui.hudGroup)){
                removed += unwindElementHooks(Vars.ui.hudGroup, modName, modLoader);
                removed += sweepGroupRecursive(Vars.ui.hudGroup, modName, modLoader);
            }
            if(Core.scene != null && Core.scene.root != null && sweptRoots.add(Core.scene.root)){
                removed += unwindElementHooks(Core.scene.root, modName, modLoader);
                removed += sweepGroupRecursive(Core.scene.root, modName, modLoader);
            }
            if(Vars.ui != null && Vars.ui.paused != null && sweptRoots.add(Vars.ui.paused)){
                removed += unwindElementHooks(Vars.ui.paused, modName, modLoader);
                removed += sweepGroupRecursive(Vars.ui.paused, modName, modLoader);
            }
            // Sweep ALL vanilla Vars.ui dialogs/groups (even when hidden and detached from Core.scene.root!)
            // Fixes Helium AttachableDialog (HeModsDialog -> Vars.ui.mods.shown, HeDatabaseDialog -> Vars.ui.database.shown)
            // and settings.shown hooks remaining alive after mod unload.
            if(Vars.ui != null){
                removed += sweepVanillaUiFields(Vars.ui, sweptRoots, modName, modLoader);
            }
        }

        if(settingsChanged && Vars.ui != null && Vars.ui.settings != null){
            ModsReflect.rebuildSettingsMenu(Vars.ui.settings);
        }
        if(menuChanged && Core.app != null && !Vars.headless){
            Core.app.post(() -> Events.fire(new ResizeEvent()));
        }

        return removed;
    }

    private static int sweepVanillaUiFields(UI ui, Set<Group> sweptRoots, String modName, ClassLoader modLoader){
        int removed = 0;
        for(Field f : UI.class.getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers())) continue;
            if(!Element.class.isAssignableFrom(f.getType())) continue;
            try{
                f.setAccessible(true);
                Object val = f.get(ui);
                if(!(val instanceof Element el) || isHotwireUi(el)) continue;
                if(el instanceof Group g){
                    if(!sweptRoots.add(g)) continue;
                    removed += unwindElementHooks(g, modName, modLoader);
                    removed += sweepGroupRecursive(g, modName, modLoader);
                }else{
                    removed += unwindElementHooks(el, modName, modLoader);
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed sweeping UI field '@': @", f.getName(), t.getMessage());
            }
        }
        return removed;
    }

    /**
     * Strips mod-owned listeners (e.g. {@code Dialog.shown}, {@code Dialog.hidden}, {@code Dialog.resized},
     * {@code clicked}, {@code changed}), capture listeners, actions, {@code visibility}, and {@code update}
     * callbacks attached directly to a vanilla or kept {@link Element}.
     */
    private static int unwindElementHooks(Element el, String modName, ClassLoader modLoader){
        if(el == null || isHotwireUi(el)) return 0;
        int removed = 0;

        Seq<EventListener> listeners = el.getListeners();
        if(listeners != null && !listeners.isEmpty()){
            Seq<EventListener> toRemove = null;
            for(int i = 0; i < listeners.size; i++){
                EventListener l = listeners.get(i);
                if(l != null && ModOwnershipResolver.belongsToMod(l, modName, modLoader)){
                    if(toRemove == null) toRemove = new Seq<>();
                    toRemove.add(l);
                }
            }
            if(toRemove != null){
                for(int i = 0; i < toRemove.size; i++){
                    if(el.removeListener(toRemove.get(i))) removed++;
                }
            }
        }

        Seq<EventListener> capture = el.getCaptureListeners();
        if(capture != null && !capture.isEmpty()){
            Seq<EventListener> toRemove = null;
            for(int i = 0; i < capture.size; i++){
                EventListener l = capture.get(i);
                if(l != null && ModOwnershipResolver.belongsToMod(l, modName, modLoader)){
                    if(toRemove == null) toRemove = new Seq<>();
                    toRemove.add(l);
                }
            }
            if(toRemove != null){
                for(int i = 0; i < toRemove.size; i++){
                    if(el.removeCaptureListener(toRemove.get(i))) removed++;
                }
            }
        }

        Seq<Action> actions = el.getActions();
        if(actions != null && !actions.isEmpty()){
            Seq<Action> toRemove = null;
            for(int i = 0; i < actions.size; i++){
                Action a = actions.get(i);
                if(a != null && ModOwnershipResolver.belongsToMod(a, modName, modLoader)){
                    if(toRemove == null) toRemove = new Seq<>();
                    toRemove.add(a);
                }
            }
            if(toRemove != null){
                for(int i = 0; i < toRemove.size; i++){
                    el.removeAction(toRemove.get(i));
                    removed++;
                }
            }
        }

        if(el.visibility != null && ModOwnershipResolver.belongsToMod(el.visibility, modName, modLoader)){
            el.visibility = null;
            removed++;
        }

        Runnable upd = ModsReflect.getElementUpdate(el);
        if(upd != null && ModOwnershipResolver.belongsToMod(upd, modName, modLoader)){
            ModsReflect.clearElementUpdate(el);
            removed++;
        }

        return removed;
    }

    private static int sweepGroupRecursive(Group group, String modName, ClassLoader modLoader){
        if(group == null) return 0;
        SnapshotSeq<Element> children = group.getChildren();
        Element[] snap = children.begin();
        int len = children.size;
        Seq<Element> toRemove = new Seq<>();
        Seq<Element> kept = new Seq<>();
        for(int i = 0; i < len; i++){
            Element el = snap[i];
            if(el == null || isHotwireUi(el)) continue;
            if(!isProtectedVanillaContainer(el) && isOwnedByMod(el, modName, modLoader)){
                toRemove.add(el);
            }else{
                kept.add(el);
            }
        }
        children.end();

        int removed = 0;
        for(int i = 0; i < toRemove.size; i++){
            if(removeElementCleanly(toRemove.get(i))) removed++;
        }
        for(int i = 0; i < kept.size; i++){
            Element el = kept.get(i);
            removed += unwindElementHooks(el, modName, modLoader);
            if(el instanceof Group g){
                removed += sweepGroupRecursive(g, modName, modLoader);
            }
        }
        return removed;
    }

    /**
     * Checks ownership of {@code b} itself ONLY — NEVER recurses into {@code b.submenu},
     * so vanilla parent menus (like {@code @play}) are never deleted when a mod appends a child submenu item.
     */
    private static boolean isMenuButtonOwned(MenuButton b, String modName, ClassLoader modLoader){
        if(b == null) return false;
        if(ModOwnershipResolver.belongsToMod(b, modName, modLoader)) return true;
        return b.runnable != null && ModOwnershipResolver.belongsToMod(b.runnable, modName, modLoader);
    }

    private static boolean isSameOrDescendant(Element candidate, Element ancestor){
        for(Element cur = candidate; cur != null; cur = cur.parent){
            if(cur == ancestor) return true;
        }
        return false;
    }

    private static boolean isOwnedByMod(Element el, String modName, ClassLoader modLoader){
        if(ModOwnershipResolver.belongsToMod(el, modName, modLoader)) return true;
        if(el.visibility != null && ModOwnershipResolver.belongsToMod(el.visibility, modName, modLoader)) return true;
        Runnable upd = ModsReflect.getElementUpdate(el);
        if(upd != null && ModOwnershipResolver.belongsToMod(upd, modName, modLoader)) return true;

        Seq<EventListener> listeners = el.getListeners();
        for(int i = 0; i < listeners.size; i++){
            EventListener l = listeners.get(i);
            if(l != null && ModOwnershipResolver.belongsToMod(l, modName, modLoader)) return true;
        }
        Seq<EventListener> capture = el.getCaptureListeners();
        for(int i = 0; i < capture.size; i++){
            EventListener l = capture.get(i);
            if(l != null && ModOwnershipResolver.belongsToMod(l, modName, modLoader)) return true;
        }
        return false;
    }
}
