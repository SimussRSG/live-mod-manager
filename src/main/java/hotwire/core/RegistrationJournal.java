package hotwire.core;

import arc.files.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.TextureAtlas.*;
import arc.scene.*;
import arc.struct.*;
import arc.util.I18NBundle;
import arc.util.Timer;
import mindustry.*;
import mindustry.content.*;
import mindustry.content.TechTree.*;
import mindustry.ctype.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.ui.dialogs.SettingsMenuDialog.*;
import mindustry.ui.fragments.MenuFragment.*;
import rhino.*;
import rhino.module.*;

import java.util.*;

/**
 * Comprehensive per-mod runtime journal tracking Events, Timers, NetClient packet handlers,
 * Rhino JS globals/modules, Content, TechNodes, Atlas sprites/textures, I18NBundle keys,
 * FileTree files, and Scene/Menu/Settings/Paused UI elements.
 */
public final class RegistrationJournal{

    public static final class EventEntry{
        public final Object eventKey;
        public final Cons<?> rawListener;
        public final Cons<?> registeredListener;

        public EventEntry(Object eventKey, Cons<?> rawListener, Cons<?> registeredListener){
            this.eventKey = eventKey;
            this.rawListener = rawListener;
            this.registeredListener = registeredListener;
        }
    }

    public static final class PacketHandlerEntry{
        public final String packetType;
        public final Cons<?> handler;
        public final boolean binary;

        public PacketHandlerEntry(String packetType, Cons<?> handler, boolean binary){
            this.packetType = packetType;
            this.handler = handler;
            this.binary = binary;
        }
    }

    public static final class SpriteEntry{
        public final String regionName;
        public final AtlasRegion addedRegion;
        public final AtlasRegion previousRegion;

        public SpriteEntry(String regionName, AtlasRegion addedRegion, AtlasRegion previousRegion){
            this.regionName = regionName;
            this.addedRegion = addedRegion;
            this.previousRegion = previousRegion;
        }
    }

    public static final class BundleEntry{
        public final I18NBundle bundle;
        public final String key;
        public final String previousValue;

        public BundleEntry(I18NBundle bundle, String key, String previousValue){
            this.bundle = bundle;
            this.key = key;
            this.previousValue = previousValue;
        }
    }

    public static final class TreeFileEntry{
        public final String path;
        public final Fi addedFile;
        public final Fi previousFile;

        public TreeFileEntry(String path, Fi addedFile, Fi previousFile){
            this.path = path;
            this.addedFile = addedFile;
            this.previousFile = previousFile;
        }
    }

    public static final class ModRecord{
        public final String modName;
        public final Seq<EventEntry> events = new Seq<>();
        public final Seq<Timer.Task> timers = new Seq<>();
        public final Seq<PacketHandlerEntry> packetHandlers = new Seq<>();
        public final Seq<Object> jsScopeKeys = new Seq<>();
        public final Seq<Object> jsGlobalKeys = new Seq<>();
        public final Seq<String> jsModuleIds = new Seq<>();
        public final Seq<Content> contents = new Seq<>();
        public final Seq<TechNode> techNodes = new Seq<>();
        public final Seq<SpriteEntry> sprites = new Seq<>();
        public final Seq<Texture> ownedTextures = new Seq<>();
        public final Seq<BundleEntry> bundles = new Seq<>();
        public final Seq<TreeFileEntry> treeFiles = new Seq<>();
        public final Seq<MenuButton> menuButtons = new Seq<>();
        public final Seq<SettingsCategory> settingsCategories = new Seq<>();
        public final Seq<Element> hudActors = new Seq<>();
        public final Seq<Element> sceneActors = new Seq<>();
        public final Seq<Element> pausedActors = new Seq<>();
        public final Seq<String> faultHistory = new Seq<>();
        public boolean hotLoadedInSession;

        public ModRecord(String modName){
            this.modName = modName;
        }

        public int totalUiCount(){
            return menuButtons.size + settingsCategories.size + hudActors.size + sceneActors.size + pausedActors.size;
        }

        public void clear(){
            events.clear();
            timers.clear();
            packetHandlers.clear();
            jsScopeKeys.clear();
            jsGlobalKeys.clear();
            jsModuleIds.clear();
            contents.clear();
            techNodes.clear();
            sprites.clear();
            ownedTextures.clear();
            bundles.clear();
            treeFiles.clear();
            menuButtons.clear();
            settingsCategories.clear();
            hudActors.clear();
            sceneActors.clear();
            pausedActors.clear();
        }
    }

