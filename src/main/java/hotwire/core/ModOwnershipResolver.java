package hotwire.core;

import arc.struct.*;
import mindustry.*;
import mindustry.mod.Mods.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Resolves mod ownership for runtime objects (Events listeners, Timer tasks, Scene2D Elements,
 * visibility/update callbacks, Time delta providers) across BOTH Java mods (via {@link ClassLoader})
 * and Rhino JavaScript mods (via compiled {@code rhino.gen.<sanitized_mod>_*} classes and
 * interpreted {@code idata.sourceName} metadata).
 */
public final class ModOwnershipResolver{

    private static final int MAX_DEPTH = 6;

    private ModOwnershipResolver(){}

    /**
     * Converts a Mindustry mod internal name (e.g. {@code "time-control"} or {@code "extended-ui"})
     * into Rhino's generated class name prefix ({@code "rhino.gen.time_control_"}).
     */
    public static String rhinoPrefixFor(String modName){
        if(modName == null || modName.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("rhino.gen.");
        for(int i = 0; i < modName.length(); i++){
            char c = modName.charAt(i);
            if((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')){
                sb.append(c);
            }else{
                sb.append('_');
            }
        }
        sb.append('_');
        return sb.toString();
    }

    public static boolean belongsToMod(Object obj, String modName, ClassLoader modLoader){
        if(!belongsToModRaw(obj, modName, modLoader)) return false;
        if(modName != null && Vars.mods != null){
            LoadedMod bestOwner = resolveOwner(obj, Vars.mods.getMods());
            if(bestOwner != null && !modName.equals(bestOwner.name)){
                return false;
            }
        }
        return true;
    }

    private static boolean belongsToModRaw(Object obj, String modName, ClassLoader modLoader){
        if(obj == null || (modName == null && modLoader == null)) return false;
        String rhinoPrefix = rhinoPrefixFor(modName);
        String sourcePrefix = modName == null ? null : (modName + "/");
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return walkMatches(obj, modLoader, rhinoPrefix, sourcePrefix, 0, visited);
    }

    /**
     * Resolves which {@link LoadedMod} owns {@code obj} (excluding HotWire itself), or returns {@code null}.
     */
    public static LoadedMod resolveOwner(Object obj, Seq<LoadedMod> mods){
        if(obj == null || mods == null || mods.isEmpty()) return null;

        // Fast-path: direct Java ClassLoader match
        ClassLoader cl = obj.getClass().getClassLoader();
        if(cl != null && cl != ModOwnershipResolver.class.getClassLoader()){
            for(int i = 0; i < mods.size; i++){
                LoadedMod m = mods.get(i);
                if(m != null && !HotwireEngine.SELF_MOD_NAME.equals(m.name) && m.loader != null && m.loader == cl){
                    return m;
                }
            }
        }

        // General walk: sort by longest mod name first so prefix "foo-bar" matches before "foo"
        Seq<LoadedMod> sorted = mods.copy();
        sorted.sort((a, b) -> {
            int la = (a == null || a.name == null) ? 0 : a.name.length();
            int lb = (b == null || b.name == null) ? 0 : b.name.length();
            return Integer.compare(lb, la);
        });
        for(int i = 0; i < sorted.size; i++){
            LoadedMod m = sorted.get(i);
            if(m == null || HotwireEngine.SELF_MOD_NAME.equals(m.name)) continue;
            if(belongsToModRaw(obj, m.name, m.loader)){
                return m;
            }
        }
        return null;
    }

    private static boolean walkMatches(
        Object obj,
        ClassLoader modLoader,
        String rhinoPrefix,
        String sourcePrefix,
        int depth,
        Set<Object> visited
    ){
        if(obj == null || depth > MAX_DEPTH || !visited.add(obj)) return false;

        Class<?> cls = obj.getClass();
        String clsName = cls.getName();

        // 1. Java ClassLoader ownership
        if(modLoader != null && cls.getClassLoader() == modLoader){
            return true;
        }

        // 2. Rhino compiled JS function/closure ownership (`rhino.gen.<mod>_<file>_js_<n>`)
        if(rhinoPrefix != null && clsName.startsWith(rhinoPrefix)){
            return true;
        }

        // 3. Rhino InterpretedFunction fallback (`getDebuggableView().getSourceName()` starts with `<mod>/`)
        if(sourcePrefix != null && clsName.equals("rhino.InterpretedFunction")){
            try{
                if(obj instanceof rhino.NativeFunction nf){
                    rhino.debug.DebuggableScript dbg = nf.getDebuggableView();
                    if(dbg != null){
                        String srcName = dbg.getSourceName();
                        if(srcName != null && srcName.startsWith(sourcePrefix)){
                            return true;
                        }
                    }
                }
            }catch(Throwable ignored){
            }
        }

        // 4. Unwrap JDK dynamic Proxy (Rhino InterfaceAdapter creates jdk.proxy*.$Proxy*)
        if(Proxy.isProxyClass(cls)){
            try{
                InvocationHandler ih = Proxy.getInvocationHandler(obj);
                if(walkMatches(ih, modLoader, rhinoPrefix, sourcePrefix, depth + 1, visited)){
                    return true;
                }
            }catch(Throwable ignored){
            }
        }

        // 4b. Rhino JavaAdapter classes (`adapter1`, `adapter2`, ... loaded by `rhino.DefiningClassLoader`)
        // Used by Mindustry global.js helpers: cons(...), run(...), boolf(...), boolp(...), prov(...), floatp(...)
        ClassLoader cl = cls.getClassLoader();
        boolean isRhinoAdapter = cl != null
            && cl.getClass().getName().equals("rhino.DefiningClassLoader")
            && clsName.startsWith("adapter");
        if(isRhinoAdapter){
            try{
                Field delegeeF = cls.getDeclaredField("delegee");
                delegeeF.setAccessible(true);
                Object delegee = delegeeF.get(obj);
                if(delegee instanceof rhino.Scriptable sc){
                    Object[] ids = sc.getIds();
                    for(int i = 0; i < ids.length; i++){
                        Object val = ids[i] instanceof String s ? sc.get(s, sc)
                            : (ids[i] instanceof Number n ? sc.get(n.intValue(), sc) : null);
                        if(val != null && val != rhino.Scriptable.NOT_FOUND
                            && walkMatches(val, modLoader, rhinoPrefix, sourcePrefix, depth + 1, visited)){
                            return true;
                        }
                    }
                }
            }catch(Throwable ignored){
            }
            return false;
        }

        // 4c. Rhino NativeObject only when reached directly as a wrapper/delegee: inspect own scriptable properties
        if(clsName.equals("rhino.NativeObject") && obj instanceof rhino.Scriptable sc && depth > 0){
            try{
                Object[] ids = sc.getIds();
                if(ids.length <= 16){
                    for(int i = 0; i < ids.length; i++){
                        Object val = ids[i] instanceof String s ? sc.get(s, sc)
                            : (ids[i] instanceof Number n ? sc.get(n.intValue(), sc) : null);
                        if(val != null && val != rhino.Scriptable.NOT_FOUND
                            && val != obj
                            && !(val instanceof String) && !(val instanceof Number) && !(val instanceof Boolean)
                            && walkMatches(val, modLoader, rhinoPrefix, sourcePrefix, depth + 1, visited)){
                            return true;
                        }
                    }
                }
            }catch(Throwable ignored){
            }
            return false;
        }

        // 5. Only recurse into wrapper/closure types (never walk massive global graphs like Scope/Vars/Table)
        boolean shouldInspectFields =
            clsName.contains("$$Lambda")
            || clsName.startsWith("rhino.")
            || clsName.startsWith("arc.Events")
            || clsName.startsWith("arc.util.Timer")
            || clsName.startsWith("arc.util.Http$")
            || clsName.startsWith("arc.util.CommandHandler$")
            || clsName.startsWith("arc.scene.event.")
            || clsName.startsWith("arc.scene.ui.Dialog$")
            || clsName.startsWith("arc.scene.Element$")
            || clsName.startsWith("hotwire.core.CrashGuard");

        if(!shouldInspectFields
            || clsName.equals("rhino.ImporterTopLevel")
            || clsName.equals("rhino.NativeObject")
            || clsName.equals("rhino.NativeJavaObject")
            || clsName.equals("rhino.JavaMembers")
            || clsName.equals("rhino.SlotMapContainer")
            || clsName.equals("rhino.ContextFactory")){
            return false;
        }

        for(Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()){
            Field[] fields = cur.getDeclaredFields();
            for(int i = 0; i < fields.length; i++){
                Field f = fields[i];
                if(Modifier.isStatic(f.getModifiers())) continue;
                String fn = f.getName();
                // Skip Rhino scope/prototype/table maps that are shared across all scripts
                if(fn.equals("parentScopeObject") || fn.equals("prototypeObject") || fn.equals("boundThis")
                    || fn.equals("slotMap") || fn.equals("associatedValues") || fn.equals("importedPackages")
                    || fn.equals("parent") || fn.equals("topScope") || fn.equals("javaObject") || fn.equals("members")){
                    continue;
                }
                try{
                    f.setAccessible(true);
                    Object val = f.get(obj);
                    if(val == null || val instanceof String || val instanceof Number || val instanceof Boolean) continue;
                    if(walkMatches(val, modLoader, rhinoPrefix, sourcePrefix, depth + 1, visited)){
                        return true;
                    }
                }catch(Throwable ignored){
                }
            }
        }
        return false;
    }
}
