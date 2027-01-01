package hotwire.core;

import arc.*;
import arc.files.*;
import arc.util.*;
import mindustry.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;

import java.io.*;
import java.lang.reflect.*;

/**
 * Drop-in subclass proxy installed onto {@link Vars#mods} so that even Mindustry's built-in
 * {@code ModsDialog} and {@code ModBrowserDialog} apply every enable, disable, import, update,
 * and delete live through {@link HotwireEngine} and NEVER close the game via {@code Core.app.exit()}.
 */
public final class HotwireModsProxy extends Mods{

    private static final java.util.concurrent.atomic.AtomicLong BACKUP_SEQ = new java.util.concurrent.atomic.AtomicLong();
    private final HotwireEngine engine;
    private final Thread mainThread;
    private volatile boolean selfPendingRestart;

    private HotwireModsProxy(Mods delegate, Thread mainThread){
        super();
        this.mainThread = mainThread;
        copyFields(delegate, this);
        this.engine = new HotwireEngine(this);
        ModsReflect.setRequiresReload(this, false);
    }

    /**
     * Installs {@link HotwireModsProxy} onto {@link Vars#mods} (idempotent) and returns
     * its attached {@link HotwireEngine}.
     */
    public static HotwireModsProxy install(){
        if(Vars.mods instanceof HotwireModsProxy existing){
            return existing;
        }
        Mods original = Vars.mods;
        if(original == null){
            original = new Mods();
            Vars.mods = original;
        }

        // Remove the original Mods constructor's ClientLoadEvent listener so checkWarnings()
        // runs once on the live proxy instead of the discarded original Mods instance.
        var evMap = ModsReflect.getEventsMap();
        var clientListeners = evMap.get(ClientLoadEvent.class);
        if(clientListeners != null){
            for(int i = clientListeners.size - 1; i >= 0; i--){
                var listener = clientListeners.get(i);
                if(listener != null && capturesInstance(listener, original)){
                    clientListeners.remove(i);
                }
            }
        }

        HotwireModsProxy proxy = new HotwireModsProxy(original, Thread.currentThread());

        Vars.mods = proxy;
        Log.info("[HotWire] Installed HotwireModsProxy on Vars.mods (zero-restart interception active).");
        return proxy;
    }