    public static final class Snapshot{
        final Map<Object, Set<Cons<?>>> eventListeners = new IdentityHashMap<>();
        final Set<Timer.Task> timerTasks = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<String, Set<Cons<?>>> packetHandlers = new HashMap<>();
        final Map<String, Set<Cons<?>>> binaryPacketHandlers = new HashMap<>();
        final Set<Content> contents = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<TechNode> techNodes = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    public static final class JsSnapshot{
        final Set<Object> scopeIds = new HashSet<>();
        final Set<Object> globalIds = new HashSet<>();
        final Set<String> exportedModules = new HashSet<>();
        final Set<String> cachedModules = new HashSet<>();
    }

    private final ObjectMap<String, ModRecord> records = new ObjectMap<>();

    public ModRecord getOrCreate(String modName){
        ModRecord rec = records.get(modName);
        if(rec == null){
            rec = new ModRecord(modName);
            records.put(modName, rec);
        }
        return rec;
    }

    public ModRecord get(String modName){
        return records.get(modName);
    }

    public void removeRecord(String modName){
        records.remove(modName);
    }

    public Snapshot captureSnapshot(){
        Snapshot snap = new Snapshot();

        ObjectMap<Object, Seq<Cons<?>>> evMap = ModsReflect.getEventsMap();
        for(var entry : evMap.entries()){
            Set<Cons<?>> set = Collections.newSetFromMap(new IdentityHashMap<>());
            Seq<Cons<?>> seq = entry.value;
            if(seq != null){
                for(int i = 0; i < seq.size; i++){
                    set.add(seq.get(i));
                }
            }
            snap.eventListeners.put(entry.key, set);
        }

        Seq<Timer.Task> tasks = ModsReflect.getTimerTasks();
        synchronized(Timer.instance()){
            for(int i = 0; i < tasks.size; i++){
                snap.timerTasks.add(tasks.get(i));
            }
        }

        if(Vars.netClient != null){
            snapshotPacketHandlers(ModsReflect.getCustomPacketHandlers(Vars.netClient), snap.packetHandlers);
            snapshotPacketHandlers(ModsReflect.getCustomBinaryPacketHandlers(Vars.netClient), snap.binaryPacketHandlers);
        }

        if(Vars.content != null){
            Seq<Content>[] contentMap = Vars.content.getContentMap();
            if(contentMap != null){
                for(Seq<Content> seq : contentMap){
                    if(seq == null) continue;
                    for(int i = 0; i < seq.size; i++){
                        snap.contents.add(seq.get(i));
                    }
                }
            }
        }

        if(TechTree.all != null){
            for(int i = 0; i < TechTree.all.size; i++){
                snap.techNodes.add(TechTree.all.get(i));
            }
        }

        return snap;
    }

    /**
     * Diffs runtime state against {@code before}, wraps newly added event listeners in {@code crashGuard},
     * records everything in {@code modName}'s journal, and returns the newly added {@link EventEntry} list.
     */
    public Seq<EventEntry> commitDiff(String modName, Snapshot before, CrashGuard crashGuard){
        ModRecord rec = getOrCreate(modName);
        Seq<EventEntry> newlyAddedEvents = new Seq<>();

        ObjectMap<Object, Seq<Cons<?>>> evMap = ModsReflect.getEventsMap();
        for(var entry : evMap.entries()){
            Object key = entry.key;
            Seq<Cons<?>> seq = entry.value;
            if(seq == null) continue;
            Set<Cons<?>> prev = before.eventListeners.get(key);
            for(int i = 0; i < seq.size; i++){
                Cons<?> listener = seq.get(i);
                if(prev == null || !prev.contains(listener)){
                    Cons<?> effective = listener;
                    if(crashGuard != null){
                        effective = crashGuard.wrapEventListener(modName, key, listener);
                        seq.set(i, effective);
                    }
                    EventEntry ee = new EventEntry(key, listener, effective);
                    rec.events.add(ee);
                    newlyAddedEvents.add(ee);
                }
            }
        }

        Seq<Timer.Task> tasks = ModsReflect.getTimerTasks();
        synchronized(Timer.instance()){
            for(int i = 0; i < tasks.size; i++){
                Timer.Task task = tasks.get(i);
                if(!before.timerTasks.contains(task)){
                    if(crashGuard != null){
                        crashGuard.guardTimerTask(modName, task);
                    }
                    rec.timers.add(task);
                }
            }
        }

        if(Vars.netClient != null){
            commitPacketHandlerDiff(ModsReflect.getCustomPacketHandlers(Vars.netClient), before.packetHandlers, rec, false);
            commitPacketHandlerDiff(ModsReflect.getCustomBinaryPacketHandlers(Vars.netClient), before.binaryPacketHandlers, rec, true);
        }

        if(Vars.content != null){
            Seq<Content>[] contentMap = Vars.content.getContentMap();
            if(contentMap != null){
                for(Seq<Content> seq : contentMap){
                    if(seq == null) continue;
                    for(int i = 0; i < seq.size; i++){
                        Content c = seq.get(i);
                        if(!before.contents.contains(c) && !rec.contents.contains(c, true)){
                            rec.contents.add(c);
                        }
                    }
                }
            }
        }

        if(TechTree.all != null){
            for(int i = 0; i < TechTree.all.size; i++){
                TechNode node = TechTree.all.get(i);
                if(!before.techNodes.contains(node) && !rec.techNodes.contains(node, true)){
                    rec.techNodes.add(node);
                }
            }
        }

        return newlyAddedEvents;
    }

