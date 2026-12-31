package hotwire;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import hotwire.core.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.ui.dialogs.*;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.Files;
import java.util.*;
import arc.util.Timer;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.jar.*;

/**
 * Automated verification harness covering Package A and Package B deliverables:
 * - #1 Vars.ui.* replacement restore (e.g. Vars.ui.schematics)
 * - #2 Vars.* / Renderer.* primitive & object global restore (maxSchematicSize, mobile, zoom, schematics)
 * - #5 Http.exec callback guard suppressing unloaded/quarantined mod errors
 * - #6 CommandHandler mod command unwinding
 * - #11 CrashGuard expanded wrappers (Runnable, Boolp, Timer.Task) + full stacktrace capture + clearAllFaults
 * - #13 hotInstall backup & rollback when an update fails to enable
 * - #14 findEnabledDependents & hotDisableWithDependents
 * - #24 ModRiskScanner pure-Java bytecode scanning of real community mods
 * - #25 ModConflictDetector real cross-mod hook conflict detection
 * - #26 ModProfiles save/load/delete/preset resolution
 * - #28 17-bundle localization parity check for new keys
 */
public final class PackageABVerificationTest{

    public static void main(String[] args) throws Exception{
        if(args.length < 4){
            throw new IllegalArgumentException("Args: <tempModsDir> <realModsDir> <dummyJavaJar> <crashTestJar>");
        }
        File tempModsDir = new File(args[0]);
        File realModsDir = new File(args[1]);
        Fi dummyJavaJar = new Fi(new File(args[2]));
        Fi crashTestJar = new Fi(new File(args[3]));

        Vars.headless = true;
        Vars.loadLocales = false;
        Vars.skipModCode = false;
        Core.settings = new Settings();
        Core.files = new arc.mock.MockFiles();
        Core.app = new arc.mock.MockApplication();
        Vars.dataDirectory = new Fi(tempModsDir.getParentFile());
        Vars.modDirectory = new Fi(tempModsDir);
        Vars.tmpDirectory = new Fi(new File(tempModsDir.getParentFile(), "tmp"));
        Vars.tmpDirectory.mkdirs();
        Vars.tree = new FileTree();
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.state = new GameState();
        Vars.mods = new Mods();

        HotwireModsProxy proxy = HotwireModsProxy.install();
        HotwireEngine engine = proxy.engine();

        testCommandHandlerCleanup();
        testGlobalAndUiFieldRestoration();
        testHttpExecGuard();
        testCrashGuardExpandedWrappers();
        testHotInstallRollbackOnBrokenUpdate(engine, dummyJavaJar, tempModsDir);
        testReverseDependencies(engine, tempModsDir);
        testModRiskScannerAndConflictDetector(realModsDir);
        testModProfiles(engine, tempModsDir);
        testBundleParity();

        System.out.println("PACKAGE_AB_PASS");
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void testCommandHandlerCleanup() throws Exception{
        File srcDir = Files.createTempDirectory("hw-cmd-test").toFile();
        try{
            File pkg = new File(srcDir, "fakecmd");
            pkg.mkdirs();
            File src = new File(pkg, "FakeRunner.java");
            Files.writeString(src.toPath(),
                "package fakecmd;\n" +
                "public class FakeRunner implements arc.util.CommandHandler.CommandRunner<Object> {\n" +
                "    @Override public void accept(String[] args, Object p) {}\n" +
                "}\n"
            );
            String cp = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", cp, "-d", srcDir.getAbsolutePath(), src.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "javac FakeRunner failed");

            try(URLClassLoader cl = new URLClassLoader(new URL[]{srcDir.toURI().toURL()}, PackageABVerificationTest.class.getClassLoader())){
                CommandHandler ch = new CommandHandler("/");
                ch.register("vanilla", "desc", (args, player) -> {});
                @SuppressWarnings("unchecked")
                CommandHandler.CommandRunner<Object> modRunner = (CommandHandler.CommandRunner<Object>)cl.loadClass("fakecmd.FakeRunner").getDeclaredConstructor().newInstance();
                ch.register("modcmd", "desc", modRunner);
                assertTrue(ch.getCommandList().size == 2, "Expected 2 commands registered");

                int removed = GlobalHooksRestorer.removeCommandsFromHandler(ch, "fake-cmd-mod", cl);
                assertTrue(removed == 1, "Expected 1 mod command removed, got " + removed);
                assertTrue(ch.getCommandList().size == 1 && "vanilla".equals(ch.getCommandList().first().text),
                    "Vanilla command must remain intact after removing mod command");
            }
        }finally{
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void testGlobalAndUiFieldRestoration() throws Exception{
        UI prevUi = Vars.ui;
        Renderer prevRenderer = Vars.renderer;
        int prevMaxSchem = Vars.maxSchematicSize;
        boolean prevMobile = Vars.mobile;
        boolean prevTestMobile = Vars.testMobile;
        File srcDir = Files.createTempDirectory("hw-globals-test").toFile();
        try{
            File pkg = new File(srcDir, "fakeui");
            pkg.mkdirs();
            File src = new File(pkg, "FakeSchemDialog.java");
            Files.writeString(src.toPath(),
                "package fakeui;\n" +
                "public class FakeSchemDialog extends mindustry.ui.dialogs.SchematicsDialog {}\n"
            );
            // We allocate FakeSchemDialog with Unsafe to skip Scene2D font init in headless mode
            String cp = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", cp, "-d", srcDir.getAbsolutePath(), src.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "javac FakeSchemDialog failed");

            UI mockUi = allocateInstance(UI.class);
            SchematicsDialog vanillaSchem = allocateInstance(SchematicsDialog.class);
            Field fSchem = UI.class.getDeclaredField("schematics");
            fSchem.setAccessible(true);
            fSchem.set(mockUi, vanillaSchem);
            Vars.ui = mockUi;

            Renderer mockRenderer = allocateInstance(Renderer.class);
            mockRenderer.minZoom = 1.5f;
            mockRenderer.maxZoom = 6.0f;
            mockRenderer.minZoomInGame = 0.5f;
            mockRenderer.maxZoomInGame = 6.0f;
            Vars.renderer = mockRenderer;
            Vars.maxSchematicSize = 64;
            Vars.mobile = false;
            Vars.testMobile = false;

            GlobalHooksRestorer restorer = new GlobalHooksRestorer();
            restorer.captureBaseline();

            try(URLClassLoader cl = new URLClassLoader(new URL[]{srcDir.toURI().toURL()}, PackageABVerificationTest.class.getClassLoader())){
                Object modSchem = allocateInstance(cl.loadClass("fakeui.FakeSchemDialog"));
                restorer.capturePreModSnapshot("scheme-size-mock");
                fSchem.set(mockUi, modSchem);
                Vars.maxSchematicSize = 256;
                Vars.mobile = true;
                Vars.testMobile = true;
                mockRenderer.minZoom = 0.1f;
                mockRenderer.maxZoom = 30f;
                restorer.commitPostModSnapshot("scheme-size-mock");

                int restored = restorer.unwindForMod("scheme-size-mock", cl);
                assertTrue(restored >= 5, "Expected >=5 restored globals/UI fields, got " + restored);
                assertTrue(fSchem.get(mockUi) == vanillaSchem, "Vars.ui.schematics must be restored to vanilla instance");
                assertTrue(Vars.maxSchematicSize == 64, "Vars.maxSchematicSize must be restored to 64, got " + Vars.maxSchematicSize);
                assertTrue(!Vars.mobile && !Vars.testMobile, "Vars.mobile/testMobile must be restored to false");
                assertTrue(mockRenderer.minZoom == 1.5f && mockRenderer.maxZoom == 6.0f, "Renderer zoom must be restored");
            }
        }finally{
            Vars.ui = prevUi;
            Vars.renderer = prevRenderer;
            Vars.maxSchematicSize = prevMaxSchem;
            Vars.mobile = prevMobile;
            Vars.testMobile = prevTestMobile;
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void testHttpExecGuard() throws Exception{
        Field fExec = Http.class.getDeclaredField("exec");
        fExec.setAccessible(true);
        CrashGuard cg = new CrashGuard(null);
        boolean ok = GlobalHooksRestorer.installHttpGuard(cg);
        assertTrue(ok, "Http.exec guard should install cleanly");

        ExecutorService exec = (ExecutorService)fExec.get(null);
        assertTrue(exec != null, "Http.exec must remain non-null");
        assertTrue(exec.getClass().getName().contains("GuardedHttpExecutorService"),
            "Expected GuardedHttpExecutorService on Http.exec, got " + exec.getClass().getName());

        // Ensure throwing NoClassDefFoundError inside a submitted task does NOT break subsequent tasks
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean nextRan = new AtomicBoolean(false);
        exec.execute(() -> { throw new NoClassDefFoundError("simulated/unloaded/Class"); });
        exec.execute(() -> { nextRan.set(true); latch.countDown(); });
        assertTrue(latch.await(5, TimeUnit.SECONDS) && nextRan.get(),
            "Http.exec guard must suppress NoClassDefFoundError and keep executor healthy");
    }

    private static void testCrashGuardExpandedWrappers(){
        CrashGuard cg = new CrashGuard(null);
        AtomicInteger hits = new AtomicInteger(0);

        Runnable bad = cg.wrapRunnable("bad-mod", "timer", () -> {
            hits.incrementAndGet();
            throw new IllegalStateException("boom-runnable");
        });
        bad.run();
        bad.run(); // quarantined now — must not run again
        assertTrue(hits.get() == 1, "Quarantined wrapped Runnable must not execute twice");
        assertTrue(cg.isQuarantined("bad-mod"), "bad-mod must be quarantined");
        String trace = cg.getLastStackTrace("bad-mod");
        assertTrue(trace != null && trace.contains("boom-runnable") && trace.contains("IllegalStateException"),
            "Full stacktrace must be captured for Journal inspection");

        Boolp bp = cg.wrapBoolp("bad-mod", "visibility", () -> true, false);
        assertTrue(!bp.get(), "Quarantined Boolp must return fallback value");

        int cleared = cg.clearAllFaults();
        assertTrue(cleared >= 1 && cg.quarantinedCount() == 0, "clearAllFaults must lift quarantine");

        // Test Timer.Task guard wrapping
        Timer.Task wrapped = Timer.schedule(() -> { throw new RuntimeException("boom-timer"); }, 99f);
        try{
            boolean guarded = cg.guardTimerTask("timer-mod", wrapped);
            assertTrue(guarded, "guardTimerTask must wrap Timer.schedule Runnable");
            wrapped.run();
            assertTrue(cg.isQuarantined("timer-mod"), "Guarded Timer.Task fault must quarantine timer-mod");
        }finally{
            wrapped.cancel();
            cg.clearFault("timer-mod");
        }
    }

    private static void testHotInstallRollbackOnBrokenUpdate(HotwireEngine engine, Fi dummyJavaJar, File tempModsDir) throws Exception{
        HotOperationResult first = engine.hotInstall(dummyJavaJar);
        assertTrue(first.success, "Initial hotInstall failed: " + first.summary());
        assertTrue(engine.findMod("dummy-java-mod") != null && engine.findMod("dummy-java-mod").enabled(),
            "dummy-java-mod must be live before broken update");

        // Create a broken update JAR with the exact same mod name ("dummy-java-mod") that throws in init()
        File brokenJar = new File(tempModsDir.getParentFile(), "dummy-java-mod-broken.jar");
        File srcDir = Files.createTempDirectory("hw-broken-update").toFile();
        try{
            File pkg = new File(srcDir, "broken");
            pkg.mkdirs();
            File src = new File(pkg, "BrokenMod.java");
            Files.writeString(src.toPath(),
                "package broken;\n" +
                "public class BrokenMod extends mindustry.mod.Mod {\n" +
                "    @Override public void init() { throw new RuntimeException(\"Update crash!\"); }\n" +
                "}\n"
            );
            String cp = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", cp, "-d", srcDir.getAbsolutePath(), src.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "javac BrokenMod failed");

            try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(brokenJar))){
                jos.putNextEntry(new JarEntry("mod.hjson"));
                jos.write("name: dummy-java-mod\ndisplayName: Dummy Broken\nmain: broken.BrokenMod\nversion: 9.9\nminGameVersion: 146\n".getBytes("UTF-8"));
                jos.closeEntry();
                jos.putNextEntry(new JarEntry("broken/BrokenMod.class"));
                jos.write(Files.readAllBytes(new File(pkg, "BrokenMod.class").toPath()));
                jos.closeEntry();
            }

            HotOperationResult updateRes = engine.hotInstall(new Fi(brokenJar));
            assertTrue(!updateRes.success, "Broken update must fail");
            assertTrue(updateRes.errorMessage != null && updateRes.errorMessage.contains("rolled back"),
                "Expected rollback confirmation in errorMessage, got: " + updateRes.errorMessage);
            LoadedMod restored = engine.findMod("dummy-java-mod");
            assertTrue(restored != null && restored.enabled(),
                "Previous working dummy-java-mod must be restored and re-enabled after failed update!");
        }finally{
            brokenJar.delete();
            new Fi(srcDir).deleteDirectory();
            engine.hotRemove("dummy-java-mod");
        }
    }

    private static void testReverseDependencies(HotwireEngine engine, File tempModsDir) throws Exception{
        File baseZip = new File(tempModsDir.getParentFile(), "dep-base.zip");
        File childZip = new File(tempModsDir.getParentFile(), "dep-child.zip");
        try{
            try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(baseZip))){
                jos.putNextEntry(new JarEntry("mod.hjson"));
                jos.write("name: dep-base\ndisplayName: Base\nversion: 1.0\nminGameVersion: 146\n".getBytes("UTF-8"));
                jos.closeEntry();
            }
            try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(childZip))){
                jos.putNextEntry(new JarEntry("mod.hjson"));
                jos.write("name: dep-child\ndisplayName: Child\nversion: 1.0\nminGameVersion: 146\ndependencies: [dep-base]\n".getBytes("UTF-8"));
                jos.closeEntry();
            }
            assertTrue(engine.hotInstall(new Fi(baseZip)).success, "dep-base install failed");
            assertTrue(engine.hotInstall(new Fi(childZip)).success, "dep-child install failed");

            Seq<String> deps = engine.findEnabledDependents("dep-base");
            assertTrue(deps.size == 1 && "dep-child".equals(deps.first()),
                "Expected dep-child as active dependent of dep-base, got " + deps);

            HotOperationResult warnDisable = engine.hotDisable("dep-base");
            assertTrue(warnDisable.warnings.contains(w -> w.contains("dep-child")),
                "Disabling dep-base while dep-child is active must emit a warning");

            assertTrue(engine.hotEnable("dep-base").success, "dep-base re-enable failed");
            engine.hotDisableWithDependents("dep-base");
            assertTrue(!engine.findMod("dep-child").enabled() && !engine.findMod("dep-base").enabled(),
                "hotDisableWithDependents must disable both dep-child and dep-base");
        }finally{
            baseZip.delete();
            childZip.delete();
            engine.hotRemove("dep-child");
            engine.hotRemove("dep-base");
        }
    }

    private static File findModArchive(File dir, String exact, String substr){
        File f = new File(dir, exact);
        if(f.exists()) return f;
        File[] list = dir.listFiles((d, n) -> {
            String lo = n.toLowerCase(Locale.ROOT);
            return (lo.endsWith(".zip") || lo.endsWith(".jar")) && lo.contains(substr);
        });
        if(list != null && list.length > 0) return list[0];
        File fallback = new File(new File(System.getProperty("user.dir"), "playground/community-mods"), exact);
        return fallback;
    }

    private static void testModRiskScannerAndConflictDetector(File realModsDir){
        File he = findModArchive(realModsDir, "eb-wilsonhelium.zip", "helium");
        File scheme = findModArchive(realModsDir, "00sunray00scheme-size-port.zip", "scheme-size");
        File nh = findModArchive(realModsDir, "yuria-shikibenewhorizonmod.zip", "newhorizon");

        assertTrue(he.exists() && scheme.exists() && nh.exists(), "Expected community mods in " + realModsDir);

        ModRiskScanner.RiskReport heRep = ModRiskScanner.scanFile("he", he);
        assertTrue(heRep.level == ModRiskScanner.RiskLevel.HIGH, "Helium must scan as HIGH risk, got " + heRep.level);
        assertTrue(heRep.flags.contains(ModRiskScanner.RiskFlag.UNSAFE), "Helium must flag UNSAFE");
        assertTrue(heRep.flags.contains(ModRiskScanner.RiskFlag.GROUPS), "Helium must flag GROUPS");
        assertTrue(heRep.flags.contains(ModRiskScanner.RiskFlag.UI_OVERRIDE), "Helium must flag UI_OVERRIDE");

        ModRiskScanner.RiskReport nhRep = ModRiskScanner.scanFile("new-horizon", nh);
        assertTrue(nhRep.flags.contains(ModRiskScanner.RiskFlag.ENTITY_MAPPING), "New Horizon must flag ENTITY_MAPPING");
        assertTrue(nhRep.flags.contains(ModRiskScanner.RiskFlag.CACHE_LAYER), "New Horizon must flag CACHE_LAYER");
        assertTrue(nhRep.flags.contains(ModRiskScanner.RiskFlag.COMMANDS), "New Horizon must flag COMMANDS");

        // Conflict detection across real scheme-size + new-horizon (both mutate minZoom/maxZoom!)
        LoadedMod mScheme = makeShell("scheme-size", scheme);
        LoadedMod mNh = makeShell("new-horizon", nh);
        Seq<ModConflictDetector.Conflict> conflicts = ModConflictDetector.detect(Seq.with(mScheme, mNh), true);
        assertTrue(!conflicts.isEmpty(), "Expected conflict detected between scheme-size and new-horizon");
    }

    private static LoadedMod makeShell(String name, File file){
        ModMeta meta = new ModMeta();
        meta.name = name;
        LoadedMod m = new LoadedMod(new Fi(file), new Fi(file), null, null, meta);
        m.state = ModState.enabled;
        return m;
    }

    private static void testModProfiles(HotwireEngine engine, File tempModsDir) throws Exception{
        ModProfiles.deleteCustomProfile("TestPreset");
        LoadedMod clientMod = makeShell("client-only", new File(tempModsDir, "c.zip"));
        clientMod.meta.hidden = true;
        LoadedMod contentMod = makeShell("content-only", new File(tempModsDir, "x.zip"));
        contentMod.meta.hidden = false;

        ModProfiles.Profile saved = ModProfiles.saveCurrentProfile("TestPreset", Seq.with(clientMod, contentMod));
        assertTrue(saved != null && saved.enabledMods.size == 2, "Saved profile must contain both enabled mods");
        assertTrue(ModProfiles.allProfiles().contains(p -> p.name.equals("TestPreset")), "Custom profile must persist");

        ObjectSet<String> mpSafe = ModProfiles.resolveTargetEnabled(
            new ModProfiles.Profile(ModProfiles.PRESET_MP_SAFE, true, null), engine, Seq.with(clientMod, contentMod));
        assertTrue(mpSafe.contains("client-only") && !mpSafe.contains("content-only"),
            "MP-Safe preset must include only hidden client-safe mods");

        assertTrue(ModProfiles.deleteCustomProfile("TestPreset"), "Custom profile delete must succeed");
    }

    private static void testBundleParity() throws Exception{
        File bundlesDir = new File(System.getProperty("user.dir"), "hotwire-mod/bundles");
        File[] files = bundlesDir.listFiles((d, n) -> n.startsWith("bundle") && n.endsWith(".properties"));
        assertTrue(files != null && files.length == 17, "Expected 17 bundle files");
        String[] requiredNewKeys = {
            "hotwire.profiles.label", "hotwire.profiles.vanilla", "hotwire.profiles.mp_safe",
            "hotwire.conflicts.banner", "hotwire.deps.title", "hotwire.journal.stacktrace",
            "hotwire.journal.copy_log", "hotwire.journal.risk", "hotwire.journal.hooks"
        };
        for(File f : files){
            String text = Files.readString(f.toPath());
            for(String k : requiredNewKeys){
                assertTrue(text.contains(k + " ="), "Bundle " + f.getName() + " missing key: " + k);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocateInstance(Class<T> cls) throws Exception{
        Field fUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        fUnsafe.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe)fUnsafe.get(null);
        return (T)unsafe.allocateInstance(cls);
    }
}
