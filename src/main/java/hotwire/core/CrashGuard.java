package hotwire.core;

import arc.func.*;
import arc.util.*;
import mindustry.game.EventType.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Runtime crash isolation for hot-loaded and startup-adopted mods.
 * Wraps lifecycle calls, {@link arc.Events} listeners, {@link Runnable}s, and {@link Boolp}
 * callbacks; stores full stacktraces for the Journal inspector; optionally captures deep UI
 * snapshots around {@link ClientLoadEvent} and {@link WorldLoadEvent} so deferred UI widgets
 * are recorded automatically into {@link RegistrationJournal}.
 */
public final class CrashGuard{

    public interface FaultHandler{
        void onModFault(String modName, String phase, Throwable error);
    }

    public interface UiEventHook{
        Object beforeEvent(String modName, Object eventKey);
        void afterEvent(String modName, Object eventKey, Object snapshot);
    }

    private final FaultHandler faultHandler;
    private volatile UiEventHook uiEventHook;
    private final Object stateLock = new Object();
    private final ConcurrentHashMap<String, String> lastFaults = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> lastStackTraces = new ConcurrentHashMap<>();
    private final Set<String> quarantined = ConcurrentHashMap.newKeySet();

    public CrashGuard(FaultHandler faultHandler){
        this.faultHandler = faultHandler;
    }

    public void setUiEventHook(UiEventHook hook){
        this.uiEventHook = hook;
    }

    public boolean isQuarantined(String modName){
        return modName != null && quarantined.contains(modName);
    }

    public String getLastFault(String modName){
        return modName == null ? null : lastFaults.get(modName);
    }

    public String getLastStackTrace(String modName){
        return modName == null ? null : lastStackTraces.get(modName);
    }

    public int quarantinedCount(){
        return quarantined.size();
    }

    public void clearFault(String modName){
        if(modName == null) return;
        synchronized(stateLock){
            quarantined.remove(modName);
            lastFaults.remove(modName);
            lastStackTraces.remove(modName);
        }
    }

    public int clearAllFaults(){
        synchronized(stateLock){
            int count = quarantined.size();
            quarantined.clear();
            lastFaults.clear();
            lastStackTraces.clear();
            return count;
        }
    }

    public Throwable runGuarded(String modName, String phase, Runnable action){
        try{
            action.run();
            return null;
        }catch(Throwable t){
            recordFault(modName, phase, t);
            return t;
        }
    }

    public Runnable wrapRunnable(String modName, String phase, Runnable delegate){
        if(delegate == null) return null;
        if(delegate.getClass().getName().startsWith("hotwire.core.CrashGuard")) return delegate;
        return () -> {
            if(isQuarantined(modName)) return;
            try{
                delegate.run();
            }catch(Throwable t){
                recordFault(modName, phase, t);
                if(faultHandler != null){
                    faultHandler.onModFault(modName, phase, t);
                }
            }
        };
    }

    public Boolp wrapBoolp(String modName, String phase, Boolp delegate, boolean fallback){
        if(delegate == null) return null;
        if(delegate.getClass().getName().startsWith("hotwire.core.CrashGuard")) return delegate;
        return () -> {
            if(isQuarantined(modName)) return fallback;
            try{
                return delegate.get();
            }catch(Throwable t){
                recordFault(modName, phase, t);
                if(faultHandler != null){
                    faultHandler.onModFault(modName, phase, t);
                }
                return fallback;
            }
        };
    }

    /**
     * Wraps a {@code Timer.schedule(Runnable, ...)} task's inner {@code val$task} field with
     * {@link #wrapRunnable} so exceptions or unloaded classes inside repeating timers cannot crash Arc's timer thread.
     */
    public boolean guardTimerTask(String modName, arc.util.Timer.Task task){
        if(task == null) return false;
        String clsName = task.getClass().getName();
        if(!clsName.startsWith("arc.util.Timer$")) return false;
        for(var f : task.getClass().getDeclaredFields()){
            if(f.getType() == Runnable.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())){
                try{
                    f.setAccessible(true);
                    Runnable orig = (Runnable)f.get(task);
                    if(orig != null && !orig.getClass().getName().startsWith("hotwire.core.CrashGuard")){
                        f.set(task, wrapRunnable(modName, "timer", orig));
                        return true;
                    }
                }catch(Throwable ignored){
                }
            }
        }
        return false;
    }

    private static boolean tracksUiForEvent(Object eventKey){
        return eventKey == ClientLoadEvent.class || eventKey == WorldLoadEvent.class;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public Cons<?> wrapEventListener(String modName, Object eventKey, Cons<?> delegate){
        return event -> {
            if(isQuarantined(modName)) return;
            UiEventHook hook = tracksUiForEvent(eventKey) ? uiEventHook : null;
            Object snap = null;
            if(hook != null){
                try{ snap = hook.beforeEvent(modName, eventKey); }catch(Throwable ignored){}
            }
            try{
                ((Cons)delegate).get(event);
            }catch(Throwable t){
                recordFault(modName, "event:" + eventKey, t);
                if(faultHandler != null){
                    faultHandler.onModFault(modName, "event:" + eventKey, t);
                }
            }finally{
                if(hook != null && snap != null){
                    try{ hook.afterEvent(modName, eventKey, snap); }catch(Throwable ignored){}
                }
            }
        };
    }

    public void recordFault(String modName, String phase, Throwable t){
        String msg = phase + " -> " + t.getClass().getSimpleName()
            + (t.getMessage() != null ? ": " + t.getMessage() : "");
        String trace = formatStackTrace(t);
        if(modName != null){
            synchronized(stateLock){
                lastFaults.put(modName, msg);
                lastStackTraces.put(modName, trace);
                quarantined.add(modName);
            }
        }
        Log.err("[HotWire][CrashGuard] Caught fault in mod '" + modName + "' during " + phase, t);
    }

    public static String formatStackTrace(Throwable t){
        if(t == null) return "";
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        t.printStackTrace(pw);
        pw.flush();
        return sw.toString();
    }
}
