package hotwire.core;

import arc.util.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Best-effort runtime cleanup for live {@link Thread}s, {@link java.util.Timer} threads,
 * and {@link ThreadLocal} entries owned by an unloaded mod (pure-Java, no {@code -javaagent} required).
 * <p>
 * Note: intercepting arbitrary {@code new Thread()} / {@code Executors.new*()} creation upfront
 * still requires JVM bytecode instrumentation ({@code -javaagent}); this class stops/interrupts
 * active threads already belonging to the unloaded mod and detaches their {@code contextClassLoader}
 * so the closed {@link java.net.URLClassLoader} can be garbage-collected.
 */
public final class ThreadCleanup{

    private static final Set<String> SYSTEM_THREAD_NAMES = Set.of(
        "Reference Handler",
        "Finalizer",
        "Signal Dispatcher",
        "Attach Listener",
        "Notification Thread",
        "Common-Cleaner",
        "Monitor Ctrl-Break",
        "main"
    );

    private static boolean threadLocalsAccessWarned;

    private ThreadCleanup(){}

    /**
     * Interrupts live threads belonging to {@code modName}/{@code modLoader}, resets their
     * {@code contextClassLoader}, and best-effort clears owned {@link ThreadLocal} entries.
     */
    public static int unwindThreadsForMod(String modName, ClassLoader modLoader){
        if(modName == null && modLoader == null) return 0;
        Thread current = Thread.currentThread();
        ClassLoader safeLoader = Thread.class.getClassLoader();
        int affected = 0;

        affected += cancelModTimerTasks(modName, modLoader);

        Set<Thread> live = Thread.getAllStackTraces().keySet();
        for(Thread t : live){
            if(t == null || t == current || !t.isAlive()) continue;
            if(SYSTEM_THREAD_NAMES.contains(t.getName())) continue;

            boolean owned = isThreadOwned(t, modName, modLoader);
            if(owned){
                try{
                    if(modLoader != null && t.getContextClassLoader() == modLoader){
                        t.setContextClassLoader(safeLoader);
                    }
                }catch(Throwable err){
                    Log.warn("[HotWire][Teardown] Failed resetting contextClassLoader on thread '@': @", t.getName(), err.getMessage());
                }
                try{
                    t.interrupt();
                    affected++;
                    Log.info("[HotWire] Interrupted lingering thread '@' owned by unloaded mod '@'.", t.getName(), modName);
                }catch(Throwable err){
                    Log.warn("[HotWire][Teardown] Failed interrupting thread '@': @", t.getName(), err.getMessage());
                }
            }

            affected += scrubThreadLocals(t, modName, modLoader);
        }
        return affected;
    }

    /**
     * Cancels scheduled {@link arc.util.Timer.Task} instances owned by {@code modName}/{@code modLoader}
     * on Arc's global {@link arc.util.Timer#instance()} so they cannot execute after ClassLoader close.
     */
    public static int cancelModTimerTasks(String modName, ClassLoader modLoader){
        if(modName == null && modLoader == null) return 0;
        int cancelled = 0;
        try{
            arc.util.Timer timer = arc.util.Timer.instance();
            if(timer == null) return 0;
            Field fTasks = arc.util.Timer.class.getDeclaredField("tasks");
            fTasks.setAccessible(true);
            Object raw = fTasks.get(timer);
            if(!(raw instanceof arc.struct.Seq<?> tasks)) return 0;
            synchronized(tasks){
                for(int i = tasks.size - 1; i >= 0; i--){
                    Object item = tasks.get(i);
                    if(item instanceof arc.util.Timer.Task task && ModOwnershipResolver.belongsToMod(task, modName, modLoader)){
                        try{ task.cancel(); }catch(Throwable ignored){}
                        cancelled++;
                        Log.info("[HotWire] Cancelled lingering Timer.Task '@' owned by unloaded mod '@'.",
                            task.getClass().getName(), modName);
                    }
                }
            }
        }catch(Throwable ignored){
        }
        return cancelled;
    }

    static boolean isThreadOwned(Thread t, String modName, ClassLoader modLoader){
        if(modLoader != null){
            if(t.getClass().getClassLoader() == modLoader) return true;
            try{
                if(t.getContextClassLoader() == modLoader) return true;
            }catch(Throwable ignored){
            }
        }
        // Inspect Thread.target (legacy) and Java 21+ Thread.holder.task
        try{
            Field fHolder = Thread.class.getDeclaredField("holder");
            fHolder.setAccessible(true);
            Object holder = fHolder.get(t);
            if(holder != null){
                Field fTask = holder.getClass().getDeclaredField("task");
                fTask.setAccessible(true);
                Object task = fTask.get(holder);
                if(task != null && ModOwnershipResolver.belongsToMod(task, modName, modLoader)){
                    return true;
                }
            }
        }catch(InaccessibleObjectException | NoSuchFieldException ignored){
        }catch(Throwable ignored){
        }
        return false;
    }

    private static int scrubThreadLocals(Thread t, String modName, ClassLoader modLoader){
        int cleared = 0;
        try{
            Field fMap = Thread.class.getDeclaredField("threadLocals");
            fMap.setAccessible(true);
            Object map = fMap.get(t);
            if(map == null) return 0;

            Field fTable = map.getClass().getDeclaredField("table");
            fTable.setAccessible(true);
            Object[] table = (Object[])fTable.get(map);
            if(table == null) return 0;

            for(int i = 0; i < table.length; i++){
                Object entry = table[i];
                if(entry == null) continue;
                Field fVal = entry.getClass().getDeclaredField("value");
                fVal.setAccessible(true);
                Object val = fVal.get(entry);
                Object key = (entry instanceof java.lang.ref.Reference<?> ref) ? ref.get() : null;
                boolean matchVal = val != null && ModOwnershipResolver.belongsToMod(val, modName, modLoader);
                boolean matchKey = key != null && ModOwnershipResolver.belongsToMod(key, modName, modLoader);
                if(matchVal || matchKey){
                    fVal.set(entry, null);
                    cleared++;
                }
            }
        }catch(InaccessibleObjectException ioe){
            if(!threadLocalsAccessWarned){
                threadLocalsAccessWarned = true;
                Log.warn("[HotWire][Teardown] Java module encapsulation blocked ThreadLocalMap inspection (pass --add-opens java.base/java.lang=ALL-UNNAMED to enable full ThreadLocal scrubbing).");
            }
        }catch(Throwable ignored){
        }
        return cleared;
    }
}
