package hotwire.core;

import arc.*;
import arc.audio.*;
import arc.files.*;
import arc.func.*;
import arc.graphics.g2d.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.ui.dialogs.*;
import mindustry.ui.fragments.*;
import mindustry.ui.fragments.MenuFragment.*;
import rhino.*;
import rhino.module.*;
import rhino.module.provider.*;

import java.lang.reflect.*;
import java.util.Map;
import java.util.concurrent.*;
import java.util.zip.*;

/**
 * Centralized reflection bridge for package-private and private internals of
 * Mindustry v160.9 ({@link Mods}, {@link ModClassLoader}, {@link FileTree}, {@link NetClient},
 * {@link MenuFragment}, {@link SettingsMenuDialog}), Arc ({@link Events}, {@link Timer}, {@link ZipFi}),
 * and Rhino ({@link Require}, {@link SoftCachingModuleScriptProvider}).
 */
@SuppressWarnings("unchecked")
public final class ModsReflect{

    private static final Field fMainLoader;
    private static final Field fModsList;
    private static final Field fRequiresReload;
    private static final Field fLastOrderedMods;
    private static final Field fNewImports;
    private static final Field fMetas;
    private static final Field fParser;
    private static final Field fSpecialFolders;
    private static final Method mLoadMod;
    private static final Method mResolveRoot;
    private static final Method mSortMods;
    private static final Method mUpdateDependencies;
    private static final Method mLoadIcon;

    private static final Field fModClassLoaderChildren;
    private static final Field fEventsMap;
    private static final Field fTimerTasks;

    private static final Field fFileTreeFiles;
    private static final Field fFileTreeLoadedSounds;
    private static final Field fFileTreeLoadedMusic;
    private static final Field fZipFiZip;

    private static final Field fMenuCustomButtons;
    private static final Field fMenuDesktopButtons;
    private static final Field fMenuRenderer;
    private static final Method mSettingsRebuildMenu;
    private static final Method mModsDialogSetup;

    private static final Field fNetClientCustomPacketHandlers;
    private static final Field fNetClientCustomBinaryPacketHandlers;

    private static final Field fRequireExportedModuleInterfaces;
    private static final Field fRequireModuleScriptProvider;
    private static final Field fSoftCacheScripts;

    private static final Field fElementUpdate;
    private static final Field fTimeDeltaImpl;

    static{
        try{
            fMainLoader = field(Mods.class, "mainLoader");
            fModsList = field(Mods.class, "mods");
            fRequiresReload = field(Mods.class, "requiresReload");
            fLastOrderedMods = field(Mods.class, "lastOrderedMods");
            fNewImports = field(Mods.class, "newImports");
            fMetas = field(Mods.class, "metas");
            fParser = field(Mods.class, "parser");
            fSpecialFolders = field(Mods.class, "specialFolders");

            mLoadMod = method(Mods.class, "loadMod", Fi.class, boolean.class, boolean.class);
            mResolveRoot = method(Mods.class, "resolveRoot", Fi.class);
            mSortMods = method(Mods.class, "sortMods");
            mUpdateDependencies = method(Mods.class, "updateDependencies", LoadedMod.class);
            mLoadIcon = method(Mods.class, "loadIcon", LoadedMod.class);

            fModClassLoaderChildren = field(ModClassLoader.class, "children");
            fEventsMap = field(Events.class, "events");
            fTimerTasks = field(Timer.class, "tasks");

            fFileTreeFiles = field(FileTree.class, "files");
            fFileTreeLoadedSounds = field(FileTree.class, "loadedSounds");
            fFileTreeLoadedMusic = field(FileTree.class, "loadedMusic");
            fZipFiZip = field(ZipFi.class, "zip");

            fMenuCustomButtons = field(MenuFragment.class, "customButtons");
            fMenuDesktopButtons = field(MenuFragment.class, "desktopButtons");
            fMenuRenderer = field(MenuFragment.class, "renderer");
            mSettingsRebuildMenu = method(SettingsMenuDialog.class, "rebuildMenu");
            mModsDialogSetup = method(ModsDialog.class, "setup");

            fNetClientCustomPacketHandlers = field(NetClient.class, "customPacketHandlers");
            fNetClientCustomBinaryPacketHandlers = field(NetClient.class, "customBinaryPacketHandlers");

            fRequireExportedModuleInterfaces = field(Require.class, "exportedModuleInterfaces");
            fRequireModuleScriptProvider = field(Require.class, "moduleScriptProvider");
            fSoftCacheScripts = field(SoftCachingModuleScriptProvider.class, "scripts");

            fElementUpdate = field(Element.class, "update");
            fTimeDeltaImpl = field(Time.class, "deltaimpl");
        }catch(Exception e){
            throw new RuntimeException("[HotWire] Failed to bind Mindustry/Arc reflection handles", e);
        }
    }

