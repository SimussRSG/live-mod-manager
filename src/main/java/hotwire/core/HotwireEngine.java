package hotwire.core;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ctype.*;
import mindustry.game.EventType.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.util.*;

/**
 * HotWire v1.0 core orchestrator for Mindustry Desktop JVM.
 * Coordinates live hot-load, hot-unload, hot-reload, live install/remove,
 * bundle/FileTree/Atlas/Content/TechTree/UI journaling, targeted ClientLoadEvent replay,
 * multiplayer/dependency guards, Pending Queue, Undo, Dev Mode FileWatcher, and CrashGuard.
 */
public final class HotwireEngine{

    public static final String SELF_MOD_NAME = "hotwire";
    private static final int MAX_HISTORY = 150;

    public enum PendingAction{
        ENABLE, DISABLE, RELOAD, REMOVE
    }

    public static final class PendingTask{
        public final PendingAction action;
        public final String modName;

        public PendingTask(PendingAction action, String modName){
            this.action = action;
            this.modName = modName;
        }

        @Override
        public String toString(){
            return action.name() + " " + modName;
        }
    }

    public static final class UndoEntry{
        public final String modName;
        public final boolean wasEnabledBefore;

        public UndoEntry(String modName, boolean wasEnabledBefore){
            this.modName = modName;
            this.wasEnabledBefore = wasEnabledBefore;
        }
    }

    private final Mods mods;
    private final ClassLoaderRegistry classLoaderRegistry;
    private final RegistrationJournal journal;
    private final ContentHotSwapper contentSwapper;
    private final AtlasHotPatcher atlasPatcher;
    private final BundleHotPatcher bundlePatcher;
    private final FileTreeHotPatcher fileTreePatcher;
    private final UiHotTracker uiTracker;
    private final GlobalHooksRestorer globalHooks;
    private final VanillaContentSnapshot vanillaSnapshot;
    private final CrashGuard crashGuard;
    private final DevFileWatcher devWatcher;
    private final ModDownloader downloader;

    private final Seq<HotOperationResult> history = new Seq<>();
    private final Seq<PendingTask> pendingQueue = new Seq<>();
    private final Seq<UndoEntry> undoStack = new Seq<>();
    private final ObjectSet<String> enablingMods = new ObjectSet<>();
    private boolean clientLoaded;
    private boolean suppressUndoRecording;
    private Cons<HotOperationResult> onNotification;

    public HotwireEngine(Mods mods){
        this.mods = mods;
        this.classLoaderRegistry = new ClassLoaderRegistry(mods);
        this.journal = new RegistrationJournal();
        this.contentSwapper = new ContentHotSwapper(mods);
        this.atlasPatcher = new AtlasHotPatcher();
        this.bundlePatcher = new BundleHotPatcher();
        this.fileTreePatcher = new FileTreeHotPatcher(mods);
        this.uiTracker = new UiHotTracker();
        this.globalHooks = new GlobalHooksRestorer();
        this.globalHooks.captureBaseline();
        this.vanillaSnapshot = new VanillaContentSnapshot();
        this.vanillaSnapshot.captureBaseline();
        this.crashGuard = new CrashGuard(this::handleAsyncFault);
        GlobalHooksRestorer.installHttpGuard(this.crashGuard);
        GlobalHooksRestorer.installTaskQueueGuard(this.crashGuard);
        this.crashGuard.setUiEventHook(new CrashGuard.UiEventHook(){
            @Override
            public Object beforeEvent(String modName, Object eventKey){
                return uiTracker.captureSnapshot();
            }

            @Override
            public void afterEvent(String modName, Object eventKey, Object snapshot){
                if(snapshot instanceof UiHotTracker.UiSnapshot uiSnap){
                    uiTracker.commitDiff(journal.getOrCreate(modName), uiSnap);
                }
            }
        });
        this.devWatcher = new DevFileWatcher(this, null);
        this.downloader = new ModDownloader(this);
    }

    /**
     * Adopts startup-loaded Java and Rhino JS mod listeners before {@code ClientLoadEvent} fires
     * so their UI additions on {@code ClientLoadEvent} / {@code WorldLoadEvent} are tracked automatically.
     */
    public int adoptStartupModListeners(){
        int count = journal.adoptStartupListeners(ModsReflect.getModsList(mods), crashGuard);
        Log.info("[HotWire] Adopted @ startup mod listener(s) (Java + Rhino JS) for live tracking.", count);
        return count;
    }

    public void markClientLoaded(){
        this.clientLoaded = true;
        this.vanillaSnapshot.captureBaseline();
    }

    public boolean isClientLoaded(){
        return clientLoaded;
    }

    public void setOnNotification(Cons<HotOperationResult> listener){
        this.onNotification = listener;
    }

    public GlobalHooksRestorer globalHooks(){ return globalHooks; }
    public VanillaContentSnapshot vanillaSnapshot(){ return vanillaSnapshot; }

    /**
     * Returns names of currently enabled mods whose {@code meta.dependencies} list {@code modName}.
     */
    public Seq<String> findEnabledDependents(String modName){
        Seq<String> out = new Seq<>();
        if(modName == null || mods == null) return out;
        Seq<LoadedMod> all = ModsReflect.getModsList(mods);
        for(int i = 0; i < all.size; i++){
            LoadedMod m = all.get(i);
            if(m == null || !m.enabled() || SELF_MOD_NAME.equals(m.name) || modName.equals(m.name)) continue;
            if(m.meta != null && m.meta.dependencies != null && m.meta.dependencies.contains(modName, false)){
                out.add(m.name);
            }
        }
        return out;
    }

    /**
     * Disables {@code modName} AND any enabled mods that directly depend on it (dependents first).
     */
    public Seq<HotOperationResult> hotDisableWithDependents(String modName){
        Seq<HotOperationResult> results = new Seq<>();
        if(modName == null) return results;
        Seq<String> deps = findEnabledDependents(modName);
        for(int i = 0; i < deps.size; i++){
            results.add(hotDisable(deps.get(i)));
        }
        results.add(hotDisable(modName));
        return results;
    }

    public int clearAllFaults(){
        return crashGuard.clearAllFaults();
    }

    public RegistrationJournal journal(){ return journal; }
    public CrashGuard crashGuard(){ return crashGuard; }
    public ClassLoaderRegistry classLoaderRegistry(){ return classLoaderRegistry; }
    public DevFileWatcher devWatcher(){ return devWatcher; }
    public ModDownloader downloader(){ return downloader; }
    public Seq<HotOperationResult> history(){ return history; }
    public Seq<PendingTask> pendingQueue(){ return pendingQueue; }
    public boolean canUndo(){ return !undoStack.isEmpty(); }

    public UndoEntry peekUndo(){
        return undoStack.isEmpty() ? null : undoStack.peek();
    }

    public void queueTask(PendingAction action, String modName){
        // Replace any prior queued task for the same mod
        pendingQueue.removeAll(t -> t.modName.equals(modName));
        pendingQueue.add(new PendingTask(action, modName));
    }

    public void removePending(String modName){
        pendingQueue.removeAll(t -> t.modName.equals(modName));
    }

    public void clearPendingQueue(){
        pendingQueue.clear();
    }

    public Seq<HotOperationResult> applyPendingQueue(){
        Seq<PendingTask> batch = pendingQueue.copy();
        pendingQueue.clear();
        Seq<HotOperationResult> results = new Seq<>();

        // 1. Run DISABLE / REMOVE / RELOAD first so unloaded mods free VRAM and content slots
        Seq<String> batchEnableNames = new Seq<>();
        for(int i = 0; i < batch.size; i++){
            PendingTask t = batch.get(i);
            switch(t.action){
                case ENABLE -> batchEnableNames.add(t.modName);
                case DISABLE -> results.add(hotDisable(t.modName));
                case RELOAD -> results.add(hotReload(t.modName));
                case REMOVE -> results.add(hotRemove(t.modName));
            }
        }

        // 2. If 2+ mods are queued for ENABLE, pack them in ONE shared MultiPacker batch to save VRAM & resolve cross-mod sprites
        if(batchEnableNames.size >= 2){
            results.addAll(hotEnableBatch(batchEnableNames));
        }else if(batchEnableNames.size == 1){
            results.add(hotEnable(batchEnableNames.first()));
        }
        return results;
    }