    /**
     * Adopts startup-registered {@code Events} listeners and {@code Timer} tasks belonging to
     * Java or Rhino JS mods (called during {@code HotwireMod.init()} BEFORE {@code ClientLoadEvent}
     * fires), recording them in their owning mod's journal and wrapping event listeners with
     * {@link CrashGuard} + deep UI tracking for {@code ClientLoadEvent}/{@code WorldLoadEvent}.
     */
    public int adoptStartupListeners(Seq<LoadedMod> mods, CrashGuard crashGuard){
        if(mods == null || mods.isEmpty()) return 0;
        int adopted = 0;

        ObjectMap<Object, Seq<Cons<?>>> evMap = ModsReflect.getEventsMap();
        for(var entry : evMap.entries()){
            Object key = entry.key;
            Seq<Cons<?>> seq = entry.value;
            if(seq == null) continue;
            for(int i = 0; i < seq.size; i++){
                Cons<?> listener = seq.get(i);
                if(listener == null) continue;
                if(listener.getClass().getName().startsWith("hotwire.core.CrashGuard")) continue;

                LoadedMod owner = ModOwnershipResolver.resolveOwner(listener, mods);
                if(owner == null) continue;

                ModRecord rec = getOrCreate(owner.name);
                Cons<?> effective = crashGuard != null
                    ? crashGuard.wrapEventListener(owner.name, key, listener)
                    : listener;
                if(effective != listener){
                    seq.set(i, effective);
                }
                rec.events.add(new EventEntry(key, listener, effective));
                adopted++;
            }
        }

        Seq<Timer.Task> tasks = ModsReflect.getTimerTasks();
        synchronized(Timer.instance()){
            for(int i = 0; i < tasks.size; i++){
                Timer.Task task = tasks.get(i);
                if(task == null) continue;
                LoadedMod owner = ModOwnershipResolver.resolveOwner(task, mods);
                if(owner == null) continue;
                ModRecord rec = getOrCreate(owner.name);
                if(!rec.timers.contains(task, true)){
                    if(crashGuard != null){
                        crashGuard.guardTimerTask(owner.name, task);
                    }
                    rec.timers.add(task);
                    adopted++;
                }
            }
        }

        return adopted;
    }