    private static boolean capturesInstance(Object listener, Object target){
        if(listener == null || target == null) return false;
        for(Field f : listener.getClass().getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers())) continue;
            try{
                f.setAccessible(true);
                if(f.get(listener) == target){
                    return true;
                }
            }catch(Throwable ignored){
            }
        }
        return false;
    }

    public HotwireEngine engine(){
        return engine;
    }

    private static void copyFields(Mods from, Mods to){
        for(Field f : Mods.class.getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers())) continue;
            try{
                f.setAccessible(true);
                f.set(to, f.get(from));
            }catch(Exception e){
                throw new RuntimeException("[HotWire] Failed copying Mods field " + f.getName(), e);
            }
        }
    }

    private boolean isMainThread(){
        return Thread.currentThread() == mainThread || Vars.headless;
    }

    /**
     * Returns {@code true} when the current call stack passes through a class owned by {@code mod}
     * (Java {@link ClassLoader} or Rhino {@code rhino.gen.<mod>_*}). Used to defer closing the mod's
     * own {@link ClassLoader} until its UI click handler returns (e.g. Helium {@code HeModsDialog}
     * calling {@code rebuildMods()} immediately after {@code Vars.mods.setEnabled(he, false)}).
     */
    private static boolean isCallerFromMod(LoadedMod mod){
        if(mod == null) return false;
        ClassLoader modLoader = mod.loader;
        String rhinoPrefix = ModOwnershipResolver.rhinoPrefixFor(mod.name);
        try{
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(stream ->
                stream.anyMatch(frame -> {
                    Class<?> cls = frame.getDeclaringClass();
                    if(modLoader != null && cls.getClassLoader() == modLoader) return true;
                    return rhinoPrefix != null && cls.getName().startsWith(rhinoPrefix);
                })
            );
        }catch(Throwable ignored){
            return false;
        }
    }

    public void markSelfPendingRestart(){
        this.selfPendingRestart = true;
        ModsReflect.setRequiresReload(this, true);
    }

    @Override
    public boolean requiresReload(){
        return selfPendingRestart;
    }

    @Override
    public void reload(){
        if(selfPendingRestart){
            super.reload();
            return;
        }
        // NEVER exit the game for normal mods! Clear any stray flag and keep playing live.
        ModsReflect.setRequiresReload(this, false);
        ModsReflect.getNewImports(this).clear();
        Log.info("[HotWire] Intercepted Mods.reload() — prevented game exit; all changes are applied live.");
    }

    @Override
    public void setEnabled(LoadedMod mod, boolean enabled){
        if(mod == null) return;
        if(HotwireEngine.SELF_MOD_NAME.equals(mod.name)){
            if(Core.settings != null){
                Core.settings.put("mod-" + mod.name + "-enabled", enabled);
            }
            mod.state = enabled ? ModState.enabled : ModState.disabled;
            markSelfPendingRestart();
            if(!Vars.headless && Vars.ui != null){
                String msg = enabled
                    ? "Live Mod Manager will be enabled after restart."
                    : "Live Mod Manager will be disabled after restart.";
                Vars.ui.showInfoFade("[#f59e0b]" + msg + "[]");
                if(Vars.ui.mods != null && Vars.ui.mods.isShown()){
                    ModsReflect.refreshModsDialog(Vars.ui.mods);
                }
            }
            return;
        }

        Runnable op = () -> {
            HotOperationResult res = enabled ? engine.hotEnable(mod.name) : engine.hotDisable(mod.name);
            ModsReflect.setRequiresReload(this, false);
            if(!res.success && !Vars.headless && Vars.ui != null){
                Vars.ui.showInfoFade("[#ef4444]" + hotwire.ui.HotwireI18n.escapeMarkup(res.summary()) + "[]");
            }
            if(!Vars.headless && Vars.ui != null && Vars.ui.mods != null && Vars.ui.mods.isShown()){
                ModsReflect.refreshModsDialog(Vars.ui.mods);
            }
        };

        boolean deferSelf = !enabled && !Vars.headless && Core.app != null && isCallerFromMod(mod);
        if(!deferSelf && (isMainThread() || Core.app == null)){
            op.run();
        }else{
            Core.app.post(op);
        }
    }

    @Override
    public void removeMod(LoadedMod mod){
        if(mod == null) return;
        if(HotwireEngine.SELF_MOD_NAME.equals(mod.name)){
            if(Core.settings != null){
                Core.settings.put("mod-" + mod.name + "-enabled", false);
            }
            mod.state = ModState.disabled;
            boolean deleted = false;
            if(mod.file != null && mod.file.exists()){
                try{
                    deleted = mod.file.isDirectory() ? mod.file.deleteDirectory() : mod.file.delete();
                }catch(Throwable ignored){
                    deleted = false;
                }
                if(!deleted){
                    try{ mod.file.file().deleteOnExit(); }catch(Throwable ignored){}
                }
            }
            ModsReflect.getModsList(this).remove(mod, true);
            ModsReflect.invalidateOrderedMods(this);
            ModsReflect.sortMods(this);
            markSelfPendingRestart();
            if(!Vars.headless && Vars.ui != null){
                String msg = deleted
                    ? "Live Mod Manager removed. Restart Mindustry to finish unloading."
                    : "Live Mod Manager scheduled for deletion on exit. Restart Mindustry to finish.";
                Vars.ui.showInfoFade("[#f59e0b]" + msg + "[]");
                if(Vars.ui.mods != null && Vars.ui.mods.isShown()){
                    ModsReflect.refreshModsDialog(Vars.ui.mods);
                }
            }
            return;
        }

        Runnable op = () -> {
            HotOperationResult res = engine.hotRemove(mod.name);
            ModsReflect.setRequiresReload(this, false);
            if(!res.success && !Vars.headless && Vars.ui != null){
                Vars.ui.showInfoFade("[#ef4444]" + hotwire.ui.HotwireI18n.escapeMarkup(res.summary()) + "[]");
            }
            if(!Vars.headless && Vars.ui != null && Vars.ui.mods != null && Vars.ui.mods.isShown()){
                ModsReflect.refreshModsDialog(Vars.ui.mods);
            }
        };

        boolean deferSelf = !Vars.headless && Core.app != null && isCallerFromMod(mod);
        if(!deferSelf && (isMainThread() || Core.app == null)){
            op.run();
        }else{
            Core.app.post(op);
        }
    }

    @Override
    public LoadedMod importMod(Fi file, boolean forceEnable) throws IOException{
        if(file == null || !file.exists()){
            throw new IOException("Mod archive does not exist: " + file);
        }

        // If called on the main thread (local file import or tests), execute full live hotInstall immediately!
        if(isMainThread() || Core.app == null){
            HotOperationResult res = engine.hotInstall(file);
            ModsReflect.setRequiresReload(this, false);
            if(!res.success){
                throw new IOException(res.errorMessage != null ? res.errorMessage : "HotWire live install failed", res.cause);
            }
            LoadedMod loaded = engine.findMod(res.modName);
            if(loaded == null){
                throw new IOException("Mod installed but not found in registry: " + res.modName);
            }
            return loaded;
        }

        // Called on a background HTTP thread (e.g. ModsDialog.githubImportMod):
        // Peek ModMeta without calling Mods.loadMod on HTTP thread, copy archive before caller deletes `file`,
        // create lightweight disabled shell so caller can call `mod.setRepo(repo)`, then load & hot-enable on GL thread!
        String ext = file.extension().isEmpty() ? "zip" : file.extension();
        String baseName = file.nameWithoutExtension().replace(':', '_').replace(' ', '_');
        String finalName = baseName;
        int count = 1;
        while(Vars.modDirectory.child(finalName + "." + ext).exists()){
            finalName = baseName + count++;
        }
        Fi dest = Vars.modDirectory.child(finalName + "." + ext);

        try{
            file.copyTo(dest);
            String validationErr = ArchiveValidator.validate(dest.file());
            if(validationErr != null){
                dest.delete();
                throw new IOException(validationErr);
            }
            ModMeta meta = ModsReflect.peekModMeta(this, dest);
            if(meta == null || meta.name == null || meta.name.isEmpty()){
                dest.delete();
                throw new IOException("Invalid mod archive: missing mod name in mod.hjson/mod.json.");
            }
            String normalizedName = meta.name.toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
            if(HotwireEngine.SELF_MOD_NAME.equals(normalizedName)){
                dest.delete();
                throw new IOException("Cannot overwrite running HotWire mod via live install.");
            }
            LoadedMod shell = new LoadedMod(dest, dest, null, null, meta);
            shell.state = ModState.disabled;

            final String modName = shell.name;
            Core.app.post(() -> {
                Fi backupFile = null;
                String prevFileName = null;
                boolean prevWasEnabled = false;
                try{
                    LoadedMod existing = engine.findMod(modName);
                    if(existing != null){
                        prevWasEnabled = existing.enabled();
                        if(existing.file != null && existing.file.exists() && !existing.file.isDirectory()){
                            Fi tmpDir = Vars.tmpDirectory != null ? Vars.tmpDirectory : Vars.modDirectory.child(".hotwire-tmp");
                            tmpDir.mkdirs();
                            prevFileName = existing.file.name();
                            backupFile = tmpDir.child("hw-bg-backup-" + System.currentTimeMillis() + "-" + BACKUP_SEQ.incrementAndGet() + "-" + prevFileName);
                            existing.file.copyTo(backupFile);
                        }
                        HotOperationResult rmRes = engine.hotRemove(existing.name);
                        if(!rmRes.success){
                            dest.delete();
                            if(backupFile != null) backupFile.delete();
                            if(!Vars.headless && Vars.ui != null){
                                Vars.ui.showInfoFade("[#ef4444]" + hotwire.ui.HotwireI18n.escapeMarkup(rmRes.summary()) + "[]");
                            }
                            return;
                        }
                    }

                    String repo = shell.getRepo();
                    LoadedMod realShell = ModsReflect.loadModGuarded(this, dest, false, false);
                    realShell.state = ModState.disabled;
                    if(repo != null && !repo.isEmpty()){
                        realShell.setRepo(repo);
                    }
                    ModsReflect.getModsList(this).add(realShell);
                    ModsReflect.invalidateOrderedMods(this);
                    ModsReflect.sortMods(this);
                    if(!Vars.headless && Core.atlas != null){
                        ModsReflect.loadIcon(this, realShell);
                    }

                    if(forceEnable){
                        HotOperationResult enRes = engine.hotEnable(modName);
                        if(!enRes.success){
                            // Roll back to previous working version if available
                            if(backupFile != null && backupFile.exists()){
                                try{
                                    LoadedMod failed = engine.findMod(modName);
                                    if(failed != null){
                                        engine.classLoaderRegistry().detachAndClose(failed);
                                        ModsReflect.getModsList(this).remove(failed, true);
                                        failed.dispose();
                                    }
                                    dest.delete();
                                    Fi restored = Vars.modDirectory.child(prevFileName != null ? prevFileName : backupFile.name());
                                    backupFile.copyTo(restored);
                                    LoadedMod restoredShell = ModsReflect.loadModGuarded(this, restored, false, false);
                                    restoredShell.state = ModState.disabled;
                                    ModsReflect.getModsList(this).add(restoredShell);
                                    ModsReflect.invalidateOrderedMods(this);
                                    ModsReflect.sortMods(this);
                                    if(prevWasEnabled) engine.hotEnable(modName);
                                    Log.warn("[HotWire] Rolled back background mod update for '@'.", modName);
                                }catch(Throwable rt){
                                    Log.err("[HotWire] Failed rolling back background mod update for '" + modName + "'", rt);
                                }
                            }
                            if(!Vars.headless && Vars.ui != null){
                                Vars.ui.showInfoFade("[#ef4444]" + hotwire.ui.HotwireI18n.escapeMarkup(enRes.summary()) + "[]");
                            }
                        }
                    }
                    if(backupFile != null) backupFile.delete();
                    ModsReflect.setRequiresReload(this, false);
                    Events.fire(Trigger.importMod);
                    if(!Vars.headless && Vars.ui != null && Vars.ui.mods != null && Vars.ui.mods.isShown()){
                        ModsReflect.refreshModsDialog(Vars.ui.mods);
                    }
                }catch(Throwable t){
                    dest.delete();
                    if(backupFile != null) backupFile.delete();
                    Log.err("[HotWire] Failed completing background mod import for " + modName, t);
                    if(!Vars.headless && Vars.ui != null){
                        Vars.ui.showInfoFade("[#ef4444]Import failed: " + hotwire.ui.HotwireI18n.escapeMarkup(t.getMessage()) + "[]");
                    }
                }
            });

            return shell;
        }catch(Throwable t){
            dest.delete();
            if(t instanceof IOException io) throw io;
            throw new IOException(t);
        }
    }
}