    /**
     * Enables multiple mods together using a single shared {@link AtlasHotPatcher.SpriteSession},
     * dramatically reducing GPU page allocations and letting mods in the batch see each other's sprites during {@code createIcons}.
     */
    public Seq<HotOperationResult> hotEnableBatch(Seq<String> modNames){
        Seq<HotOperationResult> results = new Seq<>();
        if(modNames == null || modNames.isEmpty()) return results;

        // Topological sort by dependencies within the requested batch
        Seq<String> orderedNames = orderBatchByDependencies(modNames);
        Seq<LoadedMod> preflightMods = new Seq<>();
        Seq<String> validNames = new Seq<>();
        for(int i = 0; i < orderedNames.size; i++){
            String name = orderedNames.get(i);
            if(SELF_MOD_NAME.equals(name)){
                HotOperationResult r = HotOperationResult.fail("ENABLE", name, "Cannot hot-toggle HotWire itself.", null).build();
                recordHistory(r);
                results.add(r);
                continue;
            }
            LoadedMod m = findMod(name);
            if(m == null){
                HotOperationResult r = HotOperationResult.fail("ENABLE", name, "Mod not found: " + name, null).build();
                recordHistory(r);
                results.add(r);
                continue;
            }
            String mpBlock = checkMultiplayerGuard(m);
            if(mpBlock != null){
                HotOperationResult r = HotOperationResult.fail("ENABLE", name, mpBlock, null).build();
                recordHistory(r);
                results.add(r);
                continue;
            }
            if(m.enabled() && (m.main != null || !m.isJava())){
                HotOperationResult r = HotOperationResult.ok("ENABLE", name).warn("Mod is already enabled.").build();
                recordHistory(r);
                results.add(r);
                continue;
            }
            preflightMods.add(m);
            validNames.add(m.name);
        }

        if(validNames.size <= 1){
            for(int i = 0; i < validNames.size; i++){
                results.add(hotEnable(validNames.get(i)));
            }
            return results;
        }

        // Open ONE shared compact MultiPacker for the whole batch
        AtlasHotPatcher.SpriteSession sharedSession = atlasPatcher.beginBatchSpritePack(preflightMods);
        boolean sessionFlushed = false;

        final class BatchEntry{
            final long startMs = System.currentTimeMillis();
            final String origName;
            final Seq<String> warnings = new Seq<>();
            LoadedMod fresh;
            RegistrationJournal.ModRecord rec;
            RegistrationJournal.JsSnapshot jsSnap;
            BundleHotPatcher.BundleSnapshot bundleSnap;
            UiHotTracker.UiSnapshot uiSnap;
            Seq<RegistrationJournal.EventEntry> eventsBeforeInit = new Seq<>();
            int treeFilesLoaded;
            int bundlesLoaded;
            Throwable fault;

            BatchEntry(String origName){
                this.origName = origName;
            }
        }

        Seq<BatchEntry> activeEntries = new Seq<>();
        Seq<LoadedMod> loadedBatchMods = new Seq<>();
        ObjectMap<String, Seq<Content>> contentByMod = new ObjectMap<>();
        ObjectMap<String, RegistrationJournal.ModRecord> recordsByMod = new ObjectMap<>();
        ObjectSet<String> heldCycleKeys = new ObjectSet<>();

        try{
            // Stage A: load mod archives, FileTree, Bundles, pack raw PNGs into sharedSession, run scripts & content creation
            for(int i = 0; i < validNames.size; i++){
                String modName = validNames.get(i);
                LoadedMod existing = findMod(modName);
                if(existing == null || (existing.enabled() && (existing.main != null || !existing.isJava()))) continue;

                BatchEntry be = new BatchEntry(modName);
                String cycleKey = existing.name;
                if(!enablingMods.add(cycleKey)){
                    HotOperationResult fail = HotOperationResult.fail("ENABLE", modName,
                        "Circular mod dependency detected: " + cycleKey, null).build();
                    recordHistory(fail);
                    results.add(fail);
                    continue;
                }

                try{
                    String depErr = ensureDependenciesEnabled(existing, be.warnings);
                    if(depErr != null){
                        HotOperationResult fail = HotOperationResult.fail("ENABLE", modName, depErr, null).build();
                        recordHistory(fail);
                        results.add(fail);
                        continue;
                    }

                    crashGuard.clearFault(modName);
                    if(Core.settings != null){
                        Core.settings.put("mod-" + existing.name + "-enabled", true);
                        Core.settings.put("mod-" + existing.name + "-failed", false);
                    }

                    Fi sourceFile = existing.file;
                    Seq<LoadedMod> modsList = ModsReflect.getModsList(mods);
                    int oldIndex = modsList.indexOf(existing, true);
                    if(oldIndex >= 0) modsList.remove(oldIndex);
                    classLoaderRegistry.detachAndClose(existing);
                    closeZipHandle(existing);
                    try{ existing.dispose(); }catch(Throwable ignored){}
                    ModsReflect.invalidateOrderedMods(mods);

                    RegistrationJournal.Snapshot snap = journal.captureSnapshot();
                    be.uiSnap = uiTracker.captureSnapshot();

                    try{
                        be.fresh = ModsReflect.loadModGuarded(mods, sourceFile, false, true);
                    }catch(Throwable t){
                        Log.err("[HotWire] loadMod failed for '" + modName + "'", t);
                        restoreDisabledShellOnLoadFailure(modName, existing, sourceFile, modsList, oldIndex);
                        String errMsg = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
                        HotOperationResult fail = HotOperationResult.fail("ENABLE", modName, "loadMod failed: " + errMsg, t)
                            .durationMs(System.currentTimeMillis() - be.startMs)
                            .build();
                        recordHistory(fail);
                        results.add(fail);
                        continue;
                    }

                    be.fresh.state = ModState.enabled;
                    if(oldIndex >= 0 && oldIndex <= modsList.size){
                        modsList.insert(oldIndex, be.fresh);
                    }else{
                        modsList.add(be.fresh);
                    }
                    ModsReflect.invalidateOrderedMods(mods);
                    modsList.each(m -> ModsReflect.updateDependencies(mods, m));
                    ModsReflect.sortMods(mods);
                    if(!Vars.headless && Core.atlas != null){
                        ModsReflect.loadIcon(mods, be.fresh);
                    }

                    be.rec = journal.getOrCreate(be.fresh.name);
                    be.rec.hotLoadedInSession = true;
                    globalHooks.capturePreModSnapshot(be.fresh.name);

                    be.treeFilesLoaded = fileTreePatcher.loadModFiles(be.fresh, be.rec);
                    be.bundlesLoaded = bundlePatcher.loadModBundles(be.fresh, be.rec, be.warnings);

                    if(sharedSession != null){
                        atlasPatcher.packModIntoSession(sharedSession, be.fresh, be.warnings);
                    }

                    be.jsSnap = journal.captureJsSnapshot(mods.getScripts());
                    be.bundleSnap = bundlePatcher.captureBundleSnapshot();

                    if(be.fresh.root != null && be.fresh.root.child("scripts").exists() && !Vars.skipModCode){
                        be.fault = crashGuard.runGuarded(be.fresh.name, "loadScripts", () -> {
                            if(Vars.content != null) Vars.content.setCurrentMod(be.fresh);
                            try{
                                Seq<Fi> allScripts = be.fresh.root.child("scripts").findAll(f -> f.extEquals("js"));
                                Fi mainScript = allScripts.size == 1
                                    ? allScripts.first()
                                    : be.fresh.root.child("scripts").child("main.js");
                                if(mainScript.exists() && !mainScript.isDirectory()){
                                    mods.getScripts().run(be.fresh, mainScript);
                                }
                            }finally{
                                if(Vars.content != null) Vars.content.setCurrentMod(null);
                            }
                        });
                    }

                    if(be.fault == null && be.fresh.main != null && !be.fresh.meta.hidden){
                        be.fault = crashGuard.runGuarded(be.fresh.name, "loadContent", () -> {
                            if(Vars.content != null) Vars.content.setCurrentMod(be.fresh);
                            try{
                                be.fresh.main.loadContent();
                            }finally{
                                RegistryRestorer.clearTechTreeContext();
                                if(Vars.content != null) Vars.content.setCurrentMod(null);
                            }
                        });
                    }

                    if(be.fault == null){
                        be.fault = crashGuard.runGuarded(be.fresh.name, "parseJsonContent", () -> {
                            if(Vars.content != null) Vars.content.setCurrentMod(null);
                            contentSwapper.parseModJsonContent(be.fresh, be.warnings);
                        });
                    }

                    be.bundlesLoaded += bundlePatcher.commitBundleSnapshotDiff(be.bundleSnap, be.rec);
                    be.eventsBeforeInit = journal.commitDiff(be.fresh.name, snap, crashGuard);

                    if(be.fault == null){
                        RegistrationJournal.Snapshot beforeContentInit = journal.captureSnapshot();
                        be.fault = crashGuard.runGuarded(be.fresh.name, "initContent", () -> {
                            contentSwapper.initializeNewContent(be.fresh, be.rec.contents, be.warnings);
                        });
                        // Track sub-content created inside Block.init()/postInit() (e.g. MultiCrafter JsonRecipe -> Recipe)
                        journal.commitDiff(be.fresh.name, beforeContentInit, crashGuard);
                    }
                    RegistryRestorer.resyncFloorRendererCache();

                    if(be.fault != null){
                        rollbackFailedEnable(be.fresh, be.rec, be.fault, be.jsSnap, be.uiSnap);
                        HotOperationResult fail = HotOperationResult.fail("ENABLE", be.fresh.name,
                            "CrashGuard rolled back mod after fault: " + be.fault.getMessage(), be.fault)
                            .durationMs(System.currentTimeMillis() - be.startMs)
                            .build();
                        recordHistory(fail);
                        results.add(fail);
                        continue;
                    }

                    activeEntries.add(be);
                    loadedBatchMods.add(be.fresh);
                    contentByMod.put(be.fresh.name, be.rec.contents);
                    recordsByMod.put(be.fresh.name, be.rec);
                    heldCycleKeys.add(cycleKey);
                }finally{
                    if(!heldCycleKeys.contains(cycleKey)){
                        enablingMods.remove(cycleKey);
                    }
                }
            }

            // Stage B: ONE shared createIcons + AtlasPackEvent + flush for the entire batch!
            Seq<String> batchAtlasWarnings = new Seq<>();
            ObjectIntMap<String> spriteCounts = new ObjectIntMap<>();
            if(sharedSession != null && !loadedBatchMods.isEmpty()){
                Runnable onAtlasPack = () -> {
                    for(int i = 0; i < activeEntries.size; i++){
                        BatchEntry be = activeEntries.get(i);
                        replayAtlasPackEvents(be.fresh.name, be.eventsBeforeInit, sharedSession.packer());
                    }
                };
                sessionFlushed = true;
                RegistrationJournal.Snapshot beforeBatchSprites = journal.captureSnapshot();
                spriteCounts = atlasPatcher.finishBatchSpritePack(
                    sharedSession, loadedBatchMods, contentByMod, recordsByMod, onAtlasPack, batchAtlasWarnings);
                for(int i = 0; i < activeEntries.size; i++){
                    BatchEntry be = activeEntries.get(i);
                    be.eventsBeforeInit.addAll(journal.commitDiff(be.fresh.name, beforeBatchSprites, crashGuard));
                }
            }

            // Stage C: mod.init(), targeted lifecycle replay, late-content sprite binding, and result reporting
            for(int i = 0; i < activeEntries.size; i++){
                BatchEntry be = activeEntries.get(i);
                int[] initRes = runInitAndReplay(be.fresh, be.rec, be.eventsBeforeInit, be.jsSnap, be.bundleSnap, be.uiSnap, be.warnings);
                be.bundlesLoaded += initRes[0];
                if(initRes[1] != 0 && be.fault == null){
                    be.fault = lastInitReplayFault;
                }

                if(be.fault != null){
                    rollbackFailedEnable(be.fresh, be.rec, be.fault, be.jsSnap, be.uiSnap);
                    HotOperationResult fail = HotOperationResult.fail("ENABLE", be.fresh.name,
                        "CrashGuard rolled back mod after fault: " + be.fault.getMessage(), be.fault)
                        .durationMs(System.currentTimeMillis() - be.startMs)
                        .build();
                    recordHistory(fail);
                    results.add(fail);
                    continue;
                }

                ModsReflect.setRequiresReload(mods, false);
                ModsReflect.getNewImports(mods).remove(be.fresh, true);
                pushUndo(be.fresh.name, false);

                boolean worldReload = (Vars.state != null && Vars.state.isGame() && !be.rec.contents.isEmpty());
                HotOperationResult.Builder ok = HotOperationResult.ok("ENABLE", be.fresh.name)
                    .durationMs(System.currentTimeMillis() - be.startMs)
                    .events(be.rec.events.size)
                    .timers(be.rec.timers.size)
                    .content(be.rec.contents.size)
                    .techNodes(be.rec.techNodes.size)
                    .sprites(spriteCounts.get(be.fresh.name, 0))
                    .bundles(be.bundlesLoaded)
                    .treeFiles(be.treeFilesLoaded)
                    .ui(be.rec.totalUiCount())
                    .worldReloadRecommended(worldReload);
                be.warnings.each(ok::warn);
                for(int w = 0; w < batchAtlasWarnings.size; w++){
                    String bw = batchAtlasWarnings.get(w);
                    if(bw.contains(be.fresh.name)) ok.warn(bw);
                }
                HotOperationResult res = ok.build();
                recordHistory(res);
                results.add(res);
            }
        }finally{
            for(String ck : heldCycleKeys){
                enablingMods.remove(ck);
            }
            if(!sessionFlushed && sharedSession != null){
                sharedSession.dispose();
            }
        }

        return results;
    }