    public int[] unwindEventsAndTimers(String modName, ClassLoader modLoader){
        int removedEvents = 0;
        int cancelledTimers = 0;

        ModRecord rec = records.get(modName);
        ObjectMap<Object, Seq<Cons<?>>> evMap = ModsReflect.getEventsMap();

        // Collect all registered/raw listeners to remove per eventKey, then swap each affected
        // Seq with a brand new copy-on-write Seq<Cons<?>>(Cons.class). Never mutate an Events
        // Seq in place because arc.Events.fire() caches size & items[] and throws NPE if items[i]
        // becomes null mid-iteration (e.g. Trigger.update calling hotDisable or CrashGuard rollback).
        Map<Object, Set<Cons<?>>> toRemoveByKey = new IdentityHashMap<>();

        if(rec != null){
            for(int i = 0; i < rec.events.size; i++){
                EventEntry ee = rec.events.get(i);
                Set<Cons<?>> set = toRemoveByKey.computeIfAbsent(ee.eventKey, k -> Collections.newSetFromMap(new IdentityHashMap<>()));
                if(ee.registeredListener != null) set.add(ee.registeredListener);
                if(ee.rawListener != null) set.add(ee.rawListener);
            }
            rec.events.clear();

            for(int i = 0; i < rec.timers.size; i++){
                Timer.Task task = rec.timers.get(i);
                try{
                    task.cancel();
                    cancelledTimers++;
                }catch(Throwable ignored){
                }
            }
            rec.timers.clear();
        }

        if(evMap != null){
            Map<Object, Seq<Cons<?>>> replacements = null;
            for(var entry : evMap.entries()){
                Object key = entry.key;
                Seq<Cons<?>> seq = entry.value;
                if(seq == null || seq.size == 0) continue;

                Set<Cons<?>> explicitRemovals = toRemoveByKey.get(key);
                boolean checkOwnership = (modName != null || modLoader != null);
                if(explicitRemovals == null && !checkOwnership) continue;

                Seq<Cons<?>> kept = null;
                for(int i = 0; i < seq.size; i++){
                    Cons<?> listener = seq.get(i);
                    boolean remove = listener == null
                        || (explicitRemovals != null && explicitRemovals.contains(listener))
                        || (checkOwnership && ModOwnershipResolver.belongsToMod(listener, modName, modLoader));
                    if(remove){
                        if(kept == null){
                            kept = new Seq<>(true, Math.max(0, seq.size - 1), Cons.class);
                            for(int j = 0; j < i; j++){
                                Cons<?> prev = seq.get(j);
                                if(prev != null) kept.add(prev);
                            }
                        }
                        if(listener != null) removedEvents++;
                    }else if(kept != null){
                        kept.add(listener);
                    }
                }
                if(kept != null){
                    if(replacements == null) replacements = new IdentityHashMap<>();
                    replacements.put(key, kept);
                }
            }
            if(replacements != null){
                for(var rep : replacements.entrySet()){
                    evMap.put(rep.getKey(), rep.getValue());
                }
            }
        }

        if(modName != null || modLoader != null){
            Seq<Timer.Task> tasks = ModsReflect.getTimerTasks();
            Seq<Timer.Task> toCancel = new Seq<>();
            synchronized(Timer.instance()){
                for(int i = 0; i < tasks.size; i++){
                    Timer.Task task = tasks.get(i);
                    if(task != null && ModOwnershipResolver.belongsToMod(task, modName, modLoader)){
                        toCancel.add(task);
                    }
                }
            }
            for(int i = 0; i < toCancel.size; i++){
                try{
                    toCancel.get(i).cancel();
                    cancelledTimers++;
                }catch(Throwable ignored){
                }
            }
        }

        removedEvents += unwindPacketHandlers(rec, modLoader);

        return new int[]{removedEvents, cancelledTimers};
    }

    private static <T> void snapshotPacketHandlers(
        ObjectMap<String, Seq<Cons<T>>> map,
        Map<String, Set<Cons<?>>> out
    ){
        if(map == null) return;
        for(var entry : map.entries()){
            Set<Cons<?>> set = Collections.newSetFromMap(new IdentityHashMap<>());
            Seq<Cons<T>> seq = entry.value;
            if(seq != null){
                for(int i = 0; i < seq.size; i++){
                    set.add(seq.get(i));
                }
            }
            out.put(entry.key, set);
        }
    }

    private static <T> void commitPacketHandlerDiff(
        ObjectMap<String, Seq<Cons<T>>> map,
        Map<String, Set<Cons<?>>> before,
        ModRecord rec,
        boolean binary
    ){
        if(map == null) return;
        for(var entry : map.entries()){
            String key = entry.key;
            Seq<Cons<T>> seq = entry.value;
            if(seq == null) continue;
            Set<Cons<?>> prev = before.get(key);
            for(int i = 0; i < seq.size; i++){
                Cons<T> handler = seq.get(i);
                if(prev == null || !prev.contains(handler)){
                    rec.packetHandlers.add(new PacketHandlerEntry(key, handler, binary));
                }
            }
        }
    }

