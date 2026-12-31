package stress;

import arc.*;
import arc.files.*;
import arc.scene.ui.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import hotwire.*;
import hotwire.core.*;
import hotwire.ui.*;
import mindustry.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Real-GUI automated stress probe launched inside Mindustry v160.9 DesktopLauncher.
 * Exercises HotWire live enable/disable/reload/profiles/dialogs/edge-cases across real
 * OpenGL, Scene2D, and TaskQueue frames, recording every failure/exception into
 * {@code stress-report.json} inside {@code Vars.dataDirectory}.
 */
public class HotwireStressProbe extends Mod{

    private final List<Runnable> steps = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private final List<String> actions = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private int stepIndex = 0;
    private int waitFrames = 0;
    private boolean started = false;
    private boolean finished = false;
    private int totalStepsExecuted = 0;
    private long startTimeMs;

    private static final Set<String> SKIP_MODS = Set.of("hotwire", "zz-hotwire-stress-probe");

    public HotwireStressProbe(){
        Log.info("[StressProbe] constructed!");
    }

    @Override
    public void init(){
        Log.info("[StressProbe] init() called (clientLoaded=@)", Vars.clientLoaded);
        try{
            if(Vars.dataDirectory != null){
                Vars.dataDirectory.child("stress-started.txt").writeString("started=" + System.currentTimeMillis());
            }
        }catch(Throwable ignored){
        }
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            recordError("uncaught:" + t.getName(), e);
            if(prev != null){
                try{ prev.uncaughtException(t, e); }catch(Throwable ignored){}
            }
        });

        Log.info("[StressProbe] init() called (clientLoaded=@)", Vars.clientLoaded);
        Events.on(ClientLoadEvent.class, e -> Core.app.post(this::beginSuite));
        if(Vars.clientLoaded){
            Core.app.post(this::beginSuite);
        }

        Events.run(Trigger.update, this::tick);
    }

    private void beginSuite(){
        if(started) return;
        started = true;
        startTimeMs = System.currentTimeMillis();
        Log.info("[StressProbe] Starting live GUI stress suite...");
        buildPlan();
        waitFrames = 20; // let startup UI settle
    }

    private void recordAction(String msg){
        actions.add(msg);
        Log.info("[StressProbe] @", msg);
    }

    private void recordError(String ctx, Throwable t){
        String msg = ctx + " -> " + t.getClass().getName() + ": " + t.getMessage();
        errors.add(msg);
        Log.err("[StressProbe] ERROR " + msg, t);
    }

    private void safeStep(String label, Runnable r){
        try{
            recordAction(label);
            r.run();
            totalStepsExecuted++;
        }catch(Throwable t){
            recordError(label, t);
            totalStepsExecuted++;
        }
    }

    private void buildPlan(){
        HotwireEngine engine = HotwireMod.engine();
        if(engine == null){
            errors.add("HotwireMod.engine() is null!");
            finishAndExit();
            return;
        }

        // Phase 1: Open HotWire dialog and cycle through vanilla dialogs while all mods are loaded
        steps.add(() -> safeStep("open-hotwire-dialog", () -> {
            HotwireDialog d = HotwireMod.dialog();
            if(d != null){
                d.show();
                d.rebuild();
            }
        }));
        steps.add(() -> safeStep("close-hotwire-dialog", () -> {
            HotwireDialog d = HotwireMod.dialog();
            if(d != null) d.hide();
        }));
        steps.add(() -> safeStep("cycle-dialogs-initial", this::cycleAllVanillaDialogs));

        // Phase 2: Disable EVERY mod one by one (alphabetical) with frame pumps in between
        Seq<String> initialMods = collectTargetModNames();
        for(String name : initialMods){
            steps.add(() -> safeStep("disable:" + name, () -> {
                HotOperationResult res = engine.hotDisable(name);
                if(!res.success){
                    warnings.add("disable failed for " + name + ": " + res.errorMessage);
                }
            }));
        }

        // Phase 3: Torture vanilla UI & events while ALL mods are disabled
        steps.add(() -> safeStep("cycle-dialogs-all-disabled", this::cycleAllVanillaDialogs));
        steps.add(() -> safeStep("events-all-disabled", () -> {
            Events.fire(new ResizeEvent());
            Events.fire(new WorldLoadEvent());
        }));
        steps.add(() -> safeStep("check-net-packet-provs-nonnull-after-disable", this::checkNetPacketProvsNonNull));

        // Phase 4: Re-enable ALL mods via ModProfiles ("All") — exact crash path from crash-report-12_31_2026_17_23_14!
        steps.add(() -> safeStep("profile:All", () -> {
            ModProfiles.Profile allP = new ModProfiles.Profile(ModProfiles.PRESET_ALL, true, null);
            Seq<HotOperationResult> results = ModProfiles.applyProfile(engine, allP);
            for(int i = 0; i < results.size; i++){
                HotOperationResult r = results.get(i);
                if(!r.success){
                    warnings.add("profile All enable failed for " + r.modName + ": " + r.errorMessage);
                }
            }
        }));
        // Wait extra frames for TaskQueue.run() callbacks (NHUI.init, PacketReplacer, Informatis, etc.)
        for(int i = 0; i < 6; i++){
            int frame = i;
            steps.add(() -> safeStep("pump-after-all:" + frame, () -> {
                if(frame == 3) cycleAllVanillaDialogs();
            }));
        }
        steps.add(() -> safeStep("check-net-packet-provs-nonnull-after-all", this::checkNetPacketProvsNonNull));

        // Phase 5: Switch profile -> MP-Safe -> Vanilla -> targeted rapid toggles of historically tricky mods
        steps.add(() -> safeStep("profile:MP-Safe", () -> {
            applyProfileKeepingProbe(engine, ModProfiles.PRESET_MP_SAFE);
        }));
        steps.add(() -> safeStep("cycle-dialogs-mp-safe", this::cycleAllVanillaDialogs));
        steps.add(() -> safeStep("profile:Vanilla", () -> {
            applyProfileKeepingProbe(engine, ModProfiles.PRESET_VANILLA);
        }));
        steps.add(() -> safeStep("cycle-dialogs-vanilla-2", this::cycleAllVanillaDialogs));

        // Targeted stress on historically crashing mods: he, mindustry-tool, scheme-size, claj, modding-tools-melu, test-utils, extended-ui, time-control
        String[] tricky = {"he", "mindustry-tool", "scheme-size", "claj", "modding-tools-melu", "extended-ui", "time-control", "test-utils"};
        for(String name : tricky){
            if(engine.findMod(name) == null) continue;
            steps.add(() -> safeStep("tricky-enable:" + name, () -> {
                HotOperationResult r = engine.hotEnable(name);
                if(!r.success) warnings.add("tricky enable " + name + ": " + r.errorMessage);
            }));
            steps.add(() -> safeStep("tricky-dialogs:" + name, this::cycleAllVanillaDialogs));
            steps.add(() -> safeStep("tricky-disable:" + name, () -> {
                HotOperationResult r = engine.hotDisable(name);
                if(!r.success) warnings.add("tricky disable " + name + ": " + r.errorMessage);
            }));
        }

        // Phase 6: Edge cases ("всё что можно и нельзя")
        steps.add(() -> safeStep("edge:self-disable-blocked", () -> {
            HotOperationResult r = engine.hotDisable("hotwire");
            if(r.success) errors.add("hotwire must NOT allow disabling itself!");
        }));
        steps.add(() -> safeStep("edge:self-remove-blocked", () -> {
            HotOperationResult r = engine.hotRemove("hotwire");
            if(r.success) errors.add("hotwire must NOT allow removing itself!");
        }));
        steps.add(() -> safeStep("edge:corrupt-install-rejected", () -> {
            Fi bad = Vars.tmpDirectory.child("stress-corrupt.zip");
            bad.writeString("not a zip!");
            try{
                HotOperationResult r = engine.hotInstall(bad);
                if(r.success) errors.add("corrupt zip must be rejected!");
            }finally{
                bad.delete();
            }
        }));
        steps.add(() -> safeStep("edge:undo-drain", () -> {
            for(int i = 0; i < 4 && engine.canUndo(); i++){
                engine.undoLast();
            }
        }));
        steps.add(() -> safeStep("edge:check-cl-leaks", () -> {
            Seq<String> leaks = engine.classLoaderRegistry().findLeakedLoaders();
            if(!leaks.isEmpty()){
                warnings.add("Retained unloaded ClassLoader(s): " + leaks.toString(", "));
            }
        }));
        steps.add(() -> safeStep("edge:final-vanilla", () -> {
            applyProfileKeepingProbe(engine, ModProfiles.PRESET_VANILLA);
            cycleAllVanillaDialogs();
        }));
    }

    private void applyProfileKeepingProbe(HotwireEngine engine, String presetName){
        ObjectSet<String> keep = new ObjectSet<>();
        keep.add("zz-hotwire-stress-probe");
        if(ModProfiles.PRESET_MP_SAFE.equals(presetName)){
            for(LoadedMod m : Vars.mods.getMods()){
                if(m != null && !SKIP_MODS.contains(m.name) && engine.isClientOnlySafe(m)){
                    keep.add(m.name);
                }
            }
        }
        ModProfiles.applyProfile(engine, new ModProfiles.Profile(presetName + "-probe", false, keep));
    }

    private Seq<String> collectTargetModNames(){
        Seq<String> names = new Seq<>();
        for(LoadedMod m : Vars.mods.getMods()){
            if(m != null && !SKIP_MODS.contains(m.name)){
                names.add(m.name);
            }
        }
        names.sort();
        return names;
    }

    private void cycleAllVanillaDialogs(){
        if(Vars.ui == null) return;
        Dialog[] dialogs = {
            Vars.ui.mods,
            Vars.ui.database,
            Vars.ui.settings,
            Vars.ui.schematics,
            Vars.ui.research,
            Vars.ui.campaignRules,
            Vars.ui.planet
        };
        for(Dialog d : dialogs){
            if(d == null) continue;
            try{
                d.show();
            }catch(Throwable t){
                recordError("dialog.show:" + d.getClass().getSimpleName(), t);
            }
            try{
                d.clearActions();
                d.hide(null);
            }catch(Throwable t){
                recordError("dialog.hide:" + d.getClass().getSimpleName(), t);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void checkNetPacketProvsNonNull(){
        try{
            Field f = mindustry.net.Net.class.getDeclaredField("packetProvs");
            f.setAccessible(true);
            Seq<arc.func.Prov<?>> provs = (Seq<arc.func.Prov<?>>)f.get(null);
            if(provs == null) return;
            for(int i = 0; i < provs.size; i++){
                arc.func.Prov<?> p = provs.get(i);
                if(p == null){
                    errors.add("Net.packetProvs[" + i + "] is NULL!");
                }else if(p.get() == null){
                    errors.add("Net.packetProvs[" + i + "].get() returned NULL!");
                }
            }
        }catch(Throwable t){
            recordError("checkNetPacketProvsNonNull", t);
        }
    }

    private void tick(){
        if(!started || finished) return;
        if(waitFrames > 0){
            waitFrames--;
            return;
        }
        if(stepIndex >= steps.size()){
            finishAndExit();
            return;
        }
        Runnable step = steps.get(stepIndex++);
        step.run();
        waitFrames = 3; // give Scene2D, GL, and TaskQueue real frames between every action
    }

    private void finishAndExit(){
        if(finished) return;
        finished = true;
        try{
            Jval report = Jval.newObject();
            report.put("ok", errors.isEmpty());
            report.put("durationMs", System.currentTimeMillis() - startTimeMs);
            report.put("stepsExecuted", totalStepsExecuted);
            report.put("errorCount", errors.size());
            report.put("warningCount", warnings.size());
            Jval errArr = Jval.newArray();
            for(String e : errors) errArr.add(e);
            report.put("errors", errArr);
            Jval warnArr = Jval.newArray();
            for(String w : warnings) warnArr.add(w);
            report.put("warnings", warnArr);
            Jval actArr = Jval.newArray();
            for(String a : actions) actArr.add(a);
            report.put("actions", actArr);
            Vars.dataDirectory.child("stress-report.json").writeString(report.toString(Jval.Jformat.formatted));
            Log.info("[StressProbe] FINISHED: steps=@ errors=@ warnings=@", totalStepsExecuted, errors.size(), warnings.size());
        }catch(Throwable t){
            Log.err("[StressProbe] Failed writing stress-report.json", t);
        }
        Core.app.post(() -> Core.app.exit());
    }
}
