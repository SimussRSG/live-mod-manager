package hotwire.core;

import arc.*;
import arc.func.*;
import arc.input.*;
import arc.scene.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ai.*;
import mindustry.core.*;
import mindustry.entities.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.input.*;
import mindustry.maps.Map;
import mindustry.mod.Mods.*;
import mindustry.net.*;
import mindustry.ui.fragments.*;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Restores global Mindustry / Arc engine hooks that Java or JS mods can overwrite or inject:
 * <ul>
 *   <li>{@link Groups} static {@link EntityGroup} fields (e.g. Helium replacing {@code Groups.build}
 *       with {@code TargetGroup$apply$new$1}, causing {@code NoClassDefFoundError} on multiplayer join).</li>
 *   <li>{@link Net} static {@code packetProvs}/{@code packetClasses}/{@code packetToId} and
 *       instance {@code clientListeners}/{@code serverListeners} (e.g. Mindustry Tool replacing
 *       {@code SendMessageCallPacket} or Claj/New Horizon registering packet handlers).</li>
 *   <li>{@link Control#input} ({@link InputHandler}) replaced via {@code Vars.control.setInput(...)}.</li>
 *   <li>{@link Core#input} custom {@link InputProcessor}s.</li>
 *   <li>{@link Core#app} custom {@link ApplicationListener}s.</li>
 *   <li>{@link Renderer#envRenderers}, {@link Renderer#customBackgrounds}, and {@link World#customMapLoaders}.</li>
 *   <li>{@link Time#setDeltaProvider(Floatp)}.</li>
 * </ul>
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class GlobalHooksRestorer{

    private static final class GroupSpec{
        final String fieldName;
        final Field field;
        final Class<?> entityType;
        final boolean spatial;
        final boolean mapping;

        GroupSpec(String fieldName, Class<?> entityType, boolean spatial, boolean mapping){
            this.fieldName = fieldName;
            this.field = optField(Groups.class, fieldName);
            this.entityType = entityType;
            this.spatial = spatial;
            this.mapping = mapping;
        }
    }

    private static final Field fNetPacketProvs = optField(Net.class, "packetProvs");
    private static final Field fNetPacketClasses = optField(Net.class, "packetClasses");
    private static final Field fNetPacketToId = optField(Net.class, "packetToId");
    private static final Field fNetClientListeners = optField(Net.class, "clientListeners");
    private static final Field fNetServerListeners = optField(Net.class, "serverListeners");
    private static final Field fNetServerCustomPacketHandlers = optField(NetServer.class, "customPacketHandlers");
    private static final Field fNetServerCustomBinaryPacketHandlers = optField(NetServer.class, "customBinaryPacketHandlers");
    private static final Field fNetServerLogicClientDataHandlers = optField(NetServer.class, "logicClientDataHandlers");
    private static final Field fWorldCustomMapLoaders = optField(World.class, "customMapLoaders");
    private static final Field fEntityGroupArray = optField(EntityGroup.class, "array");
    private static final Field fEntityGroupMap = optField(EntityGroup.class, "map");
    private static final Field fEntityGroupIndexer = optField(EntityGroup.class, "indexer");
    private static final Field fEntityGroupTimeRuns = optField(EntityGroup.class, "timeRuns");
    private static final Field fTaskQueueRunnables = optField(TaskQueue.class, "runnables");
    private static final Field fTaskQueueExecuted = optField(TaskQueue.class, "executedRunnables");
    private static final Field fTimeDelayRunFinish = optField(Time.DelayRun.class, "finish");
    private static final Field fTimeRemoval = optField(Time.class, "removal");
    private static final Field fHttpExec = optField(Http.class, "exec");
    private static final Field fCommandHandlerCommands = optField(CommandHandler.class, "commands");
    private static final Field fCommandHandlerRunner = optField(CommandHandler.Command.class, "runner");
    private static final Field fAssetLoadQueue = optField(arc.assets.AssetManager.class, "loadQueue");
    private static final Runnable NO_OP_RUNNABLE = () -> {};
    private static final class NoOpPacket extends Packet{
        @Override public void read(arc.util.io.Reads read){}
        @Override public void write(arc.util.io.Writes write){}
    }
    private static final Packet NO_OP_PACKET = new NoOpPacket();
    private static final Prov<? extends Packet> NO_OP_PACKET_PROV = () -> NO_OP_PACKET;

    private static volatile boolean httpGuardInstalled;
    private static volatile boolean taskQueueGuardInstalled;

    private static final GroupSpec[] GROUP_SPECS = {
        new GroupSpec("all", Entityc.class, false, false),
        new GroupSpec("effect", EffectState.class, false, false),
        new GroupSpec("player", Player.class, false, true),
        new GroupSpec("bullet", Bullet.class, true, false),
        new GroupSpec("unit", Unit.class, true, true),
        new GroupSpec("build", Building.class, false, false),
        new GroupSpec("sync", Syncc.class, false, true),
        new GroupSpec("draw", Drawc.class, false, false),
        new GroupSpec("weather", WeatherState.class, false, false),
        new GroupSpec("powerGraph", PowerGraphUpdaterc.class, false, false)
    };

    private Seq<Prov<? extends Packet>> baselinePacketProvs;
    private Seq<Class<? extends Packet>> baselinePacketClasses;
    private final java.util.Map<Class<?>, Cons> baselineClientListeners = new IdentityHashMap<>();
    private final java.util.Map<Class<?>, Cons2<NetConnection, Object>> baselineServerListeners = new IdentityHashMap<>();
    private final java.util.Map<String, EntityIndexer> baselineGroupIndexers = new HashMap<>();
    private final java.util.Map<Field, Object> baselineUiFields = new HashMap<>();
    private Object baselineSchematics;
    private Object baselineSpawner;
    private NetServer.InvalidCommandHandler baselineInvalidHandler;
    private int baselineMaxSchematicSize = 64;
    private boolean baselineMobile;
    private boolean baselineTestMobile;
    private float baselineMinZoom = 1.5f;
    private float baselineMaxZoom = 6.0f;
    private float baselineMinZoomInGame = 0.5f;
    private float baselineMaxZoomInGame = 6.0f;
    private Boolp baselineConsoleVisibility;
    private boolean baselineHudShown = true;
    private final java.util.Map<String, java.util.Set<String>> primitiveMutationsByMod = new HashMap<>();
    private final java.util.Map<String, PreModSnapshot> preModSnapshots = new HashMap<>();
    private final Seq<String> lastTeardownWarnings = new Seq<>();
    private final RegistryRestorer registryRestorer = new RegistryRestorer();
    private boolean baselineCaptured;

    public RegistryRestorer registryRestorer(){
        return registryRestorer;
    }

    private static final class PreModSnapshot{
        int maxSchematicSize;
        boolean mobile;
        boolean testMobile;
        float minZoom;
        float maxZoom;
        float minZoomInGame;
        float maxZoomInGame;
        boolean hudShown;
    }

    public Seq<String> lastTeardownWarnings(){
        return lastTeardownWarnings;
    }

    private void warnTeardown(String msg, Throwable t){
        String full = t != null ? (msg + ": " + t.getClass().getSimpleName() + (t.getMessage() != null ? " " + t.getMessage() : "")) : msg;
        lastTeardownWarnings.add(full);
        Log.warn("[HotWire][Teardown] @", full);
    }

    /**
     * Installs a non-destructive guard wrapper around {@link Http#exec} so async HTTP callbacks
     * from unloaded or quarantined mods are skipped safely and never crash Arc's HTTP worker thread.
     */
    public static boolean installHttpGuard(CrashGuard crashGuard){
        if(httpGuardInstalled || fHttpExec == null) return httpGuardInstalled;
        try{
            ExecutorService orig = (ExecutorService)fHttpExec.get(null);
            if(orig == null || orig instanceof GuardedHttpExecutorService){
                httpGuardInstalled = orig instanceof GuardedHttpExecutorService;
                return httpGuardInstalled;
            }
            fHttpExec.set(null, new GuardedHttpExecutorService(orig, crashGuard));
            httpGuardInstalled = true;
            Log.info("[HotWire] Installed Http.exec callback guard (protects async HTTP threads from unloaded mods).");
            return true;
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed installing Http.exec guard: @", t.getMessage());
            return false;
        }
    }

    private static final class GuardedHttpExecutorService extends AbstractExecutorService{
        private final ExecutorService delegate;
        private final CrashGuard crashGuard;

        GuardedHttpExecutorService(ExecutorService delegate, CrashGuard crashGuard){
            this.delegate = delegate;
            this.crashGuard = crashGuard;
        }

        private Runnable wrap(Runnable task){
            if(task == null) return null;
            return () -> {
                LoadedMod owner = null;
                try{
                    if(Vars.mods != null){
                        owner = ModOwnershipResolver.resolveOwner(task, Vars.mods.getMods());
                    }
                    if(owner != null){
                        if(!owner.enabled() || (crashGuard != null && crashGuard.isQuarantined(owner.name))){
                            Log.warn("[HotWire][HttpGuard] Skipped async HTTP callback for unloaded/quarantined mod '@'.", owner.name);
                            return;
                        }
                    }
                }catch(Throwable ignored){
                }
                try{
                    task.run();
                }catch(NoClassDefFoundError | ExceptionInInitializerError err){
                    String name = owner != null ? owner.name : "unknown";
                    Log.warn("[HotWire][HttpGuard] Suppressed unloaded-class error in HTTP callback (mod='@'): @", name, err.getMessage());
                }catch(Throwable t){
                    if(owner != null && crashGuard != null){
                        crashGuard.recordFault(owner.name, "httpCallback", t);
                    }else{
                        Log.err("[HotWire][HttpGuard] Async HTTP callback threw", t);
                    }
                }
            };
        }

        @Override public void execute(Runnable command){ delegate.execute(wrap(command)); }
        @Override public void shutdown(){ delegate.shutdown(); }
        @Override public List<Runnable> shutdownNow(){ return delegate.shutdownNow(); }
        @Override public boolean isShutdown(){ return delegate.isShutdown(); }
        @Override public boolean isTerminated(){ return delegate.isTerminated(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException{ return delegate.awaitTermination(timeout, unit); }
    }

    private static Field optField(Class<?> cls, String name){
        try{
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }catch(Throwable ignored){
            return null;
        }
    }

    /**
     * Captures vanilla {@link Net} packet providers and listeners before mods alphabetically
     * after HotWire run {@code init()} or {@code ClientLoadEvent}.
     */
    public void captureBaseline(){
        if(baselineCaptured) return;
        baselineCaptured = true;
        // Capture vanilla EntityGroup indexers (even if a mod subclassed Groups.*, its super field holds vanilla's indexer)
        if(fEntityGroupIndexer != null){
            for(GroupSpec spec : GROUP_SPECS){
                if(spec.field == null) continue;
                try{
                    Object g = spec.field.get(null);
                    if(g instanceof EntityGroup<?> eg){
                        Object idx = fEntityGroupIndexer.get(eg);
                        if(idx instanceof EntityIndexer ei && ei.getClass().getClassLoader() == Groups.class.getClassLoader()){
                            baselineGroupIndexers.put(spec.fieldName, ei);
                        }
                    }
                }catch(Throwable ignored){
                }
            }
        }
        // Capture vanilla Globals (schematics, spawner, primitive defaults) & Renderer zoom defaults
        baselineMaxSchematicSize = Vars.maxSchematicSize > 0 ? Vars.maxSchematicSize : 64;
        baselineMobile = Vars.mobile;
        baselineTestMobile = Vars.testMobile;
        if(Vars.schematics != null && isVanillaClass(Vars.schematics)){
            baselineSchematics = Vars.schematics;
        }
        if(Vars.spawner != null && isVanillaClass(Vars.spawner)){
            baselineSpawner = Vars.spawner;
        }
        if(Vars.netServer != null && Vars.netServer.invalidHandler != null && isVanillaClass(Vars.netServer.invalidHandler)){
            baselineInvalidHandler = Vars.netServer.invalidHandler;
        }
        if(Vars.renderer != null){
            baselineMinZoom = Vars.renderer.minZoom;
            baselineMaxZoom = Vars.renderer.maxZoom;
            baselineMinZoomInGame = Vars.renderer.minZoomInGame;
            baselineMaxZoomInGame = Vars.renderer.maxZoomInGame;
        }
        captureUiBaseline();
        registryRestorer.captureBaseline();

        // Capture vanilla Net packet providers and listeners
        try{
            if(fNetPacketProvs != null && fNetPacketClasses != null){
                Seq<Prov<? extends Packet>> provs = (Seq<Prov<? extends Packet>>)fNetPacketProvs.get(null);
                Seq<Class<? extends Packet>> classes = (Seq<Class<? extends Packet>>)fNetPacketClasses.get(null);
                if(provs != null && classes != null){
                    baselinePacketProvs = provs.copy();
                    baselinePacketClasses = classes.copy();
                }
            }
        }catch(Throwable t){
            warnTeardown("Failed capturing Net packet baseline", t);
        }
        try{
            if(Vars.net != null){
                if(fNetClientListeners != null){
                    ObjectMap<Class<?>, Cons> cl = (ObjectMap<Class<?>, Cons>)fNetClientListeners.get(Vars.net);
                    if(cl != null){
                        for(var e : cl.entries()){
                            if(e.key != null && e.value != null){
                                baselineClientListeners.put(e.key, e.value);
                            }
                        }
                    }
                }
                if(fNetServerListeners != null){
                    ObjectMap<Class<?>, Cons2<NetConnection, Object>> sl = (ObjectMap<Class<?>, Cons2<NetConnection, Object>>)fNetServerListeners.get(Vars.net);
                    if(sl != null){
                        for(var e : sl.entries()){
                            if(e.key != null && e.value != null){
                                baselineServerListeners.put(e.key, e.value);
                            }
                        }
                    }
                }
            }
        }catch(Throwable t){
            warnTeardown("Failed capturing Net listener baseline", t);
        }
    }

    private static boolean isVanillaClass(Object obj){
        return obj != null && obj.getClass().getClassLoader() == Vars.class.getClassLoader();
    }

    private static boolean isUiComponentField(Class<?> ft){
        return Element.class.isAssignableFrom(ft)
            || ft.getName().startsWith("mindustry.ui.fragments.")
            || ft.getName().startsWith("mindustry.ui.dialogs.");
    }

    private void captureUiBaseline(){
        if(Vars.ui == null) return;
        for(Field f : UI.class.getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers())) continue;
            Class<?> ft = f.getType();
            if(!isUiComponentField(ft)) continue;
            try{
                f.setAccessible(true);
                Object val = f.get(Vars.ui);
                if(val != null && isVanillaClass(val)){
                    baselineUiFields.putIfAbsent(f, val);
                }
            }catch(Throwable t){
                warnTeardown("Failed capturing UI baseline field " + f.getName(), t);
            }
        }
        if(Vars.ui.consolefrag != null && Vars.ui.consolefrag.visibility != null && isVanillaClass(Vars.ui.consolefrag.visibility)){
            baselineConsoleVisibility = Vars.ui.consolefrag.visibility;
        }
        if(Vars.ui.hudfrag != null){
            baselineHudShown = Vars.ui.hudfrag.shown;
        }
    }

    public void capturePreModSnapshot(String modName){
        if(modName == null) return;
        PreModSnapshot snap = new PreModSnapshot();
        snap.maxSchematicSize = Vars.maxSchematicSize;
        snap.mobile = Vars.mobile;
        snap.testMobile = Vars.testMobile;
        if(Vars.renderer != null){
            snap.minZoom = Vars.renderer.minZoom;
            snap.maxZoom = Vars.renderer.maxZoom;
            snap.minZoomInGame = Vars.renderer.minZoomInGame;
            snap.maxZoomInGame = Vars.renderer.maxZoomInGame;
        }
        if(Vars.ui != null && Vars.ui.hudfrag != null){
            snap.hudShown = Vars.ui.hudfrag.shown;
        }
        preModSnapshots.put(modName, snap);
        registryRestorer.capturePreModSnapshot(modName);
    }

    public void commitPostModSnapshot(String modName){
        registryRestorer.commitPostModSnapshot(modName);
        PreModSnapshot snap = preModSnapshots.remove(modName);
        if(snap == null || modName == null) return;
        java.util.Set<String> mutated = primitiveMutationsByMod.computeIfAbsent(modName, k -> new HashSet<>());
        if(Vars.maxSchematicSize != snap.maxSchematicSize) mutated.add("maxSchematicSize");
        if(Vars.mobile != snap.mobile) mutated.add("mobile");
        if(Vars.testMobile != snap.testMobile) mutated.add("testMobile");
        if(Vars.renderer != null){
            if(Vars.renderer.minZoom != snap.minZoom) mutated.add("minZoom");
            if(Vars.renderer.maxZoom != snap.maxZoom) mutated.add("maxZoom");
            if(Vars.renderer.minZoomInGame != snap.minZoomInGame) mutated.add("minZoomInGame");
            if(Vars.renderer.maxZoomInGame != snap.maxZoomInGame) mutated.add("maxZoomInGame");
        }
        if(Vars.ui != null && Vars.ui.hudfrag != null && Vars.ui.hudfrag.shown != snap.hudShown){
            mutated.add("hudShown");
        }
    }

    /**
     * Restores any global hook belonging to {@code modName} / {@code modLoader}.
     * Returns the total number of global hooks restored/removed.
     */
    public int unwindForMod(String modName, ClassLoader modLoader){
        lastTeardownWarnings.clear();
        if(modName == null && modLoader == null) return 0;
        int restored = 0;

        restored += restoreGroups(modName, modLoader);
        restored += restoreNetPackets(modName, modLoader);
        restored += restoreNetListeners(modName, modLoader);
        restored += restoreNetServerHandlers(modName, modLoader);
        restored += removeAdminFilters(modName, modLoader);
        restored += removeAsyncProcesses(modName, modLoader);
        restored += removeCommands(modName, modLoader);
        restored += restoreUiFields(modName, modLoader);
        restored += restoreVarsAndRendererGlobals(modName, modLoader);
        restored += restoreInputHandler(modName, modLoader);
        restored += removeInputProcessors(modName, modLoader);
        restored += removeAppListeners(modName, modLoader);
        restored += removePendingAppRunnables(modName, modLoader);
        restored += removePendingTimeRuns(modName, modLoader);
        restored += restoreRendererHooks(modName, modLoader);
        restored += restoreWorldMapLoaders(modName, modLoader);
        restored += restoreTimeDeltaProvider(modName, modLoader);
        restored += registryRestorer.unwindForMod(modName, modLoader);

        return restored;
    }

    private int restoreUiFields(String modName, ClassLoader modLoader){
        if(Vars.ui == null) return 0;
        int count = 0;
        for(Field f : UI.class.getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers())) continue;
            Class<?> ft = f.getType();
            if(!isUiComponentField(ft)) continue;
            try{
                f.setAccessible(true);
                Object cur = f.get(Vars.ui);
                if(cur == null || !isOwned(cur, modName, modLoader)) continue;
                Object base = baselineUiFields.get(f);
                if(base == null && !Vars.headless){
                    // Fallback if a mod loaded alphabetically before HotWire replaced the field at startup
                    try{
                        Constructor<?> ctor = ft.getDeclaredConstructor();
                        ctor.setAccessible(true);
                        base = ctor.newInstance();
                    }catch(Throwable ctorErr){
                        warnTeardown("No vanilla fallback ctor for Vars.ui." + f.getName(), ctorErr);
                    }
                }
                if(base != null){
                    if(cur instanceof arc.scene.ui.Dialog d && d.isShown()){
                        try{ d.clearActions(); d.hide(null); }catch(Throwable t){ warnTeardown("Failed hiding replaced Vars.ui." + f.getName(), t); }
                    }
                    f.set(Vars.ui, base);
                    count++;
                    Log.info("[HotWire] Restored vanilla Vars.ui.@ (was @) after unloading '@'.",
                        f.getName(), cur.getClass().getName(), modName);
                }
            }catch(Throwable t){
                warnTeardown("Failed restoring Vars.ui." + f.getName(), t);
            }
        }
        if(Vars.ui.consolefrag != null && Vars.ui.consolefrag.visibility != null
            && isOwned(Vars.ui.consolefrag.visibility, modName, modLoader)){
            Vars.ui.consolefrag.visibility = baselineConsoleVisibility != null ? baselineConsoleVisibility : () -> true;
            count++;
            Log.info("[HotWire] Restored vanilla ConsoleFragment.visibility after unloading '@'.", modName);
        }
        return count;
    }

    private int restoreVarsAndRendererGlobals(String modName, ClassLoader modLoader){
        int count = 0;
        if(Vars.schematics != null && isOwned(Vars.schematics, modName, modLoader)){
            Object oldSchem = Vars.schematics;
            if(Core.assets != null){
                try{
                    String assetKey = oldSchem.getClass().getSimpleName();
                    if(Core.assets.isLoaded(assetKey)) Core.assets.unload(assetKey);
                }catch(Throwable t){
                    warnTeardown("Failed unloading mod Schematics asset", t);
                }
            }
            Object replacement = baselineSchematics != null ? baselineSchematics : safeNewInstance(Schematics.class, "Vars.schematics");
            if(replacement instanceof Schematics s){
                Vars.schematics = s;
                count++;
                Log.info("[HotWire] Restored vanilla Vars.schematics after unloading '@'.", modName);
            }
        }
        if(Core.assets != null && fAssetLoadQueue != null && modLoader != null){
            try{
                synchronized(Core.assets){
                    @SuppressWarnings("unchecked")
                    Seq<arc.assets.AssetDescriptor> queue = (Seq<arc.assets.AssetDescriptor>)fAssetLoadQueue.get(Core.assets);
                    if(queue != null){
                        for(int i = queue.size - 1; i >= 0; i--){
                            arc.assets.AssetDescriptor d = queue.get(i);
                            if(d != null && d.type != null && d.type.getClassLoader() == modLoader){
                                queue.remove(i);
                                count++;
                            }
                        }
                    }
                }
            }catch(Throwable t){
                warnTeardown("Failed purging Core.assets.loadQueue", t);
            }
        }
        if(Vars.spawner != null && isOwned(Vars.spawner, modName, modLoader)){
            Object replacement = baselineSpawner != null ? baselineSpawner : safeNewInstance(WaveSpawner.class, "Vars.spawner");
            if(replacement instanceof WaveSpawner ws){
                Vars.spawner = ws;
                count++;
                Log.info("[HotWire] Restored vanilla Vars.spawner after unloading '@'.", modName);
            }
        }
        java.util.Set<String> mutated = primitiveMutationsByMod.remove(modName);
        if(mutated != null && !mutated.isEmpty()){
            if(mutated.contains("maxSchematicSize")){
                Vars.maxSchematicSize = baselineMaxSchematicSize;
                count++;
            }
            if(mutated.contains("mobile")){
                Vars.mobile = baselineMobile;
                count++;
            }
            if(mutated.contains("testMobile")){
                Vars.testMobile = baselineTestMobile;
                count++;
            }
            if(Vars.renderer != null){
                if(mutated.contains("minZoom")){ Vars.renderer.minZoom = baselineMinZoom; count++; }
                if(mutated.contains("maxZoom")){ Vars.renderer.maxZoom = baselineMaxZoom; count++; }
                if(mutated.contains("minZoomInGame")){ Vars.renderer.minZoomInGame = baselineMinZoomInGame; count++; }
                if(mutated.contains("maxZoomInGame")){ Vars.renderer.maxZoomInGame = baselineMaxZoomInGame; count++; }
            }
            if(mutated.contains("hudShown") && Vars.ui != null && Vars.ui.hudfrag != null){
                Vars.ui.hudfrag.shown = baselineHudShown;
                count++;
            }
            if(count > 0){
                Log.info("[HotWire] Restored global/renderer primitive defaults @ after unloading '@'.", mutated, modName);
            }
        }
        return count;
    }

    private Object safeNewInstance(Class<?> cls, String label){
        try{
            Constructor<?> c = cls.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        }catch(Throwable t){
            warnTeardown("Failed instantiating vanilla fallback for " + label, t);
            return null;
        }
    }

    /**
     * Removes commands owned by {@code modName}/{@code modLoader} from any {@link CommandHandler}
     * on {@link Vars#netServer} / {@link Vars#netClient} (fixes {@code new-horizon} / {@code scheme-size} commands).
     */
    public int removeCommands(String modName, ClassLoader modLoader){
        int removed = 0;
        if(Vars.netServer != null){
            removed += removeCommandsFromHandler(Vars.netServer.clientCommands, modName, modLoader);
        }
        return removed;
    }

    /**
     * Removes mod-owned handlers from {@link NetServer}'s custom packet/logic maps
     * and restores {@link NetServer#invalidHandler} to vanilla baseline if replaced.
     */
    public int restoreNetServerHandlers(String modName, ClassLoader modLoader){
        if(Vars.netServer == null) return 0;
        int count = 0;
        count += removeHandlerMapEntries(fNetServerCustomPacketHandlers, Vars.netServer, modName, modLoader);
        count += removeHandlerMapEntries(fNetServerCustomBinaryPacketHandlers, Vars.netServer, modName, modLoader);
        count += removeHandlerMapEntries(fNetServerLogicClientDataHandlers, Vars.netServer, modName, modLoader);
        if(Vars.netServer.invalidHandler != null && isOwned(Vars.netServer.invalidHandler, modName, modLoader)){
            Vars.netServer.invalidHandler = baselineInvalidHandler;
            count++;
            Log.info("[HotWire] Restored Vars.netServer.invalidHandler after unloading '@'.", modName);
        }
        return count;
    }

    private static int removeHandlerMapEntries(Field field, Object owner, String modName, ClassLoader modLoader){
        if(field == null || owner == null) return 0;
        int removed = 0;
        try{
            ObjectMap<String, Seq<?>> map = (ObjectMap<String, Seq<?>>)field.get(owner);
            if(map == null || map.isEmpty()) return 0;
            Seq<String> emptyKeys = new Seq<>();
            for(var e : map.entries()){
                Seq<?> seq = e.value;
                if(seq == null) continue;
                for(int i = seq.size - 1; i >= 0; i--){
                    Object item = seq.get(i);
                    if(item != null && isOwned(item, modName, modLoader)){
                        seq.remove(i);
                        removed++;
                    }
                }
                if(seq.isEmpty()) emptyKeys.add(e.key);
            }
            for(int i = 0; i < emptyKeys.size; i++){
                map.remove(emptyKeys.get(i));
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed unwinding NetServer handler map @: @", field.getName(), t.getMessage());
        }
        return removed;
    }

    /**
     * Removes mod-owned {@code chatFilters} and {@code actionFilters} from {@link Vars#netServer}.
     */
    public int removeAdminFilters(String modName, ClassLoader modLoader){
        if(Vars.netServer == null || Vars.netServer.admins == null) return 0;
        int removed = 0;
        try{
            Seq<?> chat = Vars.netServer.admins.chatFilters;
            if(chat != null){
                for(int i = chat.size - 1; i >= 0; i--){
                    if(isOwned(chat.get(i), modName, modLoader)){
                        chat.remove(i);
                        removed++;
                    }
                }
            }
            Seq<?> action = Vars.netServer.admins.actionFilters;
            if(action != null){
                for(int i = action.size - 1; i >= 0; i--){
                    if(isOwned(action.get(i), modName, modLoader)){
                        action.remove(i);
                        removed++;
                    }
                }
            }
        }catch(Throwable t){
            warnTeardown("Failed removing Administration filters", t);
        }
        return removed;
    }

    /**
     * Resets and removes mod-owned {@link mindustry.async.AsyncProcess} entries from {@link Vars#asyncCore}.
     */
    public int removeAsyncProcesses(String modName, ClassLoader modLoader){
        if(Vars.asyncCore == null || Vars.asyncCore.processes == null) return 0;
        int removed = 0;
        try{
            Seq<mindustry.async.AsyncProcess> procs = Vars.asyncCore.processes;
            for(int i = procs.size - 1; i >= 0; i--){
                mindustry.async.AsyncProcess p = procs.get(i);
                if(p != null && isOwned(p, modName, modLoader)){
                    try{ p.reset(); }catch(Throwable ignored){}
                    procs.remove(i);
                    removed++;
                    Log.info("[HotWire] Removed AsyncProcess '@' after unloading '@'.", p.getClass().getName(), modName);
                }
            }
        }catch(Throwable t){
            warnTeardown("Failed removing AsyncCore processes", t);
        }
        return removed;
    }

    public static int removeCommandsFromHandler(CommandHandler handler, String modName, ClassLoader modLoader){
        if(handler == null || fCommandHandlerCommands == null) return 0;
        int removed = 0;
        try{
            Seq<CommandHandler.Command> list = handler.getCommandList();
            if(list == null || list.isEmpty()) return 0;
            Seq<String> toRemove = new Seq<>();
            for(int i = 0; i < list.size; i++){
                CommandHandler.Command cmd = list.get(i);
                if(cmd == null) continue;
                Object runner = fCommandHandlerRunner != null ? fCommandHandlerRunner.get(cmd) : null;
                if(runner != null && isOwned(runner, modName, modLoader)){
                    toRemove.add(cmd.text);
                }
            }
            for(int i = 0; i < toRemove.size; i++){
                handler.removeCommand(toRemove.get(i));
                removed++;
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed removing commands for '@': @", modName, t.getMessage());
        }
        return removed;
    }

    private int restoreGroups(String modName, ClassLoader modLoader){
        int count = 0;
        for(GroupSpec spec : GROUP_SPECS){
            if(spec.field == null) continue;
            try{
                Object current = spec.field.get(null);
                if(!(current instanceof EntityGroup<?> curGroup)) continue;
                if(curGroup.getClass() == EntityGroup.class) continue;
                if(!isOwned(curGroup, modName, modLoader)) continue;

                EntityIndexer vanillaIndexer = baselineGroupIndexers.get(spec.fieldName);
                if(vanillaIndexer == null && fEntityGroupIndexer != null){
                    try{
                        Object idx = fEntityGroupIndexer.get(curGroup);
                        if(idx instanceof EntityIndexer ei && ei.getClass().getClassLoader() == Groups.class.getClassLoader()){
                            vanillaIndexer = ei;
                        }
                    }catch(Throwable ignored){
                    }
                }

                EntityGroup fresh = new EntityGroup(spec.entityType, spec.spatial, spec.mapping, vanillaIndexer);
                // Migrate any live entities cleanly without invoking mod add()/remove() hooks
                if(fEntityGroupArray != null){
                    Seq<?> oldArr = (Seq<?>)fEntityGroupArray.get(curGroup);
                    Seq<Object> newArr = (Seq<Object>)fEntityGroupArray.get(fresh);
                    if(oldArr != null && newArr != null){
                        for(int i = 0; i < oldArr.size; i++){
                            Object ent = oldArr.get(i);
                            if(ent == null) continue;
                            if(ent instanceof Entityc ec && vanillaIndexer != null){
                                vanillaIndexer.change(ec, newArr.size);
                            }
                            newArr.add(ent);
                        }
                    }
                }
                if(spec.mapping && fEntityGroupMap != null){
                    IntMap<?> oldMap = (IntMap<?>)fEntityGroupMap.get(curGroup);
                    IntMap<Object> newMap = (IntMap<Object>)fEntityGroupMap.get(fresh);
                    if(oldMap != null && newMap != null){
                        newMap.putAll((IntMap)oldMap);
                    }
                }
                if(Vars.world != null){
                    try{
                        float w = Vars.world.unitWidth();
                        float h = Vars.world.unitHeight();
                        if(w > 0f && h > 0f){
                            fresh.resize(-Vars.finalWorldBounds, -Vars.finalWorldBounds,
                                w + Vars.finalWorldBounds * 2f, h + Vars.finalWorldBounds * 2f);
                        }
                    }catch(Throwable ignored){
                    }
                }

                spec.field.set(null, fresh);
                count++;
                Log.info("[HotWire] Restored vanilla Groups.@ (was @) after unloading '@'.",
                    spec.fieldName, curGroup.getClass().getName(), modName);
            }catch(Throwable t){
                Log.err("[HotWire] Failed restoring Groups." + spec.fieldName, t);
            }
        }
        return count;
    }

    private int restoreNetPackets(String modName, ClassLoader modLoader){
        if(fNetPacketProvs == null || fNetPacketClasses == null || fNetPacketToId == null) return 0;
        int count = 0;
        try{
            Seq<Prov<? extends Packet>> provs = (Seq<Prov<? extends Packet>>)fNetPacketProvs.get(null);
            Seq<Class<? extends Packet>> classes = (Seq<Class<? extends Packet>>)fNetPacketClasses.get(null);
            ObjectIntMap<Class<?>> toId = (ObjectIntMap<Class<?>>)fNetPacketToId.get(null);
            if(provs == null || classes == null || toId == null) return 0;

            for(int i = 0; i < provs.size; i++){
                Prov<? extends Packet> prov = provs.get(i);
                Class<? extends Packet> cls = i < classes.size ? classes.get(i) : null;
                boolean owned = (prov != null && isOwned(prov, modName, modLoader))
                    || (cls != null && modLoader != null && cls.getClassLoader() == modLoader);
                if(!owned) continue;

                if(baselinePacketProvs != null && i < baselinePacketProvs.size && i < baselinePacketClasses.size){
                    Prov<? extends Packet> baseProv = baselinePacketProvs.get(i);
                    Class<? extends Packet> baseCls = baselinePacketClasses.get(i);
                    if(baseProv != null && !isOwned(baseProv, modName, modLoader)){
                        if(cls != null) toId.remove(cls, -1);
                        provs.set(i, baseProv);
                        classes.set(i, baseCls);
                        toId.put(baseCls, i);
                        count++;
                        Log.info("[HotWire] Restored Net packet slot @ to vanilla @ after unloading '@'.",
                            i, baseCls.getSimpleName(), modName);
                        continue;
                    }
                }
                // Trailing/custom packet registered by this mod: replace with NO_OP provider (NEVER null!)
                // so packet scanners like Mindustry Tool's PacketReplacer cannot NPE on prov.get().
                if(cls != null) toId.remove(cls, -1);
                provs.set(i, NO_OP_PACKET_PROV);
                if(i < classes.size) classes.set(i, NoOpPacket.class);
                count++;
            }
            // Trim trailing NO_OP_PACKET_PROV slots so Net.packetProvs does not grow across cycles
            while(!provs.isEmpty() && provs.peek() == NO_OP_PACKET_PROV){
                provs.pop();
                if(classes.size > provs.size) classes.pop();
            }
        }catch(Throwable t){
            Log.err("[HotWire] Failed restoring Net packets for " + modName, t);
        }
        return count;
    }

    private int restoreNetListeners(String modName, ClassLoader modLoader){
        if(Vars.net == null) return 0;
        int count = 0;
        try{
            if(fNetClientListeners != null){
                ObjectMap<Class<?>, Cons> cl = (ObjectMap<Class<?>, Cons>)fNetClientListeners.get(Vars.net);
                if(cl != null){
                    Seq<Class<?>> keys = new Seq<>();
                    for(var e : cl.entries()){
                        if(e.value != null && isOwned(e.value, modName, modLoader)){
                            keys.add(e.key);
                        }
                    }
                    for(int i = 0; i < keys.size; i++){
                        Class<?> k = keys.get(i);
                        Cons base = baselineClientListeners.get(k);
                        if(base != null && !isOwned(base, modName, modLoader)){
                            cl.put(k, base);
                        }else{
                            cl.remove(k);
                        }
                        count++;
                    }
                }
            }
            if(fNetServerListeners != null){
                ObjectMap<Class<?>, Cons2<NetConnection, Object>> sl = (ObjectMap<Class<?>, Cons2<NetConnection, Object>>)fNetServerListeners.get(Vars.net);
                if(sl != null){
                    Seq<Class<?>> keys = new Seq<>();
                    for(var e : sl.entries()){
                        if(e.value != null && isOwned(e.value, modName, modLoader)){
                            keys.add(e.key);
                        }
                    }
                    for(int i = 0; i < keys.size; i++){
                        Class<?> k = keys.get(i);
                        Cons2<NetConnection, Object> base = baselineServerListeners.get(k);
                        if(base != null && !isOwned(base, modName, modLoader)){
                            sl.put(k, base);
                        }else{
                            sl.remove(k);
                        }
                        count++;
                    }
                }
            }
        }catch(Throwable t){
            Log.err("[HotWire] Failed restoring Net listeners for " + modName, t);
        }
        return count;
    }

    private int restoreInputHandler(String modName, ClassLoader modLoader){
        if(Vars.control == null || Vars.control.input == null) return 0;
        if(!isOwned(Vars.control.input, modName, modLoader)) return 0;
        try{
            InputHandler old = Vars.control.input;
            InputHandler vanilla = Vars.mobile ? new MobileInput() : new DesktopInput();
            Vars.control.setInput(vanilla);
            Log.info("[HotWire] Restored vanilla @ (was @) after unloading '@'.",
                vanilla.getClass().getSimpleName(), old.getClass().getName(), modName);
            return 1;
        }catch(Throwable t){
            Log.err("[HotWire] Failed restoring Vars.control.input for " + modName, t);
            return 0;
        }
    }

    private int removeInputProcessors(String modName, ClassLoader modLoader){
        if(Core.input == null) return 0;
        int count = 0;
        try{
            Seq<InputProcessor> processors = Core.input.getInputProcessors();
            if(processors == null) return 0;
            for(int i = processors.size - 1; i >= 0; i--){
                InputProcessor p = processors.get(i);
                if(p != null && isOwned(p, modName, modLoader)){
                    processors.remove(i);
                    count++;
                }
            }
        }catch(Throwable ignored){
        }
        return count;
    }

    private int removeAppListeners(String modName, ClassLoader modLoader){
        if(Core.app == null) return 0;
        int count = 0;
        try{
            Seq<ApplicationListener> listeners = Core.app.getListeners();
            if(listeners == null) return 0;
            for(int i = listeners.size - 1; i >= 0; i--){
                ApplicationListener l = listeners.get(i);
                if(l != null && isOwned(l, modName, modLoader)){
                    try{ l.dispose(); }catch(Throwable ignored){}
                    listeners.remove(i);
                    count++;
                }
            }
        }catch(Throwable ignored){
        }
        return count;
    }

    /**
     * Purges pending {@code Core.app.post(...)} runnables queued by {@code modName}/{@code modLoader}
     * from Arc's {@link TaskQueue} so they cannot execute after the mod's ClassLoader is closed
     * (fixes {@code test-utils} {@code SoundDialog.build} and {@code informatis} {@code ModMetadata} crashes).
     */
    public int removePendingAppRunnables(String modName, ClassLoader modLoader){
        if(Core.app == null || fTaskQueueRunnables == null) return 0;
        TaskQueue queue = findTaskQueue(Core.app);
        if(queue == null) return 0;
        return purgeTaskQueue(queue, modName, modLoader);
    }

    /**
     * Purges pending {@code Time.run(delay, Runnable)} delayed callbacks from {@link Time#getRuns()},
     * {@code Time.removal}, and every {@link EntityGroup}'s {@code timeRuns} queue so they cannot
     * fire after the owning mod's ClassLoader is closed (fixes {@code mi2-utilities-java}
     * {@code Mindow2.rebuild} {@code NoClassDefFoundError} crash in {@code Time.update}).
     */
    public int removePendingTimeRuns(String modName, ClassLoader modLoader){
        if(fTimeDelayRunFinish == null) return 0;
        int removed = 0;
        try{
            Seq<Time.DelayRun> runs = Time.getRuns();
            Seq<Time.DelayRun> kept = purgeDelayRunSeq(runs, modName, modLoader);
            if(kept != null){
                removed += runs.size - kept.size;
                Time.setRuns(kept);
            }
        }catch(Throwable t){
            warnTeardown("Failed purging arc.util.Time.runs", t);
        }
        try{
            if(fTimeRemoval != null){
                @SuppressWarnings("unchecked")
                Seq<Time.DelayRun> removal = (Seq<Time.DelayRun>)fTimeRemoval.get(null);
                if(removal != null){
                    for(int i = removal.size - 1; i >= 0; i--){
                        Time.DelayRun dr = removal.get(i);
                        if(dr != null && isOwnedDelayRun(dr, modName, modLoader)){
                            fTimeDelayRunFinish.set(dr, NO_OP_RUNNABLE);
                            removal.remove(i);
                            removed++;
                        }
                    }
                }
            }
        }catch(Throwable t){
            warnTeardown("Failed purging arc.util.Time.removal", t);
        }
        if(fEntityGroupTimeRuns != null){
            for(GroupSpec spec : GROUP_SPECS){
                if(spec.field == null) continue;
                try{
                    Object g = spec.field.get(null);
                    if(!(g instanceof EntityGroup<?> eg)) continue;
                    @SuppressWarnings("unchecked")
                    Seq<Time.DelayRun> egRuns = (Seq<Time.DelayRun>)fEntityGroupTimeRuns.get(eg);
                    Seq<Time.DelayRun> kept = purgeDelayRunSeq(egRuns, modName, modLoader);
                    if(kept != null){
                        removed += egRuns.size - kept.size;
                        fEntityGroupTimeRuns.set(eg, kept);
                    }
                }catch(Throwable ignored){
                }
            }
        }
        return removed;
    }

    private Seq<Time.DelayRun> purgeDelayRunSeq(Seq<Time.DelayRun> runs, String modName, ClassLoader modLoader){
        if(runs == null || runs.size == 0) return null;
        Seq<Time.DelayRun> kept = null;
        for(int i = 0; i < runs.size; i++){
            Time.DelayRun dr = runs.get(i);
            boolean owned = dr != null && isOwnedDelayRun(dr, modName, modLoader);
            if(owned){
                try{ fTimeDelayRunFinish.set(dr, NO_OP_RUNNABLE); }catch(Throwable ignored){}
                if(kept == null){
                    kept = new Seq<>(true, Math.max(0, runs.size - 1), Time.DelayRun.class);
                    for(int j = 0; j < i; j++){
                        Time.DelayRun prev = runs.get(j);
                        if(prev != null) kept.add(prev);
                    }
                }
            }else if(kept != null && dr != null){
                kept.add(dr);
            }
        }
        return kept;
    }

    private boolean isOwnedDelayRun(Time.DelayRun dr, String modName, ClassLoader modLoader){
        if(dr == null || fTimeDelayRunFinish == null) return false;
        try{
            Object finish = fTimeDelayRunFinish.get(dr);
            return finish != null && finish != NO_OP_RUNNABLE && isOwned(finish, modName, modLoader);
        }catch(Throwable ignored){
            return false;
        }
    }

    public static int purgeTaskQueue(TaskQueue queue, String modName, ClassLoader modLoader){
        if(queue == null || fTaskQueueRunnables == null) return 0;
        int removed = 0;
        try{
            Seq<Runnable> pending = (Seq<Runnable>)fTaskQueueRunnables.get(queue);
            if(pending != null){
                synchronized(pending){
                    for(int i = pending.size - 1; i >= 0; i--){
                        Runnable r = pending.get(i);
                        if(r != null && isOwned(r, modName, modLoader)){
                            pending.remove(i);
                            removed++;
                        }
                    }
                }
            }
            if(fTaskQueueExecuted != null){
                Seq<Runnable> exec = (Seq<Runnable>)fTaskQueueExecuted.get(queue);
                if(exec != null){
                    for(int i = 0; i < exec.size; i++){
                        Runnable r = exec.get(i);
                        if(r != null && isOwned(r, modName, modLoader)){
                            exec.set(i, NO_OP_RUNNABLE);
                            removed++;
                        }
                    }
                }
            }
        }catch(Throwable ignored){
        }
        return removed;
    }

    /**
     * Installs a {@link GuardedTaskQueue} on {@code Core.app} so late {@code Core.app.post(...)}
     * callbacks from background threads of already-unloaded or quarantined mods (e.g.
     * {@code mindustry-tool}'s updater thread) are dropped/isolated instead of crashing
     * {@code SdlApplication.loop()} with {@link NoClassDefFoundError}.
     */
    public static boolean installTaskQueueGuard(CrashGuard crashGuard){
        if(taskQueueGuardInstalled || Core.app == null) return taskQueueGuardInstalled;
        Field tqField = findTaskQueueField(Core.app);
        if(tqField == null) return false;
        try{
            TaskQueue orig = (TaskQueue)tqField.get(Core.app);
            if(orig instanceof GuardedTaskQueue){
                taskQueueGuardInstalled = true;
                return true;
            }
            GuardedTaskQueue guarded = new GuardedTaskQueue(crashGuard);
            if(orig != null && fTaskQueueRunnables != null){
                @SuppressWarnings("unchecked")
                Seq<Runnable> origPending = (Seq<Runnable>)fTaskQueueRunnables.get(orig);
                if(origPending != null){
                    synchronized(origPending){
                        for(int i = 0; i < origPending.size; i++){
                            Runnable r = origPending.get(i);
                            if(r != null) guarded.post(r);
                        }
                        origPending.clear();
                    }
                }
            }
            tqField.set(Core.app, guarded);
            taskQueueGuardInstalled = true;
            Log.info("[HotWire] Installed TaskQueue guard (protects main loop from late async mod callbacks).");
            return true;
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed installing TaskQueue guard: @", t.getMessage());
            return false;
        }
    }

    private static final class GuardedTaskQueue extends TaskQueue{
        private final CrashGuard crashGuard;
        private static final ClassLoader VANILLA_LOADER = Vars.class.getClassLoader();

        GuardedTaskQueue(CrashGuard crashGuard){
            this.crashGuard = crashGuard;
        }

        @Override
        public void post(Runnable runnable){
            if(runnable == null) return;
            ClassLoader cl = runnable.getClass().getClassLoader();
            // Pure vanilla runnables pass through untouched (unless they capture a mod lambda,
            // which is handled by purgeTaskQueue on teardown).
            if(cl == VANILLA_LOADER){
                super.post(runnable);
                return;
            }
            super.post(wrap(runnable));
        }

        private Runnable wrap(Runnable task){
            return () -> {
                LoadedMod owner = null;
                try{
                    if(Vars.mods != null){
                        owner = ModOwnershipResolver.resolveOwner(task, Vars.mods.getMods());
                    }
                    if(owner != null){
                        if(!owner.enabled() || (crashGuard != null && crashGuard.isQuarantined(owner.name))){
                            Log.warn("[HotWire][TaskGuard] Skipped late Core.app.post callback for unloaded/quarantined mod '@'.", owner.name);
                            return;
                        }
                    }
                    task.run();
                }catch(Throwable t){
                    String name = owner != null ? owner.name : task.getClass().getName();
                    if(crashGuard != null && owner != null){
                        crashGuard.recordFault(owner.name, "async-task", t);
                    }
                    Log.warn("[HotWire][TaskGuard] Caught exception in mod callback '@': @: @",
                        name, t.getClass().getSimpleName(), t.getMessage());
                }
            };
        }
    }

    private static Field findTaskQueueField(Application app){
        if(app == null) return null;
        for(Class<?> c = app.getClass(); c != null && c != Object.class; c = c.getSuperclass()){
            for(Field f : c.getDeclaredFields()){
                if(Modifier.isStatic(f.getModifiers())) continue;
                if(TaskQueue.class.isAssignableFrom(f.getType())){
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static TaskQueue findTaskQueue(Application app){
        Field f = findTaskQueueField(app);
        if(f == null) return null;
        try{
            Object val = f.get(app);
            if(val instanceof TaskQueue tq) return tq;
        }catch(Throwable ignored){
        }
        return null;
    }

    private int restoreRendererHooks(String modName, ClassLoader modLoader){
        if(Vars.renderer == null) return 0;
        int count = 0;
        try{
            if(Vars.renderer.envRenderers != null){
                for(int i = Vars.renderer.envRenderers.size - 1; i >= 0; i--){
                    Object er = Vars.renderer.envRenderers.get(i);
                    if(er != null && isOwned(er, modName, modLoader)){
                        Vars.renderer.envRenderers.remove(i);
                        count++;
                    }
                }
            }
            if(Vars.renderer.customBackgrounds != null){
                Seq<String> keys = new Seq<>();
                for(var e : Vars.renderer.customBackgrounds.entries()){
                    if(e.value != null && isOwned(e.value, modName, modLoader)){
                        keys.add(e.key);
                    }
                }
                for(int i = 0; i < keys.size; i++){
                    Vars.renderer.customBackgrounds.remove(keys.get(i));
                    count++;
                }
            }
        }catch(Throwable ignored){
        }
        return count;
    }

    private int restoreWorldMapLoaders(String modName, ClassLoader modLoader){
        if(Vars.world == null || fWorldCustomMapLoaders == null) return 0;
        int count = 0;
        try{
            ObjectMap<Map, Runnable> loaders = (ObjectMap<Map, Runnable>)fWorldCustomMapLoaders.get(Vars.world);
            if(loaders == null) return 0;
            Seq<Map> keys = new Seq<>();
            for(var e : loaders.entries()){
                if(e.value != null && isOwned(e.value, modName, modLoader)){
                    keys.add(e.key);
                }
            }
            for(int i = 0; i < keys.size; i++){
                loaders.remove(keys.get(i));
                count++;
            }
        }catch(Throwable ignored){
        }
        return count;
    }

    private int restoreTimeDeltaProvider(String modName, ClassLoader modLoader){
        Floatp curDelta = ModsReflect.getTimeDeltaProvider();
        if(curDelta != null && isOwned(curDelta, modName, modLoader)){
            Time.setDeltaProvider(() -> Math.min(Core.graphics.getDeltaTime() * 60f, 3f));
            Log.info("[HotWire] Restored vanilla Time.setDeltaProvider after unloading '@'.", modName);
            return 1;
        }
        return 0;
    }

    private static boolean isOwned(Object obj, String modName, ClassLoader modLoader){
        return obj != null && ModOwnershipResolver.belongsToMod(obj, modName, modLoader);
    }
}