    private Seq<String> orderBatchByDependencies(Seq<String> modNames){
        Seq<String> unique = new Seq<>();
        ObjectSet<String> inBatch = new ObjectSet<>();
        for(int i = 0; i < modNames.size; i++){
            String n = modNames.get(i);
            if(n != null && inBatch.add(n)) unique.add(n);
        }
        Seq<String> ordered = new Seq<>();
        ObjectSet<String> visited = new ObjectSet<>();
        ObjectSet<String> visiting = new ObjectSet<>();
        for(int i = 0; i < unique.size; i++){
            visitBatchDep(unique.get(i), inBatch, visited, visiting, ordered);
        }
        return ordered;
    }

    private void visitBatchDep(String name, ObjectSet<String> inBatch, ObjectSet<String> visited, ObjectSet<String> visiting, Seq<String> out){
        if(!visited.add(name)) return;
        visiting.add(name);
        LoadedMod m = findMod(name);
        if(m != null && m.meta != null){
            if(m.meta.dependencies != null){
                for(int i = 0; i < m.meta.dependencies.size; i++){
                    String dep = m.meta.dependencies.get(i);
                    if(inBatch.contains(dep) && !visiting.contains(dep)){
                        visitBatchDep(dep, inBatch, visited, visiting, out);
                    }
                }
            }
            if(m.meta.softDependencies != null){
                for(int i = 0; i < m.meta.softDependencies.size; i++){
                    String dep = m.meta.softDependencies.get(i);
                    if(inBatch.contains(dep) && !visiting.contains(dep)){
                        visitBatchDep(dep, inBatch, visited, visiting, out);
                    }
                }
            }
        }
        visiting.remove(name);
        out.add(name);
    }

    private void restoreDisabledShellOnLoadFailure(String modName, LoadedMod existing, Fi sourceFile, Seq<LoadedMod> modsList, int oldIndex){
        if(Core.settings != null){
            Core.settings.put("mod-" + modName + "-enabled", false);
            Core.settings.put("mod-" + modName + "-failed", true);
        }
        LoadedMod restore = null;
        if(sourceFile != null && sourceFile.exists()){
            try{
                restore = ModsReflect.loadModGuarded(mods, sourceFile, false, false);
                restore.state = ModState.disabled;
                if(!Vars.headless && Core.atlas != null){
                    ModsReflect.loadIcon(mods, restore);
                }
            }catch(Throwable ignored){
                restore = null;
            }
        }
        if(restore == null){
            existing.iconTexture = null;
            existing.state = ModState.disabled;
            restore = existing;
        }
        if(oldIndex >= 0 && oldIndex <= modsList.size){
            modsList.insert(oldIndex, restore);
        }else{
            modsList.add(restore);
        }
        ModsReflect.invalidateOrderedMods(mods);
        ModsReflect.sortMods(mods);
        ModsReflect.setRequiresReload(mods, false);
    }

    private Throwable lastInitReplayFault;

