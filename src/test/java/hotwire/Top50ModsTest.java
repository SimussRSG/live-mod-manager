package hotwire;

import arc.*;
import arc.files.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import hotwire.core.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.world.*;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;

/**
 * Isolated Top-50 community mod live hot-enable / hot-disable stress harness.
 * Loads every downloaded mod from {@code playground/top50-mods/}, enables and disables
 * each one through {@link HotwireEngine}, and writes a detailed JSON report to
 * {@code playground/top50-mods/report.json}.
 */
public final class Top50ModsTest{

    public static void main(String[] args) throws Exception{
        if(args.length < 1){
            throw new IllegalArgumentException("Usage: Top50ModsTest <top50-dir>");
        }
        File top50Dir = new File(args[0]);
        if(!top50Dir.isDirectory()){
            throw new IllegalStateException("Missing directory: " + top50Dir);
        }

        // Bootstrap minimal headless Mindustry environment (mirroring HotwireEngineIntegrationTest)
        Path tmpData = java.nio.file.Files.createTempDirectory("hw-top50-data-");
        Vars.headless = true;
        Core.app = new arc.mock.MockApplication();
        Core.files = new arc.mock.MockFiles();
        Core.settings = new arc.mock.MockSettings();
        Core.bundle = I18NBundle.createEmptyBundle();
        Vars.dataDirectory = new Fi(tmpData.toFile());
        Vars.modDirectory = new Fi(tmpData.resolve("mods").toFile());
        Vars.tmpDirectory = new Fi(tmpData.resolve("tmp").toFile());
        Vars.modDirectory.mkdirs();
        Vars.tmpDirectory.mkdirs();
        Vars.tree = new FileTree();
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.state = new GameState();
        Vars.world = new World();
        Vars.net = new mindustry.net.Net(null);
        Vars.platform = new Platform(){
            @Override
            public ClassLoader loadJar(Fi jar, ClassLoader parent) throws Exception{
                return new java.net.URLClassLoader(new java.net.URL[]{jar.file().toURI().toURL()}, parent);
            }
        };
        Vars.mods = new Mods();

        // Install HotWire proxy + engine
        HotwireModsProxy proxy = HotwireModsProxy.install();
        HotwireEngine engine = proxy.engine();
        engine.markClientLoaded();

        // Copy archives into isolated temp mods dir and load as disabled shells
        File[] archives = top50Dir.listFiles((d, n) -> {
            String l = n.toLowerCase(Locale.ROOT);
            return l.endsWith(".jar") || l.endsWith(".zip");
        });
        if(archives == null) archives = new File[0];
        Arrays.sort(archives, Comparator.comparing(File::getName));

        List<String> loadedNames = new ArrayList<>();
        Map<String, String> fileByMod = new LinkedHashMap<>();
        Jval loadErrors = Jval.newArray();

        for(File f : archives){
            Fi dest = Vars.modDirectory.child(f.getName());
            new Fi(f).copyTo(dest);
            try{
                LoadedMod shell = ModsReflect.loadModGuarded(Vars.mods, dest, false, false);
                shell.state = ModState.disabled;
                ModsReflect.getModsList(Vars.mods).add(shell);
                if(!fileByMod.containsKey(shell.name)){
                    loadedNames.add(shell.name);
                    fileByMod.put(shell.name, f.getName());
                }
            }catch(Throwable t){
                Jval e = Jval.newObject();
                e.put("file", f.getName());
                e.put("error", t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()));
                loadErrors.add(e);
            }
        }
        ModsReflect.invalidateOrderedMods(Vars.mods);
        ModsReflect.sortMods(Vars.mods);

        int enableOk = 0, enableFail = 0;
        int disableOk = 0, disableFail = 0;
        int crashCount = 0;
        Jval results = Jval.newArray();

