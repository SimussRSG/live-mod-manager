package hotwire.core;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import mindustry.mod.Mods.*;

/**
 * Dev Mode file watcher: monitors watched mod JAR/ZIP files (or external build outputs)
 * and automatically triggers live {@code hotReload} / {@code hotInstall} whenever a rebuild lands on disk.
 */
public final class DevFileWatcher{

    public static final class WatchTarget{
        public final String modName;
        public final Fi watchedFile;
        public final boolean externalSource;
        public long lastModified;
        public long lastLength;
        public long pendingModified = -1L;
        public long pendingLength = -1L;
        public int stableHits;
        public int reloadCount;
        public long lastReloadAt;
        public volatile boolean reloadInFlight;

        public WatchTarget(String modName, Fi watchedFile, boolean externalSource){
            this.modName = modName;
            this.watchedFile = watchedFile;
            this.externalSource = externalSource;
            snapshot();
        }

        void snapshot(){
            if(watchedFile != null && watchedFile.exists()){
                this.lastModified = watchedFile.lastModified();
                this.lastLength = watchedFile.length();
            }
            this.pendingModified = -1L;
            this.pendingLength = -1L;
            this.stableHits = 0;
        }

        boolean hasImmediateChange(WatchTarget target){
            if(target.watchedFile == null || !target.watchedFile.exists()) return false;
            long m = target.watchedFile.lastModified();
            long l = target.watchedFile.length();
            return (m != target.lastModified || l != target.lastLength) && l > 0;
        }

        /**
         * Write-stability debounce: detects a change only when {@code (lastModified, length)}
         * differs from the baseline AND stays identical across 2 consecutive polls, preventing
         * hot-reload from firing mid-write during a Gradle/javac build.
         */
        boolean hasStableChange(){
            if(watchedFile == null || !watchedFile.exists()) return false;
            long m = watchedFile.lastModified();
            long l = watchedFile.length();
            if(l <= 0 || (m == lastModified && l == lastLength)){
                pendingModified = -1L;
                pendingLength = -1L;
                stableHits = 0;
                return false;
            }
            if(m == pendingModified && l == pendingLength){
                stableHits++;
                return stableHits >= 1;
            }
            pendingModified = m;
            pendingLength = l;
            stableHits = 0;
            return false;
        }
    }

    private final HotwireEngine engine;
    private final Object lock = new Object();
    private final ObjectMap<String, WatchTarget> targets = new ObjectMap<>();
    private final Cons<HotOperationResult> onAutoReload;
    private Timer.Task pollTask;
    private boolean enabled;

    public DevFileWatcher(HotwireEngine engine, Cons<HotOperationResult> onAutoReload){
        this.engine = engine;
        this.onAutoReload = onAutoReload;
    }

    public boolean isEnabled(){
        synchronized(lock){
            return enabled;
        }
    }

    public void setEnabled(boolean enable){
        synchronized(lock){
            if(this.enabled == enable) return;
            this.enabled = enable;
            if(enable){
                startPolling();
            }else{
                stopPolling();
            }
        }
    }

    public Seq<WatchTarget> targets(){
        synchronized(lock){
            return targets.values().toSeq();
        }
    }

    public boolean isWatching(String modName){
        synchronized(lock){
            return targets.containsKey(modName);
        }
    }

    public void watchInstalledMod(LoadedMod mod){
        if(mod == null || mod.file == null || HotwireEngine.SELF_MOD_NAME.equals(mod.name)) return;
        synchronized(lock){
            targets.put(mod.name, new WatchTarget(mod.name, mod.file, false));
            if(!enabled){
                enabled = true;
                startPolling();
            }
        }
    }

    public void watchExternalBuild(String label, Fi buildJar){
        if(buildJar == null || !buildJar.exists()) return;
        synchronized(lock){
            targets.put(label, new WatchTarget(label, buildJar, true));
            if(!enabled){
                enabled = true;
                startPolling();
            }
        }
    }

    public void unwatch(String modName){
        synchronized(lock){
            targets.remove(modName);
            if(targets.isEmpty()){
                stopPolling();
            }
        }
    }

    private void startPolling(){
        stopPolling();
        pollTask = Timer.schedule(() -> pollInternal(true), 1.0f, 1.2f);
    }

    private void stopPolling(){
        if(pollTask != null){
            pollTask.cancel();
            pollTask = null;
        }
    }

    /**
     * Checks all watched files once immediately (used by "Poll Now" button and tests).
     */
    public int pollOnce(){
        return pollInternal(false);
    }

    /**
     * Background polling entry requiring write-stability across 2 consecutive polls before reloading.
     */
    public int pollStable(){
        return pollInternal(true);
    }

    private int pollInternal(boolean requireStability){
        Seq<WatchTarget> snapshot;
        synchronized(lock){
            if(targets.isEmpty()) return 0;
            snapshot = targets.values().toSeq();
        }

        int triggered = 0;
        for(int i = 0; i < snapshot.size; i++){
            WatchTarget target = snapshot.get(i);
            boolean shouldTrigger = false;
            synchronized(lock){
                boolean changed = requireStability ? target.hasStableChange() : target.hasImmediateChange(target);
                if(!target.reloadInFlight && changed){
                    target.snapshot();
                    target.reloadInFlight = true;
                    shouldTrigger = true;
                }
            }
            if(shouldTrigger){
                triggered++;
                Runnable action = () -> {
                    try{
                        HotOperationResult res = target.externalSource
                            ? engine.hotInstall(target.watchedFile)
                            : engine.hotReload(target.modName);
                        synchronized(lock){
                            if(res != null && res.success){
                                target.reloadCount++;
                            }
                            target.lastReloadAt = System.currentTimeMillis();
                        }
                        if(onAutoReload != null){
                            onAutoReload.get(res);
                        }
                    }finally{
                        target.reloadInFlight = false;
                    }
                };
                if(Core.app != null && !mindustry.Vars.headless){
                    Core.app.post(action);
                }else{
                    action.run();
                }
            }
        }
        return triggered;
    }
}