    /**
     * Shared Stage C helper used by both {@link #hotEnable} and {@link #hotEnableBatch}:
     * runs {@code mod.init()} and targeted lifecycle replay with {@code Vars.content.currentMod}
     * properly set and {@code TechTree.context} cleared, tracks late content/events/bundles/JS/UI,
     * resyncs {@code FloorRenderer.cache}, and binds sprites for late-created content.
     * Returns {@code [extraBundlesCommitted, faultedFlag]}.
     */
    private int[] runInitAndReplay(
        LoadedMod fresh,
        RegistrationJournal.ModRecord rec,
        Seq<RegistrationJournal.EventEntry> eventsBeforeInit,
        RegistrationJournal.JsSnapshot jsSnap,
        BundleHotPatcher.BundleSnapshot bundleSnap,
        UiHotTracker.UiSnapshot uiSnap,
        Seq<String> warnings
    ){
        lastInitReplayFault = null;
        Throwable fault = null;
        int contentBeforeInit = rec.contents.size;
        Seq<RegistrationJournal.EventEntry> allNewEvents = new Seq<>();
        allNewEvents.addAll(eventsBeforeInit);

        if(fresh.main != null){
            RegistrationJournal.Snapshot beforeInit = journal.captureSnapshot();
            fault = crashGuard.runGuarded(fresh.name, "init", () -> {
                if(Vars.content != null) Vars.content.setCurrentMod(fresh);
                try{
                    fresh.main.init();
                }finally{
                    RegistryRestorer.clearTechTreeContext();
                    if(Vars.content != null) Vars.content.setCurrentMod(null);
                }
            });
            allNewEvents.addAll(journal.commitDiff(fresh.name, beforeInit, crashGuard));
        }

        if(fault == null && clientLoaded){
            RegistrationJournal.Snapshot beforeReplay = journal.captureSnapshot();
            if(Vars.content != null) Vars.content.setCurrentMod(fresh);
            try{
                fault = replayTargetedLifecycleEvents(fresh.name, allNewEvents, true, true, true);
            }finally{
                RegistryRestorer.clearTechTreeContext();
                if(Vars.content != null) Vars.content.setCurrentMod(null);
            }
            journal.commitDiff(fresh.name, beforeReplay, crashGuard);
        }
        RegistryRestorer.resyncFloorRendererCache();

        if(fault == null && rec.contents.size > contentBeforeInit){
            Seq<Content> lateContent = new Seq<>();
            for(int cIdx = contentBeforeInit; cIdx < rec.contents.size; cIdx++){
                lateContent.add(rec.contents.get(cIdx));
            }
            atlasPatcher.loadContentSprites(lateContent, warnings);
        }

        int extraBundles = bundleSnap != null ? bundlePatcher.commitBundleSnapshotDiff(bundleSnap, rec) : 0;
        journal.commitJsDiff(fresh.name, jsSnap, mods.getScripts());
        uiTracker.commitDiff(rec, uiSnap);
        globalHooks.commitPostModSnapshot(fresh.name);

        lastInitReplayFault = fault;
        return new int[]{extraBundles, fault != null ? 1 : 0};
    }

    private void rollbackFailedEnable(LoadedMod fresh, RegistrationJournal.ModRecord rec, Throwable fault, RegistrationJournal.JsSnapshot jsSnap, UiHotTracker.UiSnapshot uiSnap){
        if(jsSnap != null) journal.commitJsDiff(fresh.name, jsSnap, mods.getScripts());
        if(uiSnap != null) uiTracker.commitDiff(rec, uiSnap);
        if(Core.settings != null){
            Core.settings.put("mod-" + fresh.name + "-failed", true);
        }
        rec.faultHistory.add(fault.toString());
        boolean prevUndo = suppressUndoRecording;
        suppressUndoRecording = true;
        try{
            hotDisableInternal(fresh.name, true);
        }finally{
            suppressUndoRecording = prevUndo;
        }
    }

    public HotOperationResult undoLast(){
        if(undoStack.isEmpty()){
            return HotOperationResult.fail("UNDO", "-", "Nothing to undo.", null).build();
        }
        UndoEntry entry = undoStack.pop();
        boolean prev = suppressUndoRecording;
        suppressUndoRecording = true;
        try{
            return entry.wasEnabledBefore ? hotEnable(entry.modName) : hotDisable(entry.modName);
        }finally{
            suppressUndoRecording = prev;
        }
    }

    private void pushUndo(String modName, boolean wasEnabledBefore){
        if(suppressUndoRecording) return;
        undoStack.add(new UndoEntry(modName, wasEnabledBefore));
        if(undoStack.size > 30){
            undoStack.remove(0);
        }
    }

    private void notifyUi(HotOperationResult res){
        if(onNotification != null && res != null){
            if(Core.app != null && !Vars.headless){
                Core.app.post(() -> onNotification.get(res));
            }else{
                onNotification.get(res);
            }
        }
    }

    private void recordHistory(HotOperationResult res){
        history.add(res);
        if(history.size > MAX_HISTORY){
            history.remove(0);
        }
        Log.info("[HotWire] @", res.summary());
        if(res.warnings != null && !res.warnings.isEmpty()){
            int lim = Math.min(res.warnings.size, 5);
            for(int i = 0; i < lim; i++){
                Log.warn("[HotWire] Warning (@): @", res.modName, res.warnings.get(i));
            }
            if(res.warnings.size > lim){
                Log.warn("[HotWire] Warning (@): ... and @ more warning(s).", res.modName, res.warnings.size - lim);
            }
        }
        notifyUi(res);
    }

    private void handleAsyncFault(String modName, String phase, Throwable error){
        Runnable disableTask = () -> {
            RegistrationJournal.ModRecord rec = journal.getOrCreate(modName);
            rec.faultHistory.add(phase + ": " + error);
            LoadedMod m = findMod(modName);
            if(m != null && Vars.net != null && Vars.net.client() && !isClientOnlySafe(m)){
                // Cannot unload content mods while connected to a server; CrashGuard keeps callbacks silenced (#46)
                Log.warn("[HotWire][CrashGuard] Quarantined content mod '@' in multiplayer (disconnect to unload cleanly).", modName);
                return;
            }
            boolean prev = suppressUndoRecording;
            suppressUndoRecording = true;
            try{
                HotOperationResult res = hotDisable(modName);
                Log.warn("[HotWire][CrashGuard] Auto-disabled faulting mod '@': @", modName, res.summary());
            }finally{
                suppressUndoRecording = prev;
            }
        };
        if(Core.app != null && !Vars.headless){
            Core.app.post(disableTask);
        }else{
            disableTask.run();
        }
    }

    private void closeZipHandle(LoadedMod mod){
        if(mod != null && mod.root instanceof ZipFi){
            try{
                mod.root.delete();
            }catch(Throwable ignored){
            }
        }
    }

    public LoadedMod findMod(String modName){
        if(modName == null) return null;
        return mods.getMod(modName);
    }

    public boolean isClientOnlySafe(LoadedMod mod){
        return mod != null && mod.meta != null && mod.meta.hidden;
    }

    private boolean hasOtherEnabledContentMods(LoadedMod excluding){
        if(mods == null) return false;
        Seq<LoadedMod> all = ModsReflect.getModsList(mods);
        for(int i = 0; i < all.size; i++){
            LoadedMod m = all.get(i);
            if(m == null || m == excluding || !m.enabled() || SELF_MOD_NAME.equals(m.name)) continue;
            if(!isClientOnlySafe(m) && contentSwapper.hasModContent(m, journal.get(m.name))){
                return true;
            }
        }
        return false;
    }

    private String checkMultiplayerGuard(LoadedMod mod){
        if(Vars.net != null && Vars.net.client() && !isClientOnlySafe(mod)){
            return "Multiplayer sync protection: content mod '" + mod.name
                + "' cannot be toggled while connected to a server. Disconnect first (client-only hidden UI mods remain live-toggleable).";
        }
        return null;
    }