    private static int unwindPacketHandlers(ModRecord rec, ClassLoader modLoader){
        if(Vars.netClient == null) return 0;
        int removed = 0;

        ObjectMap<String, Seq<Cons<String>>> textMap = ModsReflect.getCustomPacketHandlers(Vars.netClient);
        ObjectMap<String, Seq<Cons<byte[]>>> binMap = ModsReflect.getCustomBinaryPacketHandlers(Vars.netClient);

        if(rec != null && !rec.packetHandlers.isEmpty()){
            for(int i = 0; i < rec.packetHandlers.size; i++){
                PacketHandlerEntry entry = rec.packetHandlers.get(i);
                if(!entry.binary && textMap != null){
                    Seq<Cons<String>> seq = textMap.get(entry.packetType);
                    if(seq != null && seq.remove((Cons<String>)entry.handler, true)){
                        removed++;
                        if(seq.isEmpty()) textMap.remove(entry.packetType);
                    }
                }else if(entry.binary && binMap != null){
                    Seq<Cons<byte[]>> seq = binMap.get(entry.packetType);
                    if(seq != null && seq.remove((Cons<byte[]>)entry.handler, true)){
                        removed++;
                        if(seq.isEmpty()) binMap.remove(entry.packetType);
                    }
                }
            }
            rec.packetHandlers.clear();
        }

        if(modLoader != null || (rec != null && rec.modName != null)){
            String ownerName = rec != null ? rec.modName : null;
            removed += sweepPacketMapByOwner(textMap, ownerName, modLoader);
            removed += sweepPacketMapByOwner(binMap, ownerName, modLoader);
        }
        return removed;
    }

    private static <T> int sweepPacketMapByOwner(ObjectMap<String, Seq<Cons<T>>> map, String modName, ClassLoader modLoader){
        if(map == null) return 0;
        int removed = 0;
        Seq<String> emptyKeys = new Seq<>();
        Map<String, Seq<Cons<T>>> replacements = null;
        for(var entry : map.entries()){
            Seq<Cons<T>> seq = entry.value;
            if(seq == null) continue;
            Seq<Cons<T>> kept = null;
            for(int i = 0; i < seq.size; i++){
                Cons<T> handler = seq.get(i);
                boolean owned = handler != null && ModOwnershipResolver.belongsToMod(handler, modName, modLoader);
                if(owned){
                    if(kept == null){
                        kept = new Seq<>(true, Math.max(0, seq.size - 1), Cons.class);
                        for(int j = 0; j < i; j++){
                            Cons<T> prev = seq.get(j);
                            if(prev != null) kept.add(prev);
                        }
                    }
                    removed++;
                }else if(kept != null && handler != null){
                    kept.add(handler);
                }
            }
            if(kept != null){
                if(kept.isEmpty()){
                    emptyKeys.add(entry.key);
                }else{
                    if(replacements == null) replacements = new HashMap<>();
                    replacements.put(entry.key, kept);
                }
            }
        }
        if(replacements != null){
            for(var rep : replacements.entrySet()){
                map.put(rep.getKey(), rep.getValue());
            }
        }
        for(int i = 0; i < emptyKeys.size; i++){
            map.remove(emptyKeys.get(i));
        }
        return removed;
    }

    public JsSnapshot captureJsSnapshot(Scripts scripts){
        JsSnapshot snap = new JsSnapshot();
        if(scripts == null || scripts.scope == null) return snap;

        collectScriptableIds(scripts.scope, snap.scopeIds);
        Scriptable globalScope = resolveDistinctGlobal(scripts.scope);
        if(globalScope != null){
            collectScriptableIds(globalScope, snap.globalIds);
        }

        Require req = ModsReflect.getRequire(scripts);
        if(req != null){
            Map<String, Scriptable> exported = ModsReflect.getRequireExportedModules(req);
            if(exported != null) snap.exportedModules.addAll(exported.keySet());
            Map<String, ?> cache = ModsReflect.getRequireModuleCache(req);
            if(cache != null) snap.cachedModules.addAll(cache.keySet());
        }
        return snap;
    }

    public void commitJsDiff(String modName, JsSnapshot before, Scripts scripts){
        if(before == null || scripts == null || scripts.scope == null) return;
        ModRecord rec = getOrCreate(modName);

        for(Object id : getScriptableIds(scripts.scope)){
            if(!before.scopeIds.contains(id) && !rec.jsScopeKeys.contains(id, false)){
                rec.jsScopeKeys.add(id);
            }
        }

        Scriptable globalScope = resolveDistinctGlobal(scripts.scope);
        if(globalScope != null){
            for(Object id : getScriptableIds(globalScope)){
                if(!before.globalIds.contains(id) && !rec.jsGlobalKeys.contains(id, false)){
                    rec.jsGlobalKeys.add(id);
                }
            }
        }

        Require req = ModsReflect.getRequire(scripts);
        if(req != null){
            Map<String, Scriptable> exported = ModsReflect.getRequireExportedModules(req);
            if(exported != null){
                for(String id : exported.keySet()){
                    if(!before.exportedModules.contains(id) && !rec.jsModuleIds.contains(id, false)){
                        rec.jsModuleIds.add(id);
                    }
                }
            }
            Map<String, ?> cache = ModsReflect.getRequireModuleCache(req);
            if(cache != null){
                for(String id : cache.keySet()){
                    if(!before.cachedModules.contains(id) && !rec.jsModuleIds.contains(id, false)){
                        rec.jsModuleIds.add(id);
                    }
                }
            }
        }
    }