    private ModsReflect(){}

    private static Field field(Class<?> type, String name) throws NoSuchFieldException{
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException{
        Method m = type.getDeclaredMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    public static ModClassLoader getMainLoader(Mods mods){
        try{ return (ModClassLoader)fMainLoader.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static Seq<LoadedMod> getModsList(Mods mods){
        try{ return (Seq<LoadedMod>)fModsList.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static void setRequiresReload(Mods mods, boolean value){
        try{ fRequiresReload.setBoolean(mods, value); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static void invalidateOrderedMods(Mods mods){
        try{ fLastOrderedMods.set(mods, null); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static Seq<LoadedMod> getNewImports(Mods mods){
        try{ return (Seq<LoadedMod>)fNewImports.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectMap<Class<?>, ModMeta> getMetas(Mods mods){
        try{ return (ObjectMap<Class<?>, ModMeta>)fMetas.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ContentParser getParser(Mods mods){
        try{ return (ContentParser)fParser.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectSet<String> getSpecialFolders(Mods mods){
        try{ return (ObjectSet<String>)fSpecialFolders.get(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static LoadedMod loadMod(Mods mods, Fi sourceFile, boolean overwrite, boolean initialize) throws Exception{
        try{
            return (LoadedMod)mLoadMod.invoke(mods, sourceFile, overwrite, initialize);
        }catch(InvocationTargetException ite){
            if(ite.getCause() instanceof Exception ex) throw ex;
            if(ite.getCause() instanceof Error err) throw err;
            throw new RuntimeException(ite.getCause());
        }
    }

    public static LoadedMod loadModGuarded(Mods mods, Fi sourceFile, boolean overwrite, boolean initialize) throws Exception{
        ModClassLoader mainLoader = getMainLoader(mods);
        Seq<ClassLoader> children = getChildren(mainLoader);
        Seq<ClassLoader> before = children.copy();
        try{
            return loadMod(mods, sourceFile, overwrite, initialize);
        }catch(Throwable t){
            ObjectMap<Class<?>, ModMeta> metas = getMetas(mods);
            for(int i = children.size - 1; i >= 0; i--){
                ClassLoader cl = children.get(i);
                if(!before.contains(cl, true)){
                    children.remove(i);
                    Seq<Class<?>> stale = new Seq<>();
                    for(var entry : metas.entries()){
                        if(entry.key.getClassLoader() == cl){
                            stale.add(entry.key);
                        }
                    }
                    for(int j = 0; j < stale.size; j++){
                        metas.remove(stale.get(j));
                    }
                    try{
                        ClassLoaderCloser.close(cl);
                    }catch(Throwable ignored){
                    }
                }
            }
            if(t instanceof Exception ex) throw ex;
            if(t instanceof Error err) throw err;
            throw new RuntimeException(t);
        }
    }

    public static Fi resolveRoot(Mods mods, Fi file){
        try{
            return (Fi)mResolveRoot.invoke(mods, file);
        }catch(InvocationTargetException ite){
            if(ite.getCause() instanceof RuntimeException re) throw re;
            throw new RuntimeException(ite.getCause());
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    public static ModMeta peekModMeta(Mods mods, Fi file) throws Exception{
        if(file == null || !file.exists()){
            throw new ModLoadException("Mod archive does not exist: " + file);
        }
        ZipFi zip = null;
        try{
            Fi base = file.isDirectory() ? file : (zip = new ZipFi(file));
            Fi root = resolveRoot(mods, base);
            ModMeta meta = mods.findMeta(root);
            if(meta == null || meta.name == null || meta.name.trim().isEmpty()){
                throw new ModLoadException("Invalid file: Missing mod.json or mod name.");
            }
            return meta;
        }finally{
            if(zip != null){
                try{
                    zip.delete();
                }catch(Throwable ignored){
                }
            }
        }
    }

    public static void sortMods(Mods mods){
        try{ mSortMods.invoke(mods); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static void updateDependencies(Mods mods, LoadedMod mod){
        try{ mUpdateDependencies.invoke(mods, mod); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static void loadIcon(Mods mods, LoadedMod mod){
        try{ mLoadIcon.invoke(mods, mod); }
        catch(Exception e){ Log.err("[HotWire] Failed to load icon for mod " + mod.name, e); }
    }

    public static Seq<ClassLoader> getChildren(ModClassLoader loader){
        try{ return (Seq<ClassLoader>)fModClassLoaderChildren.get(loader); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectMap<Object, Seq<Cons<?>>> getEventsMap(){
        try{ return (ObjectMap<Object, Seq<Cons<?>>>)fEventsMap.get(null); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static Seq<Timer.Task> getTimerTasks(){
        try{ return (Seq<Timer.Task>)fTimerTasks.get(Timer.instance()); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectMap<String, Fi> getFileTreeFiles(FileTree tree){
        try{ return (ObjectMap<String, Fi>)fFileTreeFiles.get(tree); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectMap<String, Sound> getLoadedSounds(FileTree tree){
        try{ return (ObjectMap<String, Sound>)fFileTreeLoadedSounds.get(tree); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static ObjectMap<String, Music> getLoadedMusic(FileTree tree){
        try{ return (ObjectMap<String, Music>)fFileTreeLoadedMusic.get(tree); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static Seq<MenuButton> getMenuCustomButtons(MenuFragment menufrag){
        try{ return (Seq<MenuButton>)fMenuCustomButtons.get(menufrag); }
        catch(Exception e){ throw new RuntimeException(e); }
    }

    public static Seq<MenuButton> getMenuDesktopButtons(MenuFragment menufrag){
        try{ return (Seq<MenuButton>)fMenuDesktopButtons.get(menufrag); }
        catch(Exception e){ return null; }
    }

    public static void rebuildSettingsMenu(SettingsMenuDialog settings){
        try{ mSettingsRebuildMenu.invoke(settings); }
        catch(Exception e){ Log.err("[HotWire] Failed to rebuild SettingsMenuDialog", e); }
    }

    public static void refreshModsDialog(ModsDialog dialog){
        if(dialog == null) return;
        try{ mModsDialogSetup.invoke(dialog); }
        catch(Exception e){ Log.err("[HotWire] Failed to refresh ModsDialog", e); }
    }

    public static void regenerateMenuRenderer(MenuFragment menufrag){
        if(menufrag == null) return;
        try{
            MenuRenderer old = (MenuRenderer)fMenuRenderer.get(menufrag);
            MenuRenderer fresh = new MenuRenderer();
            fMenuRenderer.set(menufrag, fresh);
            if(old != null){
                try{ old.dispose(); }catch(Throwable ignored){}
            }
        }catch(Throwable t){
            Log.err("[HotWire] Failed to regenerate MenuRenderer", t);
        }
    }

    public static ObjectMap<String, Drawable> getAtlasDrawables(TextureAtlas atlas){
        return atlas == null ? null : atlas.getDrawables();
    }

    public static ZipFile getZipFiFile(Fi fi){
        if(!(fi instanceof ZipFi)) return null;
        try{
            return (ZipFile)fZipFiZip.get(fi);
        }catch(Exception e){
            return null;
        }
    }

    public static ObjectMap<String, Seq<Cons<String>>> getCustomPacketHandlers(NetClient netClient){
        if(netClient == null) return null;
        try{
            return (ObjectMap<String, Seq<Cons<String>>>)fNetClientCustomPacketHandlers.get(netClient);
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    public static ObjectMap<String, Seq<Cons<byte[]>>> getCustomBinaryPacketHandlers(NetClient netClient){
        if(netClient == null) return null;
        try{
            return (ObjectMap<String, Seq<Cons<byte[]>>>)fNetClientCustomBinaryPacketHandlers.get(netClient);
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    public static Require getRequire(Scripts scripts){
        if(scripts == null || scripts.scope == null) return null;
        Object val = scripts.scope.get("require", scripts.scope);
        return val instanceof Require req ? req : null;
    }

    public static Map<String, Scriptable> getRequireExportedModules(Require require){
        if(require == null) return null;
        try{
            return (Map<String, Scriptable>)fRequireExportedModuleInterfaces.get(require);
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    public static ConcurrentMap<String, ?> getRequireModuleCache(Require require){
        if(require == null) return null;
        try{
            Object provider = fRequireModuleScriptProvider.get(require);
            if(provider instanceof SoftCachingModuleScriptProvider cache){
                return (ConcurrentMap<String, ?>)fSoftCacheScripts.get(cache);
            }
            return null;
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    public static Runnable getElementUpdate(Element el){
        if(el == null) return null;
        try{
            return (Runnable)fElementUpdate.get(el);
        }catch(Exception e){
            return null;
        }
    }

    public static void clearElementUpdate(Element el){
        if(el == null) return;
        try{
            fElementUpdate.set(el, null);
        }catch(Exception ignored){
        }
    }

    public static Floatp getTimeDeltaProvider(){
        try{
            return (Floatp)fTimeDeltaImpl.get(null);
        }catch(Exception e){
            return null;
        }
    }
}