    private String ensureDependenciesEnabled(LoadedMod mod, Seq<String> warnings){
        if(mod == null || mod.meta == null || mod.meta.dependencies == null || mod.meta.dependencies.isEmpty()){
            return null;
        }
        Seq<String> missing = new Seq<>();
        for(int i = 0; i < mod.meta.dependencies.size; i++){
            String depName = mod.meta.dependencies.get(i);
            LoadedMod dep = findMod(depName);
            if(dep == null){
                missing.add(depName);
            }else if(enablingMods.contains(dep.name)){
                return "Circular mod dependency detected: " + mod.name + " -> " + dep.name;
            }else if(!dep.enabled()){
                HotOperationResult depRes = hotEnable(dep.name);
                if(!depRes.success){
                    if(depRes.errorMessage != null && depRes.errorMessage.startsWith("Circular mod dependency detected:")){
                        return depRes.errorMessage;
                    }
                    missing.add(depName + " (failed to auto-enable)");
                }else{
                    warnings.add("Auto-enabled dependency '" + dep.name + "'.");
                }
            }
        }
        return missing.isEmpty() ? null : "Missing required dependencies: " + missing.toString(", ");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void replayAtlasPackEvents(String modName, Seq<RegistrationJournal.EventEntry> newEvents, MultiPacker packer){
        if(newEvents == null || newEvents.isEmpty() || packer == null) return;
        AtlasPackEvent atlasEv = new AtlasPackEvent(packer);
        for(int i = 0; i < newEvents.size; i++){
            RegistrationJournal.EventEntry ee = newEvents.get(i);
            if(ee.eventKey == AtlasPackEvent.class){
                crashGuard.runGuarded(modName, "replay:AtlasPackEvent",
                    () -> ((Cons)ee.rawListener).get(atlasEv));
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Throwable replayTargetedLifecycleEvents(
        String modName,
        Seq<RegistrationJournal.EventEntry> newEvents,
        boolean replayFileTreeInit,
        boolean replayContentInit,
        boolean replayClientLoad
    ){
        if(newEvents == null || newEvents.isEmpty()) return null;

        if(replayFileTreeInit){
            FileTreeInitEvent treeEv = new FileTreeInitEvent();
            for(int i = 0; i < newEvents.size; i++){
                RegistrationJournal.EventEntry ee = newEvents.get(i);
                if(ee.eventKey == FileTreeInitEvent.class){
                    Throwable t = crashGuard.runGuarded(modName, "replay:FileTreeInitEvent",
                        () -> ((Cons)ee.rawListener).get(treeEv));
                    if(t != null) return t;
                }
            }
        }

        if(replayContentInit){
            ContentInitEvent contentEv = new ContentInitEvent();
            for(int i = 0; i < newEvents.size; i++){
                RegistrationJournal.EventEntry ee = newEvents.get(i);
                if(ee.eventKey == ContentInitEvent.class){
                    Throwable t = crashGuard.runGuarded(modName, "replay:ContentInitEvent",
                        () -> ((Cons)ee.rawListener).get(contentEv));
                    if(t != null) return t;
                }
            }
        }

        if(replayClientLoad){
            ClientLoadEvent clientEv = new ClientLoadEvent();
            for(int i = 0; i < newEvents.size; i++){
                RegistrationJournal.EventEntry ee = newEvents.get(i);
                if(ee.eventKey == ClientLoadEvent.class){
                    Throwable t = crashGuard.runGuarded(modName, "replay:ClientLoadEvent",
                        () -> ((Cons)ee.rawListener).get(clientEv));
                    if(t != null) return t;
                }
            }
        }
        return null;
    }

    /**
     * Enables and hot-loads an installed mod at runtime without restarting Mindustry.
     */
    public HotOperationResult hotEnable(String modName){
        long start = System.currentTimeMillis();
        if(SELF_MOD_NAME.equals(modName)){
            if(Core.settings != null){
                Core.settings.put("mod-" + modName + "-enabled", true);
            }
            LoadedMod self = findMod(modName);
            if(self != null) self.state = ModState.enabled;
            if(mods instanceof HotwireModsProxy proxy) proxy.markSelfPendingRestart();
            HotOperationResult r = HotOperationResult.ok("ENABLE", modName)
                .durationMs(System.currentTimeMillis() - start)
                .warn("Restart Mindustry to reload Live Mod Manager.")
                .build();
            recordHistory(r);
            return r;
        }

        LoadedMod existing = findMod(modName);
        if(existing == null){
            HotOperationResult r = HotOperationResult.fail("ENABLE", modName, "Mod not found: " + modName, null).build();
            recordHistory(r);
            return r;
        }

        String mpBlock = checkMultiplayerGuard(existing);
        if(mpBlock != null){
            HotOperationResult r = HotOperationResult.fail("ENABLE", modName, mpBlock, null).build();
            recordHistory(r);
            return r;
        }

        if(existing.enabled() && (existing.main != null || !existing.isJava())){
            HotOperationResult r = HotOperationResult.ok("ENABLE", modName)
                .durationMs(System.currentTimeMillis() - start)
                .warn("Mod is already enabled.")
                .build();
            recordHistory(r);
            return r;
        }

        String cycleKey = existing.name;
        if(!enablingMods.add(cycleKey)){
            HotOperationResult r = HotOperationResult.fail("ENABLE", modName,
                "Circular mod dependency detected: " + cycleKey, null)
                .durationMs(System.currentTimeMillis() - start)
                .build();
            recordHistory(r);
            return r;
        }

        try{
            Seq<String> warnings = new Seq<>();
            String depErr = ensureDependenciesEnabled(existing, warnings);
            if(depErr != null){
                HotOperationResult r = HotOperationResult.fail("ENABLE", modName, depErr, null).build();
                recordHistory(r);
                return r;
            }

            crashGuard.clearFault(modName);

            if(Core.settings != null){
                Core.settings.put("mod-" + existing.name + "-enabled", true);
                Core.settings.put("mod-" + existing.name + "-failed", false);
            }

            Fi sourceFile = existing.file;
            Seq<LoadedMod> modsList = ModsReflect.getModsList(mods);

            int oldIndex = modsList.indexOf(existing, true);
            if(oldIndex >= 0) modsList.remove(oldIndex);
            classLoaderRegistry.detachAndClose(existing);
            closeZipHandle(existing);
            try{
                existing.dispose();
            }catch(Throwable ignored){
            }
            ModsReflect.invalidateOrderedMods(mods);

            RegistrationJournal.Snapshot snap = journal.captureSnapshot();
            UiHotTracker.UiSnapshot uiSnap = uiTracker.captureSnapshot();

            LoadedMod fresh;
            try{
                fresh = ModsReflect.loadModGuarded(mods, sourceFile, false, true);
            }catch(Throwable t){
                Log.err("[HotWire] loadMod failed for '" + modName + "'", t);
                if(Core.settings != null){
                    Core.settings.put("mod-" + modName + "-enabled", false);
                    Core.settings.put("mod-" + modName + "-failed", true);
                }
                LoadedMod restore = null;
                if(sourceFile != null && sourceFile.exists()){
                    try{
                        restore = ModsReflect.loadModGuarded(mods, sourceFile, false, false);
                        restore.state = ModState.disabled;
                        if(!Vars.headless && Core.atlas != null){
                            ModsReflect.loadIcon(mods, restore);
                        }
                    }catch(Throwable ignored){
                        restore = null;
                    }
                }
                if(restore == null){
                    existing.iconTexture = null;
                    existing.state = ModState.disabled;
                    restore = existing;
                }
                if(oldIndex >= 0 && oldIndex <= modsList.size){
                    modsList.insert(oldIndex, restore);
                }else{
                    modsList.add(restore);
                }
                ModsReflect.invalidateOrderedMods(mods);
                ModsReflect.sortMods(mods);
                ModsReflect.setRequiresReload(mods, false);

                String errMsg = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
                HotOperationResult fail = HotOperationResult.fail("ENABLE", modName, "loadMod failed: " + errMsg, t)
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
                recordHistory(fail);
                return fail;
            }

            fresh.state = ModState.enabled;
            if(oldIndex >= 0 && oldIndex <= modsList.size){
                modsList.insert(oldIndex, fresh);
            }else{
                modsList.add(fresh);
            }
            ModsReflect.invalidateOrderedMods(mods);
            modsList.each(m -> ModsReflect.updateDependencies(mods, m));
            ModsReflect.sortMods(mods);
            if(!Vars.headless && Core.atlas != null){
                ModsReflect.loadIcon(mods, fresh);
            }

            RegistrationJournal.ModRecord rec = journal.getOrCreate(fresh.name);
            rec.hotLoadedInSession = true;

            // Capture pre-mod primitive/renderer snapshot before scripts/content/init mutate globals
            globalHooks.capturePreModSnapshot(fresh.name);

            // 1. Hot-load FileTree (shaders, sounds, music, maps, schematics) & Bundles (i18n) BEFORE content/scripts/init!
            int treeFilesLoaded = fileTreePatcher.loadModFiles(fresh, rec);
            int bundlesLoaded = bundlePatcher.loadModBundles(fresh, rec, warnings);

            // 2. Begin MultiPacker sprite packing (kept open so UnlockableContent.createIcons(packer) runs in Phase 5b!)
            AtlasHotPatcher.SpriteSession spriteSession = atlasPatcher.beginModSpritePack(fresh, warnings);

            // 3. JavaScript scripts (snapshot Rhino scope/global/Require cache + Core.bundle properties before content loading)
            RegistrationJournal.JsSnapshot jsSnap = journal.captureJsSnapshot(mods.getScripts());
            BundleHotPatcher.BundleSnapshot bundleSnap = bundlePatcher.captureBundleSnapshot();
            Throwable fault = null;
            if(fresh.root != null && fresh.root.child("scripts").exists() && !Vars.skipModCode){
                fault = crashGuard.runGuarded(fresh.name, "loadScripts", () -> {
                    if(Vars.content != null) Vars.content.setCurrentMod(fresh);
                    try{
                        Seq<Fi> allScripts = fresh.root.child("scripts").findAll(f -> f.extEquals("js"));
                        Fi mainScript = allScripts.size == 1
                            ? allScripts.first()
                            : fresh.root.child("scripts").child("main.js");
                        if(mainScript.exists() && !mainScript.isDirectory()){
                            mods.getScripts().run(fresh, mainScript);
                        }
                    }finally{
                        if(Vars.content != null) Vars.content.setCurrentMod(null);
                    }
                });
            }

            // 4. Java mod.loadContent()
            if(fault == null && fresh.main != null && !fresh.meta.hidden){
                fault = crashGuard.runGuarded(fresh.name, "loadContent", () -> {
                    if(Vars.content != null) Vars.content.setCurrentMod(fresh);
                    try{
                        fresh.main.loadContent();
                    }finally{
                        RegistryRestorer.clearTechTreeContext();
                        if(Vars.content != null) Vars.content.setCurrentMod(null);
                    }
                });
            }

            // 5. JSON/HJSON content (ContentParser handles mod prefixing itself; currentMod must be null!)
            if(fault == null){
                fault = crashGuard.runGuarded(fresh.name, "parseJsonContent", () -> {
                    if(Vars.content != null) Vars.content.setCurrentMod(null);
                    contentSwapper.parseModJsonContent(fresh, warnings);
                });
            }

            // Commit Core.bundle keys added/overwritten by ContentParser.readBundle / scripts / loadContent
            bundlesLoaded += bundlePatcher.commitBundleSnapshotDiff(bundleSnap, rec);

            Seq<RegistrationJournal.EventEntry> eventsBeforeInit = journal.commitDiff(fresh.name, snap, crashGuard);
            if(fault == null){
                RegistrationJournal.Snapshot beforeContentInit = journal.captureSnapshot();
                fault = crashGuard.runGuarded(fresh.name, "initContent", () -> {
                    contentSwapper.initializeNewContent(fresh, rec.contents, warnings);
                });
                // Track sub-content created inside Block.init()/postInit() (e.g. MultiCrafter JsonRecipe -> Recipe)
                journal.commitDiff(fresh.name, beforeContentInit, crashGuard);
            }
            RegistryRestorer.resyncFloorRendererCache();

            // 5b. Finish MultiPacker: run createIcons(packer) + AtlasPackEvent, flush to GPU, bind final regions!
            int spritesLoaded = 0;
            if(fault == null){
                int[] sprHolder = {0};
                Runnable onAtlasPack = spriteSession == null ? null
                    : () -> replayAtlasPackEvents(fresh.name, eventsBeforeInit, spriteSession.packer());
                RegistrationJournal.Snapshot beforeSprites = journal.captureSnapshot();
                fault = crashGuard.runGuarded(fresh.name, "finishSprites", () -> {
                    sprHolder[0] = atlasPatcher.finishModSpritePack(spriteSession, fresh, rec.contents, rec, onAtlasPack, warnings);
                });
                eventsBeforeInit.addAll(journal.commitDiff(fresh.name, beforeSprites, crashGuard));
                spritesLoaded = sprHolder[0];
            }else if(spriteSession != null){
                spriteSession.dispose();
            }

            // 6–7. Shared mod.init(), targeted lifecycle replay, late-content sprites, JS/UI/Bundle/Global commits
            if(fault == null){
                int[] initRes = runInitAndReplay(fresh, rec, eventsBeforeInit, jsSnap, bundleSnap, uiSnap, warnings);
                bundlesLoaded += initRes[0];
                if(initRes[1] != 0){
                    fault = lastInitReplayFault;
                }
            }else{
                journal.commitJsDiff(fresh.name, jsSnap, mods.getScripts());
                uiTracker.commitDiff(rec, uiSnap);
                globalHooks.commitPostModSnapshot(fresh.name);
            }

            // Roll back atomically if any phase faulted
            if(fault != null){
                if(Core.settings != null){
                    Core.settings.put("mod-" + fresh.name + "-failed", true);
                }
                rec.faultHistory.add(fault.toString());
                boolean prevUndo = suppressUndoRecording;
                suppressUndoRecording = true;
                try{
                    hotDisableInternal(fresh.name, true);
                }finally{
                    suppressUndoRecording = prevUndo;
                }
                HotOperationResult fail = HotOperationResult.fail("ENABLE", fresh.name, "CrashGuard rolled back mod after fault: " + fault.getMessage(), fault)
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
                recordHistory(fail);
                return fail;
            }

            ModsReflect.setRequiresReload(mods, false);
            ModsReflect.getNewImports(mods).remove(fresh, true);
            pushUndo(fresh.name, false);

            boolean worldReload = (Vars.state != null && Vars.state.isGame() && !rec.contents.isEmpty());
            HotOperationResult.Builder ok = HotOperationResult.ok("ENABLE", fresh.name)
                .durationMs(System.currentTimeMillis() - start)
                .events(rec.events.size)
                .timers(rec.timers.size)
                .content(rec.contents.size)
                .techNodes(rec.techNodes.size)
                .sprites(spritesLoaded)
                .bundles(bundlesLoaded)
                .treeFiles(treeFilesLoaded)
                .ui(rec.totalUiCount())
                .worldReloadRecommended(worldReload);
            warnings.each(ok::warn);

            HotOperationResult res = ok.build();
            recordHistory(res);
            return res;
        }finally{
            enablingMods.remove(cycleKey);
        }
    }

    /**
     * Disables and hot-unloads a running mod cleanly without restarting Mindustry.
     */
    public HotOperationResult hotDisable(String modName){
        return hotDisableInternal(modName, true);
    }

    private HotOperationResult hotDisableInternal(String modName, boolean createDisabledShell){
        long start = System.currentTimeMillis();
        if(SELF_MOD_NAME.equals(modName)){
            if(Core.settings != null){
                Core.settings.put("mod-" + modName + "-enabled", false);
            }
            LoadedMod self = findMod(modName);
            if(self != null) self.state = ModState.disabled;
            if(mods instanceof HotwireModsProxy proxy) proxy.markSelfPendingRestart();
            HotOperationResult r = HotOperationResult.ok("DISABLE", modName)
                .durationMs(System.currentTimeMillis() - start)
                .warn("Disabled for next restart (restart Mindustry to finish unloading Live Mod Manager).")
                .build();
            recordHistory(r);
            return r;
        }

        LoadedMod mod = findMod(modName);
        if(mod == null){
            HotOperationResult r = HotOperationResult.fail("DISABLE", modName, "Mod not found: " + modName, null).build();
            recordHistory(r);
            return r;
        }

        String mpBlock = checkMultiplayerGuard(mod);
        if(mpBlock != null){
            HotOperationResult r = HotOperationResult.fail("DISABLE", modName, mpBlock, null).build();
            recordHistory(r);
            return r;
        }

        boolean wasEnabled = mod.enabled();
        RegistrationJournal.ModRecord rec = journal.get(mod.name);

        // Safety net: disabling a content mod while inside an active match shrinks Vars.content
        // arrays while live entities/buildings still reference old IDs, crashing Logic.update()
        // (e.g. Teams.updateTeamStats ArrayIndexOutOfBoundsException). Exit cleanly to menu first.
        if(!Vars.headless && Vars.state != null && Vars.state.isGame() && contentSwapper.hasModContent(mod, rec)){
            Log.warn("[HotWire] Exiting active match to menu before unloading content mod '@' (prevents Teams.updateTeamStats crash).", mod.name);
            try{
                if(Vars.ui != null && Vars.ui.paused != null && Vars.ui.paused.isShown()){
                    Vars.ui.paused.clearActions();
                    Vars.ui.paused.hide(null);
                }
                if(Vars.logic != null) Vars.logic.reset();
                Vars.state.set(mindustry.core.GameState.State.menu);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed exiting match cleanly before unloading '@': @", mod.name, t.getMessage());
            }
        }

        // 1. Unwind Events, Timers, NetClient packet handlers, and Rhino JS globals/modules
        int[] evTimer = journal.unwindEventsAndTimers(mod.name, mod.loader);
        journal.unwindScripts(mod.name, mods.getScripts());

        // 2. Unwind UI elements (Menu buttons incl. desktopButtons, Settings categories, HUD, nested Table cells, Paused, Core.scene)
        int uiRemoved = uiTracker.unwindUi(mod, rec);

        // 2b. Restore global Mindustry/Arc hooks (Groups.*, Net packets/listeners, Commands, Vars.ui.*, Vars.*, Renderer.*, InputHandler, InputProcessors, App listeners, World, Time)
        int globalRestored = globalHooks.unwindForMod(mod.name, mod.loader);
        if(globalRestored > 0){
            evTimer[0] += globalRestored;
        }
        Seq<String> disableWarnings = new Seq<>();
        if(!globalHooks.lastTeardownWarnings().isEmpty()){
            disableWarnings.addAll(globalHooks.lastTeardownWarnings());
        }
        Seq<String> activeDependents = findEnabledDependents(mod.name);
        if(!activeDependents.isEmpty()){
            disableWarnings.add("Active dependent mod(s) still enabled: " + activeDependents.toString(", "));
        }

        // 3. Unwind modded Content & TechTree nodes + compact sequential IDs
        boolean hadModContent = contentSwapper.hasModContent(mod, rec);
        int[] contentRes = contentSwapper.unloadModContent(mod, rec);
        if(hadModContent && !hasOtherEnabledContentMods(mod)){
            int restoredStats = vanillaSnapshot.restoreMutations();
            if(restoredStats > 0){
                disableWarnings.add("Restored " + restoredStats + " mutated vanilla content stat(s).");
            }
        }

        // 4. Unwind dynamic Atlas sprites, dispose GPU textures, and restore startup sprites-override (e.g. vanilla logo)
        int spritesUnloaded = atlasPatcher.unloadModSprites(mod, rec, ModsReflect.getModsList(mods));

        // 5. Unwind I18NBundle keys & FileTree files (plus cached audio) BEFORE closing mod ZipFile handle!
        int bundlesRestored = bundlePatcher.unloadModBundles(rec);
        int treeFilesRemoved = fileTreePatcher.unloadModFiles(mod, rec);

        // 5b. Automated global state audit: surface any lingering references owned by this mod before closing ClassLoader
        Seq<String> leaks = GlobalStateAuditor.auditAndHealMod(mod.name, mod.loader, globalHooks);
        if(!leaks.isEmpty()){
            int lim = Math.min(leaks.size, 8);
            for(int i = 0; i < lim; i++){
                disableWarnings.add("Leak check: " + leaks.get(i));
            }
            if(leaks.size > lim){
                disableWarnings.add("Leak check: ... and " + (leaks.size - lim) + " more reference(s).");
            }
            Log.warn("[HotWire][Audit] Found @ lingering global reference(s) for mod '@' after teardown.", leaks.size, mod.name);
        }

        // 6. Detach ClassLoader from ModClassLoader.children, purge Mods.metas, close URLClassLoader
        boolean clClosed = classLoaderRegistry.detachAndClose(mod);

        // 7. Persist disabled state and optionally replace with an uninitialized shell LoadedMod
        if(Core.settings != null){
            Core.settings.put("mod-" + mod.name + "-enabled", false);
        }

        Seq<LoadedMod> modsList = ModsReflect.getModsList(mods);
        int idx = modsList.indexOf(mod, true);
        Fi sourceFile = mod.file;
        closeZipHandle(mod);
        try{
            mod.dispose();
        }catch(Throwable ignored){
        }

        if(idx >= 0){
            modsList.remove(idx);
            if(createDisabledShell && sourceFile != null && sourceFile.exists()){
                try{
                    LoadedMod shell = ModsReflect.loadModGuarded(mods, sourceFile, false, false);
                    shell.state = ModState.disabled;
                    modsList.insert(idx, shell);
                    if(!Vars.headless && Core.atlas != null){
                        ModsReflect.loadIcon(mods, shell);
                    }
                }catch(Throwable t){
                    mod.iconTexture = null;
                    mod.state = ModState.disabled;
                    modsList.insert(idx, mod);
                }
            }
        }else{
            mod.state = ModState.disabled;
        }

        ModsReflect.getNewImports(mods).remove(mod, true);
        ModsReflect.invalidateOrderedMods(mods);
        modsList.each(m -> ModsReflect.updateDependencies(mods, m));
        ModsReflect.sortMods(mods);
        ModsReflect.setRequiresReload(mods, false);

        if(wasEnabled){
            pushUndo(modName, true);
        }

        HotOperationResult.Builder resB = HotOperationResult.ok("DISABLE", modName)
            .durationMs(System.currentTimeMillis() - start)
            .events(evTimer[0])
            .timers(evTimer[1])
            .ui(uiRemoved)
            .content(contentRes[0])
            .techNodes(contentRes[1])
            .sprites(spritesUnloaded)
            .bundles(bundlesRestored)
            .treeFiles(treeFilesRemoved)
            .classLoaderClosed(clClosed)
            .worldReloadRecommended(contentRes[2] == 1);
        disableWarnings.each(resB::warn);
        HotOperationResult res = resB.build();
        recordHistory(res);
        return res;
    }

    /**
     * Atomically reloads an installed mod from disk (used manually or by Dev Mode FileWatcher).
     */
    public HotOperationResult hotReload(String modName){
        long start = System.currentTimeMillis();
        if(SELF_MOD_NAME.equals(modName)){
            HotOperationResult r = HotOperationResult.fail("RELOAD", modName, "Cannot hot-reload HotWire itself.", null).build();
            recordHistory(r);
            return r;
        }

        boolean prevUndo = suppressUndoRecording;
        suppressUndoRecording = true;
        try{
            HotOperationResult disableRes = hotDisable(modName);
            if(!disableRes.success){
                return disableRes;
            }

            HotOperationResult enableRes = hotEnable(modName);
            HotOperationResult.Builder combB = (enableRes.success
                ? HotOperationResult.ok("RELOAD", modName)
                    .events(enableRes.eventsAffected)
                    .timers(enableRes.timersAffected)
                    .ui(enableRes.uiAffected)
                    .content(enableRes.contentAffected)
                    .techNodes(enableRes.techNodesAffected)
                    .sprites(enableRes.spritesAffected)
                    .bundles(enableRes.bundlesAffected)
                    .treeFiles(enableRes.treeFilesAffected)
                    .classLoaderClosed(disableRes.classLoaderClosed)
                : HotOperationResult.fail("RELOAD", modName, enableRes.errorMessage, enableRes.cause))
                .worldReloadRecommended(disableRes.worldReloadRecommended || enableRes.worldReloadRecommended)
                .durationMs(System.currentTimeMillis() - start);
            if(disableRes.warnings != null) disableRes.warnings.each(combB::warn);
            if(enableRes.warnings != null) enableRes.warnings.each(combB::warn);
            HotOperationResult combined = combB.build();
            recordHistory(combined);
            return combined;
        }finally{
            suppressUndoRecording = prevUndo;
        }
    }

    /**
     * Copies an external .jar/.zip into {@code Vars.modDirectory} and hot-loads it immediately.
     */
    public HotOperationResult hotInstall(Fi sourceArchive){
        long start = System.currentTimeMillis();
        if(sourceArchive == null || !sourceArchive.exists()){
            HotOperationResult r = HotOperationResult.fail("INSTALL", "unknown", "Archive does not exist.", null).build();
            recordHistory(r);
            return r;
        }

        // Pre-flight archive safety/integrity check (#64)
        String validationErr = ArchiveValidator.validate(sourceArchive.file());
        if(validationErr != null){
            HotOperationResult r = HotOperationResult.fail("INSTALL", sourceArchive.name(), validationErr, null)
                .durationMs(System.currentTimeMillis() - start)
                .build();
            recordHistory(r);
            return r;
        }

        String ext = sourceArchive.extension().isEmpty() ? "zip" : sourceArchive.extension();
        String baseName = sourceArchive.nameWithoutExtension().replace(':', '_').replace(' ', '_');
        String finalName = baseName;
        int count = 1;
        while(Vars.modDirectory.child(finalName + "." + ext).exists()){
            finalName = baseName + count++;
        }

        Fi dest = Vars.modDirectory.child(finalName + "." + ext);
        Fi backupFile = null;
        boolean prevWasEnabled = false;
        String prevModName = null;
        String prevFileName = null;
        try{
            sourceArchive.copyTo(dest);

            ModMeta meta = ModsReflect.peekModMeta(mods, dest);
            String modName = meta.name.toLowerCase(Locale.ROOT).replace(' ', '-');
            if(SELF_MOD_NAME.equals(modName)){
                dest.delete();
                HotOperationResult fail = HotOperationResult.fail("INSTALL", modName,
                    "Cannot overwrite running HotWire mod via live install.", null)
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
                recordHistory(fail);
                return fail;
            }
            LoadedMod existing = findMod(modName);
            if(existing != null){
                prevModName = existing.name;
                prevWasEnabled = existing.enabled();
                if(existing.file != null && existing.file.exists() && !existing.file.isDirectory()){
                    Fi tmpDir = Vars.tmpDirectory != null ? Vars.tmpDirectory : Vars.modDirectory.child(".hotwire-tmp");
                    tmpDir.mkdirs();
                    prevFileName = existing.file.name();
                    backupFile = tmpDir.child("hw-backup-" + System.currentTimeMillis() + "-" + prevFileName);
                    existing.file.copyTo(backupFile);
                }
                HotOperationResult rmRes = hotRemove(existing.name);
                if(!rmRes.success){
                    dest.delete();
                    if(backupFile != null) backupFile.delete();
                    HotOperationResult fail = HotOperationResult.fail("INSTALL", modName,
                        "Failed removing existing mod '" + existing.name + "' before install: " + rmRes.errorMessage, rmRes.cause)
                        .durationMs(System.currentTimeMillis() - start)
                        .build();
                    recordHistory(fail);
                    return fail;
                }
            }

            LoadedMod shell = ModsReflect.loadModGuarded(mods, dest, false, false);
            shell.state = ModState.disabled;
            ModsReflect.getModsList(mods).add(shell);
            ModsReflect.invalidateOrderedMods(mods);
            ModsReflect.sortMods(mods);

            HotOperationResult enableRes = hotEnable(shell.name);
            if(!enableRes.success){
                LoadedMod failedMod = findMod(shell.name);
                if(failedMod != null){
                    ModsReflect.getModsList(mods).remove(failedMod, true);
                    classLoaderRegistry.detachAndClose(failedMod);
                    closeZipHandle(failedMod);
                    failedMod.dispose();
                }
                dest.delete();
                String rollbackNote = "";
                if(backupFile != null && backupFile.exists()){
                    rollbackNote = restoreBackupArchive(backupFile, prevFileName, prevModName, prevWasEnabled);
                }
                ModsReflect.setRequiresReload(mods, false);
                HotOperationResult fail = HotOperationResult.fail("INSTALL", shell.name, enableRes.errorMessage + rollbackNote, enableRes.cause)
                    .durationMs(System.currentTimeMillis() - start)
                    .build();
                recordHistory(fail);
                return fail;
            }
            if(backupFile != null) backupFile.delete();

            Events.fire(Trigger.importMod);
            HotOperationResult.Builder ok = HotOperationResult.ok("INSTALL", shell.name)
                .durationMs(System.currentTimeMillis() - start)
                .events(enableRes.eventsAffected)
                .timers(enableRes.timersAffected)
                .ui(enableRes.uiAffected)
                .content(enableRes.contentAffected)
                .techNodes(enableRes.techNodesAffected)
                .sprites(enableRes.spritesAffected)
                .bundles(enableRes.bundlesAffected)
                .treeFiles(enableRes.treeFilesAffected)
                .worldReloadRecommended(enableRes.worldReloadRecommended);
            enableRes.warnings.each(ok::warn);
            HotOperationResult res = ok.build();
            recordHistory(res);
            return res;
        }catch(Throwable t){
            dest.delete();
            String rollbackNote = "";
            if(backupFile != null && backupFile.exists()){
                rollbackNote = restoreBackupArchive(backupFile, prevFileName, prevModName, prevWasEnabled);
            }
            HotOperationResult fail = HotOperationResult.fail("INSTALL", sourceArchive.name(), t.getMessage() + rollbackNote, t)
                .durationMs(System.currentTimeMillis() - start)
                .build();
            recordHistory(fail);
            return fail;
        }
    }

    private String restoreBackupArchive(Fi backupFile, String origFileName, String prevModName, boolean prevWasEnabled){
        try{
            Fi restoreTarget = Vars.modDirectory.child(origFileName != null ? origFileName : backupFile.name());
            backupFile.copyTo(restoreTarget);
            LoadedMod restoredShell = ModsReflect.loadModGuarded(mods, restoreTarget, false, false);
            restoredShell.state = ModState.disabled;
            ModsReflect.getModsList(mods).add(restoredShell);
            ModsReflect.invalidateOrderedMods(mods);
            ModsReflect.sortMods(mods);
            if(!Vars.headless && Core.atlas != null){
                ModsReflect.loadIcon(mods, restoredShell);
            }
            if(prevWasEnabled && prevModName != null){
                hotEnable(prevModName);
            }
            Log.warn("[HotWire] Rolled back previous working archive '@' for mod '@'.", restoreTarget.name(), prevModName);
            return " (rolled back previous version)";
        }catch(Throwable rt){
            Log.err("[HotWire] Failed rolling back backup archive for '" + prevModName + "'", rt);
            return " (rollback FAILED: " + rt.getMessage() + ")";
        }finally{
            backupFile.delete();
        }
    }

    /**
     * Hot-unloads a mod and deletes its archive from {@code Vars.modDirectory} without restarting.
     */
    public HotOperationResult hotRemove(String modName){
        long start = System.currentTimeMillis();
        if(SELF_MOD_NAME.equals(modName)){
            LoadedMod self = findMod(modName);
            if(Core.settings != null){
                Core.settings.put("mod-" + modName + "-enabled", false);
            }
            boolean deleted = false;
            if(self != null){
                self.state = ModState.disabled;
                if(self.file != null && self.file.exists()){
                    try{
                        deleted = self.file.isDirectory() ? self.file.deleteDirectory() : self.file.delete();
                    }catch(Throwable ignored){
                        deleted = false;
                    }
                    if(!deleted){
                        try{ self.file.file().deleteOnExit(); }catch(Throwable ignored){}
                    }
                }
                ModsReflect.getModsList(mods).remove(self, true);
                ModsReflect.invalidateOrderedMods(mods);
                ModsReflect.sortMods(mods);
            }
            if(mods instanceof HotwireModsProxy proxy) proxy.markSelfPendingRestart();
            HotOperationResult r = HotOperationResult.ok("REMOVE", modName)
                .durationMs(System.currentTimeMillis() - start)
                .warn(deleted
                    ? "Removed. Restart Mindustry to finish unloading Live Mod Manager."
                    : "Scheduled for deletion on exit. Restart Mindustry to finish unloading.")
                .build();
            recordHistory(r);
            return r;
        }

        LoadedMod mod = findMod(modName);
        if(mod == null){
            HotOperationResult r = HotOperationResult.fail("REMOVE", modName, "Mod not found: " + modName, null).build();
            recordHistory(r);
            return r;
        }

        devWatcher.unwatch(modName);
        Fi fileToDelete = mod.file;

        boolean prevUndo = suppressUndoRecording;
        suppressUndoRecording = true;
        HotOperationResult disableRes;
        try{
            disableRes = hotDisableInternal(modName, false);
        }finally{
            suppressUndoRecording = prevUndo;
        }
        if(!disableRes.success){
            return disableRes;
        }

        LoadedMod remaining = findMod(modName);
        if(remaining != null){
            classLoaderRegistry.detachAndClose(remaining);
            closeZipHandle(remaining);
            try{
                remaining.dispose();
            }catch(Throwable ignored){
            }
            ModsReflect.getModsList(mods).remove(remaining, true);
            ModsReflect.getNewImports(mods).remove(remaining, true);
        }

        boolean deleted = true;
        if(fileToDelete != null && fileToDelete.exists()){
            deleted = fileToDelete.isDirectory() ? fileToDelete.deleteDirectory() : fileToDelete.delete();
        }

        journal.removeRecord(modName);
        crashGuard.clearFault(modName);
        ModsReflect.invalidateOrderedMods(mods);
        ModsReflect.sortMods(mods);
        ModsReflect.setRequiresReload(mods, false);

        if(!deleted){
            HotOperationResult fail = HotOperationResult.fail("REMOVE", modName, "Unloaded in memory, but OS kept file lock on " + fileToDelete, null)
                .durationMs(System.currentTimeMillis() - start)
                .build();
            recordHistory(fail);
            return fail;
        }

        HotOperationResult ok = HotOperationResult.ok("REMOVE", modName)
            .durationMs(System.currentTimeMillis() - start)
            .events(disableRes.eventsAffected)
            .timers(disableRes.timersAffected)
            .ui(disableRes.uiAffected)
            .content(disableRes.contentAffected)
            .techNodes(disableRes.techNodesAffected)
            .sprites(disableRes.spritesAffected)
            .bundles(disableRes.bundlesAffected)
            .treeFiles(disableRes.treeFilesAffected)
            .classLoaderClosed(disableRes.classLoaderClosed)
            .worldReloadRecommended(disableRes.worldReloadRecommended)
            .build();
        recordHistory(ok);
        return ok;
    }
}