    public int unwindScripts(String modName, Scripts scripts){
        if(scripts == null || scripts.scope == null) return 0;
        int removed = 0;

        ModRecord rec = records.get(modName);
        if(rec != null){
            for(int i = 0; i < rec.jsScopeKeys.size; i++){
                if(deleteScriptableId(scripts.scope, rec.jsScopeKeys.get(i))){
                    removed++;
                }
            }
            rec.jsScopeKeys.clear();

            Scriptable globalScope = resolveDistinctGlobal(scripts.scope);
            if(globalScope != null){
                for(int i = 0; i < rec.jsGlobalKeys.size; i++){
                    if(deleteScriptableId(globalScope, rec.jsGlobalKeys.get(i))){
                        removed++;
                    }
                }
            }
            rec.jsGlobalKeys.clear();
        }

        Require req = ModsReflect.getRequire(scripts);
        if(req != null){
            Map<String, Scriptable> exported = ModsReflect.getRequireExportedModules(req);
            Map<String, ?> cache = ModsReflect.getRequireModuleCache(req);

            if(rec != null){
                for(int i = 0; i < rec.jsModuleIds.size; i++){
                    String id = rec.jsModuleIds.get(i);
                    if(exported != null && exported.remove(id) != null) removed++;
                    if(cache != null && cache.remove(id) != null) removed++;
                }
                rec.jsModuleIds.clear();
            }

            if(modName != null && !modName.isEmpty()){
                String modPrefix = modName + "/";
                if(exported != null){
                    Iterator<String> it = exported.keySet().iterator();
                    while(it.hasNext()){
                        String k = it.next();
                        if(k != null && (k.equals(modName) || k.startsWith(modPrefix))){
                            it.remove();
                            removed++;
                        }
                    }
                }
                if(cache != null){
                    Iterator<String> it = cache.keySet().iterator();
                    while(it.hasNext()){
                        String k = it.next();
                        if(k != null && (k.equals(modName) || k.startsWith(modPrefix))){
                            it.remove();
                            removed++;
                        }
                    }
                }
            }
        }else if(rec != null){
            rec.jsModuleIds.clear();
        }

        return removed;
    }

    private static Scriptable resolveDistinctGlobal(Scriptable scope){
        if(scope == null) return null;
        Object g = scope.get("global", scope);
        if(g instanceof Scriptable s && s != scope){
            return s;
        }
        return null;
    }

    private static Object[] getScriptableIds(Scriptable scope){
        if(scope instanceof ScriptableObject so){
            return so.getAllIds();
        }
        return scope.getIds();
    }

    private static void collectScriptableIds(Scriptable scope, Set<Object> out){
        for(Object id : getScriptableIds(scope)){
            out.add(id);
        }
    }

    private static boolean deleteScriptableId(Scriptable scope, Object id){
        if(scope == null || id == null) return false;
        if(id instanceof String s){
            if(scope.has(s, scope)){
                if(scope instanceof ScriptableObject so){
                    try{
                        int attrs = so.getAttributes(s);
                        if((attrs & ScriptableObject.PERMANENT) != 0){
                            so.setAttributes(s, attrs & ~ScriptableObject.PERMANENT);
                        }
                    }catch(Throwable ignored){
                    }
                }
                scope.delete(s);
                return !scope.has(s, scope);
            }
        }else if(id instanceof Number n){
            int idx = n.intValue();
            if(scope.has(idx, scope)){
                if(scope instanceof ScriptableObject so){
                    try{
                        int attrs = so.getAttributes(idx);
                        if((attrs & ScriptableObject.PERMANENT) != 0){
                            so.setAttributes(idx, attrs & ~ScriptableObject.PERMANENT);
                        }
                    }catch(Throwable ignored){
                    }
                }
                scope.delete(idx);
                return !scope.has(idx, scope);
            }
        }
        return false;
    }
}
