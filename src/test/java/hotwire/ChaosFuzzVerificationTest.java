package hotwire;

import arc.*;
import arc.files.*;
import arc.struct.*;
import arc.util.*;
import hotwire.core.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.jar.*;

/**
 * Package Г/Е verification: ArchiveValidator safety, DevFileWatcher write-stability debounce,
 * ClassLoader WeakReference leak detection, and real community mod chaos/fuzz toggling.
 */
public final class ChaosFuzzVerificationTest{

    public static void main(String[] args) throws Exception{
        if(args.length < 2){
            throw new IllegalArgumentException("Args: <tempModsDir> <communityModsDir>");
        }
        File tempModsDir = new File(args[0]);
        File communityDir = new File(args[1]);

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
        engine.markClientLoaded();

        testArchiveValidatorAndSelfOverwrite(engine, tempModsDir);
        testDevFileWatcherStabilityDebounce(engine, tempModsDir);
        testClassLoaderWeakRefTracking(engine, tempModsDir);
        testCommunityModsChaosToggle(engine, communityDir);

        System.out.println("CHAOS_FUZZ_PASS");
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    private static void testArchiveValidatorAndSelfOverwrite(HotwireEngine engine, File tempModsDir) throws Exception{
        File parent = tempModsDir.getParentFile();

        // 1. Corrupt ZIP rejected
        File corrupt = new File(parent, "corrupt.zip");
        Files.writeString(corrupt.toPath(), "NOT A REAL ZIP FILE");
        assertTrue(ArchiveValidator.validate(corrupt) != null, "Corrupt ZIP must fail validation");
        assertTrue(!engine.hotInstall(new Fi(corrupt)).success, "hotInstall must reject corrupt ZIP");
        corrupt.delete();

        // 2. ZIP-slip path traversal rejected
        File slip = new File(parent, "slip.zip");
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(slip))){
            jos.putNextEntry(new JarEntry("../evil.txt"));
            jos.write("boom".getBytes("UTF-8"));
            jos.closeEntry();
        }
        String slipErr = ArchiveValidator.validate(slip);
        assertTrue(slipErr != null && slipErr.contains("unsafe path"), "ZIP-slip must be rejected, got: " + slipErr);
        slip.delete();

        // 3. Self-overwrite ("name: hotwire") rejected
        File selfJar = new File(parent, "fake-hotwire.zip");
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(selfJar))){
            jos.putNextEntry(new JarEntry("mod.hjson"));
            jos.write("name: hotwire\nversion: 9.9\nminGameVersion: 146\n".getBytes("UTF-8"));
            jos.closeEntry();
        }
        HotOperationResult selfRes = engine.hotInstall(new Fi(selfJar));
        assertTrue(!selfRes.success && selfRes.errorMessage.contains("HotWire"),
            "hotInstall must block overwriting running HotWire mod, got: " + selfRes.summary());
        selfJar.delete();
    }

    private static void testDevFileWatcherStabilityDebounce(HotwireEngine engine, File tempModsDir) throws Exception{
        File watchZip = new File(tempModsDir.getParentFile(), "watch-debounce.zip");
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(watchZip))){
            jos.putNextEntry(new JarEntry("mod.hjson"));
            jos.write("name: watch-debounce\nversion: 1.0\nminGameVersion: 146\n".getBytes("UTF-8"));
            jos.closeEntry();
        }
        try{
            assertTrue(engine.hotInstall(new Fi(watchZip)).success, "watch-debounce install failed");
            LoadedMod m = engine.findMod("watch-debounce");
            engine.devWatcher().watchInstalledMod(m);
            engine.devWatcher().setEnabled(false); // test pollStable deterministically without timer thread

            File installed = m.file.file();
            long origMtime = installed.lastModified();
            assertTrue(installed.setLastModified(origMtime + 4000L), "bump mtime failed");

            // First stable poll sees new mtime -> stages pending, does NOT fire mid-write reload yet!
            assertTrue(engine.devWatcher().pollStable() == 0, "First pollStable must stage change without reloading mid-write");
            // Second stable poll sees identical (mtime, size) -> fires reload!
            assertTrue(engine.devWatcher().pollStable() == 1, "Second identical pollStable must trigger reload");
        }finally{
            engine.devWatcher().unwatch("watch-debounce");
            engine.hotRemove("watch-debounce");
            watchZip.delete();
        }
    }

    private static void testClassLoaderWeakRefTracking(HotwireEngine engine, File tempModsDir) throws Exception{
        File dummyZip = new File(tempModsDir.getParentFile(), "leak-check.zip");
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(dummyZip))){
            jos.putNextEntry(new JarEntry("mod.hjson"));
            jos.write("name: leak-check\nversion: 1.0\nminGameVersion: 146\n".getBytes("UTF-8"));
            jos.closeEntry();
        }
        try{
            assertTrue(engine.hotInstall(new Fi(dummyZip)).success, "leak-check install failed");
            assertTrue(engine.hotRemove("leak-check").success, "leak-check remove failed");
            Seq<String> leaks = engine.classLoaderRegistry().findLeakedLoaders();
            assertTrue(leaks.isEmpty(), "Expected 0 leaked ClassLoaders after removing content-only mod, got " + leaks);
        }finally{
            dummyZip.delete();
        }
    }

    private static void testCommunityModsChaosToggle(HotwireEngine engine, File communityDir){
        if(!communityDir.exists()) return;
        File[] archives = communityDir.listFiles((d, n) -> n.endsWith(".zip") || n.endsWith(".jar"));
        if(archives == null || archives.length == 0) return;

        int baseItems = Vars.content.items().size;
        int baseBlocks = Vars.content.blocks().size;

        // Deterministic shuffled order
        List<File> list = new ArrayList<>(Arrays.asList(archives));
        Collections.sort(list, Comparator.comparing(File::getName));
        Random rng = new Random(20261231L);
        Collections.shuffle(list, rng);

        List<String> loadedNames = new ArrayList<>();
        for(File f : list){
            HotOperationResult res = engine.hotInstall(new Fi(f));
            if(res.success && res.modName != null){
                loadedNames.add(res.modName);
            }
        }

        // Fire lifecycle events while all loaded mods are active (skip Mods.checkWarnings which expects non-null Vars.ui)
        Events.fire(new WorldLoadEvent());
        Events.fire(new ResizeEvent());

        // Disable in reverse shuffled order
        Collections.reverse(loadedNames);
        for(String name : loadedNames){
            HotOperationResult rm = engine.hotRemove(name);
            assertTrue(rm.success, "Chaos remove failed for '" + name + "': " + rm.summary());
        }

        // Fire events again after EVERY community mod is unloaded — must produce ZERO NoClassDefFoundError!
        Events.fire(new WorldLoadEvent());
        Events.fire(new ResizeEvent());

        assertTrue(Vars.content.items().size == baseItems,
            "Item count drifted after chaos toggle! expected=" + baseItems + " actual=" + Vars.content.items().size);
        assertTrue(Vars.content.blocks().size == baseBlocks,
            "Block count drifted after chaos toggle! expected=" + baseBlocks + " actual=" + Vars.content.blocks().size);
    }
}
