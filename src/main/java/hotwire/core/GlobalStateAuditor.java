package hotwire.core;

import arc.*;
import arc.func.*;
import arc.input.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.io.*;
import mindustry.logic.*;
import mindustry.net.*;
import mindustry.ui.*;
import mindustry.world.*;

import java.lang.reflect.*;

/**
 * Automated post-unload auditor that scans Mindustry / Arc global static fields,
 * singletons, and hook registries for any lingering reference owned by an unloaded
 * mod's {@link ClassLoader} or package/name.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class GlobalStateAuditor{

    private static final Field fNetServerCustomPacketHandlers = optField(mindustry.core.NetServer.class, "customPacketHandlers");
    private static final Field fNetServerCustomBinaryPacketHandlers = optField(mindustry.core.NetServer.class, "customBinaryPacketHandlers");
    private static final Field fNetServerLogicClientDataHandlers = optField(mindustry.core.NetServer.class, "logicClientDataHandlers");
    private static final Field fSaveCustomChunks = optField(SaveVersion.class, "customChunks");
    private static final Field fCommandRunner = optField(CommandHandler.Command.class, "runner");

    private GlobalStateAuditor(){}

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
     * Scans all known global Mindustry / Arc hooks and registries for objects still
     * owned by {@code modName} / {@code modLoader}. Returns human-readable leak lines
     * suitable for logging, {@link HotOperationResult#warnings}, and tests.
     */
    public static Seq<String> auditMod(String modName, ClassLoader modLoader){
        Seq<String> leaks = new Seq<>();
        if(modName == null && modLoader == null) return leaks;

        // 1. AsyncCore background processes
        if(Vars.asyncCore != null && Vars.asyncCore.processes != null){
            for(int i = 0; i < Vars.asyncCore.processes.size; i++){
                AsyncProcess p = Vars.asyncCore.processes.get(i);
                if(owned(p, modName, modLoader)){
                    leaks.add("Vars.asyncCore.processes[" + i + "] -> " + p.getClass().getName());
                }
            }
        }

        // 2. NetServer custom handlers & invalidHandler
        if(Vars.netServer != null){
            checkHandlerMap(leaks, "Vars.netServer.customPacketHandlers", fNetServerCustomPacketHandlers, Vars.netServer, modName, modLoader);
            checkHandlerMap(leaks, "Vars.netServer.customBinaryPacketHandlers", fNetServerCustomBinaryPacketHandlers, Vars.netServer, modName, modLoader);
            checkHandlerMap(leaks, "Vars.netServer.logicClientDataHandlers", fNetServerLogicClientDataHandlers, Vars.netServer, modName, modLoader);
            if(Vars.netServer.invalidHandler != null && owned(Vars.netServer.invalidHandler, modName, modLoader)){
                leaks.add("Vars.netServer.invalidHandler -> " + Vars.netServer.invalidHandler.getClass().getName());
            }
            if(Vars.netServer.clientCommands != null){
                Seq<CommandHandler.Command> cmds = Vars.netServer.clientCommands.getCommandList();
                if(cmds != null){
                    for(int i = 0; i < cmds.size; i++){
                        CommandHandler.Command c = cmds.get(i);
                        if(c == null) continue;
                        try{
                            Object runner = fCommandRunner != null ? fCommandRunner.get(c) : null;
                            if(owned(runner, modName, modLoader)){
                                leaks.add("Vars.netServer.clientCommands[" + c.text + "] -> " + runner.getClass().getName());
                            }
                        }catch(Throwable ignored){}
                    }
                }
            }
            if(Vars.netServer.admins != null){
                if(Vars.netServer.admins.chatFilters != null){
                    for(int i = 0; i < Vars.netServer.admins.chatFilters.size; i++){
                        Object f = Vars.netServer.admins.chatFilters.get(i);
                        if(owned(f, modName, modLoader)){
                            leaks.add("Vars.netServer.admins.chatFilters[" + i + "] -> " + f.getClass().getName());
                        }
                    }
                }
                if(Vars.netServer.admins.actionFilters != null){
                    for(int i = 0; i < Vars.netServer.admins.actionFilters.size; i++){
                        Object f = Vars.netServer.admins.actionFilters.get(i);
                        if(owned(f, modName, modLoader)){
                            leaks.add("Vars.netServer.admins.actionFilters[" + i + "] -> " + f.getClass().getName());
                        }
                    }
                }
            }
        }

        // 3. Renderer hooks
        if(Vars.renderer != null){
            if(Vars.renderer.envRenderers != null){
                for(int i = 0; i < Vars.renderer.envRenderers.size; i++){
                    Object er = Vars.renderer.envRenderers.get(i);
                    if(owned(er, modName, modLoader)){
                        leaks.add("Vars.renderer.envRenderers[" + i + "] -> " + er.getClass().getName());
                    }
                }
            }
            if(Vars.renderer.customBackgrounds != null){
                for(var e : Vars.renderer.customBackgrounds.entries()){
                    if(owned(e.value, modName, modLoader)){
                        leaks.add("Vars.renderer.customBackgrounds[" + e.key + "] -> " + e.value.getClass().getName());
                    }
                }
            }
        }

        // 4. Control / Input / App
        if(Vars.control != null && owned(Vars.control.input, modName, modLoader)){
            leaks.add("Vars.control.input -> " + Vars.control.input.getClass().getName());
        }
        if(Core.input != null && Core.input.getInputProcessors() != null){
            Seq<InputProcessor> procs = Core.input.getInputProcessors();
            for(int i = 0; i < procs.size; i++){
                InputProcessor p = procs.get(i);
                if(owned(p, modName, modLoader)){
                    leaks.add("Core.input.processors[" + i + "] -> " + p.getClass().getName());
                }
            }
        }
        if(Core.app != null && Core.app.getListeners() != null){
            Seq<ApplicationListener> ls = Core.app.getListeners();
            for(int i = 0; i < ls.size; i++){
                ApplicationListener l = ls.get(i);
                if(owned(l, modName, modLoader)){
                    leaks.add("Core.app.listeners[" + i + "] -> " + l.getClass().getName());
                }
            }
        }

        // 5. Static fields on Styles, Shaders, Sounds, Musics, Groups
        checkStaticFields(leaks, Styles.class, "Styles", modName, modLoader);
        checkStaticFields(leaks, Shaders.class, "Shaders", modName, modLoader);
        checkStaticFields(leaks, Sounds.class, "Sounds", modName, modLoader);
        checkStaticFields(leaks, Musics.class, "Musics", modName, modLoader);
        checkStaticFields(leaks, Groups.class, "Groups", modName, modLoader);

        // 6. CacheLayer, EntityMapping, LAssembler.customParsers, SaveVersion.customChunks
        if(CacheLayer.all != null){
            for(int i = 0; i < CacheLayer.all.length; i++){
                CacheLayer cl = CacheLayer.all[i];
                if(owned(cl, modName, modLoader)){
                    leaks.add("CacheLayer.all[" + i + "] -> " + cl.getClass().getName());
                }
            }
        }
        if(EntityMapping.nameMap != null){
            for(var e : EntityMapping.nameMap.entries()){
                if(owned(e.value, modName, modLoader)){
                    leaks.add("EntityMapping.nameMap[" + e.key + "] -> " + e.value.getClass().getName());
                }
            }
        }
        if(LAssembler.customParsers != null){
            for(var e : LAssembler.customParsers.entries()){
                if(owned(e.value, modName, modLoader)){
                    leaks.add("LAssembler.customParsers[" + e.key + "] -> " + e.value.getClass().getName());
                }
            }
        }
        if(fSaveCustomChunks != null){
            try{
                OrderedMap<String, ?> map = (OrderedMap<String, ?>)fSaveCustomChunks.get(null);
                if(map != null){
                    for(var e : map.entries()){
                        if(owned(e.value, modName, modLoader)){
                            leaks.add("SaveVersion.customChunks[" + e.key + "] -> " + e.value.getClass().getName());
                        }
                    }
                }
            }catch(Throwable ignored){}
        }

        // 7. Events map
        try{
            ObjectMap<Object, Seq<Cons<?>>> evMap = ModsReflect.getEventsMap();
            if(evMap != null){
                for(var e : evMap.entries()){
                    if(e.value == null) continue;
                    for(int i = 0; i < e.value.size; i++){
                        Cons<?> c = e.value.get(i);
                        if(owned(c, modName, modLoader)){
                            leaks.add("Events[" + e.key + "][" + i + "] -> " + c.getClass().getName());
                        }
                    }
                }
            }
        }catch(Throwable ignored){}

        return leaks;
    }

    /**
     * Runs {@link #auditMod} across all disabled mods that have a journal record in this session.
     */
    public static Seq<String> auditAllUnloaded(mindustry.mod.Mods mods, RegistrationJournal journal){
        Seq<String> allLeaks = new Seq<>();
        if(mods == null || journal == null) return allLeaks;
        Seq<mindustry.mod.Mods.LoadedMod> list = ModsReflect.getModsList(mods);
        for(int i = 0; i < list.size; i++){
            mindustry.mod.Mods.LoadedMod m = list.get(i);
            if(m == null || m.enabled() || HotwireEngine.SELF_MOD_NAME.equals(m.name)) continue;
            if(journal.get(m.name) == null) continue;
            Seq<String> modLeaks = auditMod(m.name, m.loader);
            for(int j = 0; j < modLeaks.size; j++){
                allLeaks.add("[" + m.name + "] " + modLeaks.get(j));
            }
        }
        return allLeaks;
    }

    /**
     * Auto-heals safe global hook collections for {@code modName}/{@code modLoader} and then
     * returns any remaining leaks that could not be safely removed automatically.
     */
    public static Seq<String> auditAndHealMod(String modName, ClassLoader modLoader, GlobalHooksRestorer hooks){
        if(hooks != null){
            try{
                hooks.removeAsyncProcesses(modName, modLoader);
                hooks.restoreNetServerHandlers(modName, modLoader);
                hooks.removeAdminFilters(modName, modLoader);
            }catch(Throwable ignored){}
        }
        return auditMod(modName, modLoader);
    }

    private static void checkHandlerMap(
        Seq<String> leaks,
        String label,
        Field field,
        Object owner,
        String modName,
        ClassLoader modLoader
    ){
        if(field == null || owner == null) return;
        try{
            ObjectMap<String, Seq<?>> map = (ObjectMap<String, Seq<?>>)field.get(owner);
            if(map == null) return;
            for(var e : map.entries()){
                if(e.value == null) continue;
                for(int i = 0; i < e.value.size; i++){
                    Object h = e.value.get(i);
                    if(owned(h, modName, modLoader)){
                        leaks.add(label + "[" + e.key + "][" + i + "] -> " + h.getClass().getName());
                    }
                }
            }
        }catch(Throwable ignored){}
    }

    private static void checkStaticFields(
        Seq<String> leaks,
        Class<?> cls,
        String label,
        String modName,
        ClassLoader modLoader
    ){
        for(Field f : cls.getDeclaredFields()){
            if(!Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
            try{
                f.setAccessible(true);
                Object v = f.get(null);
                if(v != null && owned(v, modName, modLoader)){
                    leaks.add(label + "." + f.getName() + " -> " + v.getClass().getName());
                }
            }catch(Throwable ignored){}
        }
    }

    private static boolean owned(Object obj, String modName, ClassLoader modLoader){
        return obj != null && ModOwnershipResolver.belongsToMod(obj, modName, modLoader);
    }
}
