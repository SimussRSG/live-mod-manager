package hotwire.core;

import arc.struct.*;
import arc.util.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.lang.ref.*;
import java.util.*;

/**
 * Manages child {@link ClassLoader}s attached to Mindustry's {@link ModClassLoader}.
 * Stock Mindustry only supports {@code addChild}; HotWire adds deterministic removal,
 * closure of {@link java.net.URLClassLoader} instances on Desktop JVM, and
 * {@link WeakReference} leak tracking for unloaded loaders.
 */
public final class ClassLoaderRegistry{

    private final Mods mods;
    private final List<WeakReference<ClassLoader>> unloadedRefs = new ArrayList<>();
    private final List<String> unloadedNames = new ArrayList<>();

    public ClassLoaderRegistry(Mods mods){
        this.mods = mods;
    }

    public boolean contains(ClassLoader loader){
        if(loader == null) return false;
        Seq<ClassLoader> children = ModsReflect.getChildren(ModsReflect.getMainLoader(mods));
        return children.contains(loader, true);
    }

    public int childCount(){
        return ModsReflect.getChildren(ModsReflect.getMainLoader(mods)).size;
    }

    /**
     * Requests GC and returns names of previously unloaded mods whose {@link ClassLoader}
     * is still strongly reachable in memory (indicates a leak via Thread, ThreadLocal, or static cache).
     */
    public synchronized Seq<String> findLeakedLoaders(){
        System.gc();
        Seq<String> leaked = new Seq<>();
        ObjectSet<String> seen = new ObjectSet<>();
        for(int i = unloadedRefs.size() - 1; i >= 0; i--){
            if(unloadedRefs.get(i).get() == null){
                unloadedRefs.remove(i);
                unloadedNames.remove(i);
            }else{
                String name = unloadedNames.get(i);
                if(seen.add(name)) leaked.add(name);
            }
        }
        return leaked;
    }

    public synchronized int trackedUnloadedCount(){
        int alive = 0;
        for(int i = unloadedRefs.size() - 1; i >= 0; i--){
            if(unloadedRefs.get(i).get() == null){
                unloadedRefs.remove(i);
                unloadedNames.remove(i);
            }else{
                alive++;
            }
        }
        return alive;
    }

    /**
     * Detaches a mod's classloader from {@link ModClassLoader}, clears its entry in
     * {@code Mods.metas}, records a {@link WeakReference} for leak tracking, and closes the
     * underlying {@link java.net.URLClassLoader} so Windows releases the JAR file lock immediately.
     */
    public boolean detachAndClose(LoadedMod mod){
        if(mod == null) return false;

        boolean removed = false;
        if(mod.loader != null){
            Seq<ClassLoader> children = ModsReflect.getChildren(ModsReflect.getMainLoader(mods));
            removed = children.remove(mod.loader, true);

            ObjectMap<Class<?>, ModMeta> metas = ModsReflect.getMetas(mods);
            Seq<Class<?>> toRemove = new Seq<>();
            for(var entry : metas.entries()){
                if(entry.key.getClassLoader() == mod.loader || (mod.main != null && entry.key == mod.main.getClass())){
                    toRemove.add(entry.key);
                }
            }
            for(Class<?> cls : toRemove){
                metas.remove(cls);
            }

            synchronized(this){
                unloadedRefs.add(new WeakReference<>(mod.loader));
                unloadedNames.add(mod.name != null ? mod.name : "unknown");
            }

            try{
                ClassLoaderCloser.close(mod.loader);
            }catch(Exception e){
                Log.err("[HotWire] Error closing classloader for mod '" + mod.name + "'", e);
            }
        }
        return removed;
    }
}