        System.out.println("[Top50Test] Testing " + loadedNames.size() + " mod(s)...");
        for(int i = 0; i < loadedNames.size(); i++){
            String name = loadedNames.get(i);
            String fileName = fileByMod.get(name);
            Jval entry = Jval.newObject();
            entry.put("mod", name);
            entry.put("file", fileName);
            System.out.println("[Top50Test] [" + (i + 1) + "/" + loadedNames.size() + "] " + name + " (" + fileName + ")");

            long t0 = System.currentTimeMillis();
            boolean enOk = false;
            boolean disOk = false;
            String enErr = null;
            String disErr = null;
            int enWarnings = 0;
            int disWarnings = 0;
            int eventsCnt = 0, contentCnt = 0, techCnt = 0, sprCnt = 0, bndCnt = 0, treeCnt = 0;
            boolean clClosed = false;

            try{
                HotOperationResult en = engine.hotEnable(name);
                enOk = en.success;
                enErr = en.errorMessage;
                enWarnings = en.warnings != null ? en.warnings.size : 0;
                eventsCnt = en.eventsAffected;
                contentCnt = en.contentAffected;
                techCnt = en.techNodesAffected;
                sprCnt = en.spritesAffected;
                bndCnt = en.bundlesAffected;
                treeCnt = en.treeFilesAffected;
            }catch(Throwable t){
                crashCount++;
                enErr = "UNCAUGHT: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }

            if(enOk) enableOk++; else enableFail++;

            // Pump a couple of events/frames while enabled (safe no-op if Vars.ui is null)
            try{ Events.fire(new ResizeEvent()); }catch(Throwable ignored){}

            try{
                LoadedMod m = engine.findMod(name);
                if(m != null && m.enabled()){
                    HotOperationResult dis = engine.hotDisable(name);
                    disOk = dis.success;
                    disErr = dis.errorMessage;
                    disWarnings = dis.warnings != null ? dis.warnings.size : 0;
                    clClosed = dis.classLoaderClosed;
                }else{
                    // Already rolled back or disabled
                    disOk = true;
                }
            }catch(Throwable t){
                crashCount++;
                disErr = "UNCAUGHT: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            }

            if(disOk) disableOk++; else disableFail++;

            entry.put("enableOk", enOk);
            entry.put("disableOk", disOk);
            entry.put("durationMs", System.currentTimeMillis() - t0);
            entry.put("events", eventsCnt);
            entry.put("content", contentCnt);
            entry.put("techNodes", techCnt);
            entry.put("sprites", sprCnt);
            entry.put("bundles", bndCnt);
            entry.put("treeFiles", treeCnt);
            entry.put("clClosed", clClosed);
            entry.put("enableWarnings", enWarnings);
            entry.put("disableWarnings", disWarnings);
            if(enErr != null) entry.put("enableError", enErr);
            if(disErr != null) entry.put("disableError", disErr);
            results.add(entry);

            // Also disable any auto-enabled dependency mods so the next mod starts clean
            try{
                Seq<LoadedMod> all = Vars.mods.getMods().copy();
                for(int k = 0; k < all.size; k++){
                    LoadedMod other = all.get(k);
                    if(other != null && other.enabled() && !HotwireEngine.SELF_MOD_NAME.equals(other.name)){
                        engine.hotDisable(other.name);
                    }
                }
            }catch(Throwable ignored){}
        }

        Jval report = Jval.newObject();
        report.put("totalTested", loadedNames.size());
        report.put("loadErrorCount", loadErrors.asArray().size);
        report.put("enableOk", enableOk);
        report.put("enableFail", enableFail);
        report.put("disableOk", disableOk);
        report.put("disableFail", disableFail);
        report.put("uncaughtCrashes", crashCount);
        report.put("loadErrors", loadErrors);
        report.put("results", results);

        File reportFile = new File(top50Dir, "report.json");
        new Fi(reportFile).writeString(report.toString(Jval.Jformat.formatted));
        System.out.println("[Top50Test] SUMMARY: tested=" + loadedNames.size()
            + " enableOk=" + enableOk + " enableFail=" + enableFail
            + " disableOk=" + disableOk + " disableFail=" + disableFail
            + " uncaughtCrashes=" + crashCount);
        System.out.println("[Top50Test] Report: " + reportFile.getAbsolutePath());

        // Cleanup temp dir
        try{ new Fi(tmpData.toFile()).deleteDirectory(); }catch(Throwable ignored){}
        System.exit(crashCount == 0 ? 0 : 1);
    }
}
