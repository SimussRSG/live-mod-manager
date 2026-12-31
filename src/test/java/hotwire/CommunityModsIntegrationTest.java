package hotwire;

import arc.*;
import arc.files.*;
import arc.mock.*;
import arc.scene.style.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.net.*;
import rhino.*;
import rhino.module.*;

import hotwire.core.*;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;

/**
 * Real-world compatibility harness running HotWire v1.0 against the user's downloaded
 * community mods (MI2-Utilities Java, Extended UI JS, Asthosus HJSON planet mod).
 */
public final class CommunityModsIntegrationTest{

    private static void assertTrue(boolean cond, String msg){
        if(!cond){
            throw new AssertionError("COMMUNITY TEST FAILED: " + msg);
        }
    }

    public static void main(String[] args) throws Exception{
        if(args.length < 2){
            throw new IllegalArgumentException("Expected args: <tempModsDir> <communityModsDir>");
        }

        File tempModsDir = new File(args[0]);
        File communityDir = new File(args[1]);

        Core.app = new MockApplication();
        Core.files = new MockFiles();
        Core.graphics = new MockGraphics();
        Core.settings = new Settings();
        Core.settings.setDataDirectory(new Fi(tempModsDir.getParentFile()));
        Core.bundle = I18NBundle.createEmptyBundle();
        mindustry.graphics.CacheLayer.init();

        Version.build = 160;
        Version.revision = 9;
        Version.number = 8;
        Version.type = "official";
        Vars.headless = true;
        Vars.platform = new Platform(){};
        Vars.tree = new FileTree();
        Vars.modDirectory = new Fi(tempModsDir);
        Vars.modDirectory.mkdirs();
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.mods = new Mods();

        int baseItems = Vars.content.items().size;
        int baseBlocks = Vars.content.blocks().size;
        int baseUnits = Vars.content.units().size;
        int baseLoaders = ModsReflect.getChildren(ModsReflect.getMainLoader(Vars.mods)).size;

        HotwireEngine engine = new HotwireEngine(Vars.mods);

        // 1. MI2-Utilities Java (real Java UI/HUD/Shader/Bundle mod)
        Fi mi2 = new Fi(new File(communityDir, "blackdeluxecatmi2-utilities-java.zip"));
        assertTrue(mi2.exists(), "Missing MI2-Utilities archive: " + mi2);
        HotOperationResult mi2In = engine.hotInstall(mi2);
        System.out.println("[Community] MI2 install: " + mi2In.summary());
        assertTrue(mi2In.success, "MI2-Utilities hotInstall failed: " + mi2In.summary());
        assertTrue(mi2In.bundlesAffected > 0, "MI2-Utilities should load bundle keys");
        assertTrue(mi2In.treeFilesAffected > 0, "MI2-Utilities should load shader/tree files");
        assertTrue(engine.isClientOnlySafe(engine.findMod("mi2-utilities-java")), "MI2 should be flagged client-only safe");

        HotOperationResult mi2Out = engine.hotRemove("mi2-utilities-java");
        System.out.println("[Community] MI2 remove: " + mi2Out.summary());
        assertTrue(mi2Out.success, "MI2-Utilities hotRemove failed: " + mi2Out.summary());
        assertTrue(mi2Out.classLoaderClosed, "MI2-Utilities ClassLoader must close cleanly");
        assertTrue(engine.classLoaderRegistry().childCount() == baseLoaders, "ClassLoader count must return to baseline after MI2 remove");

        // 2. Asthosus (real 88 MB planet HJSON mod: 404 content files, 10 bundles, 46 audio, TechTree!)
        Fi asthosus = new Fi(new File(communityDir, "catana791asthosus.zip"));
        assertTrue(asthosus.exists(), "Missing Asthosus archive: " + asthosus);
        HotOperationResult asthIn = engine.hotInstall(asthosus);
        System.out.println("[Community] Asthosus install: " + asthIn.summary());
        assertTrue(asthIn.success, "Asthosus hotInstall failed: " + asthIn.summary());
        assertTrue(asthIn.contentAffected >= 100, "Asthosus should load >=100 content entries, got " + asthIn.contentAffected);
        assertTrue(asthIn.bundlesAffected > 0, "Asthosus should load bundle keys");
        assertTrue(asthIn.treeFilesAffected > 0, "Asthosus should load audio/map tree files");
        assertTrue(Vars.content.items().size > baseItems, "Asthosus must add items to ContentLoader");
        assertTrue(Vars.content.blocks().size > baseBlocks, "Asthosus must add blocks to ContentLoader");

        HotOperationResult asthOut = engine.hotRemove("asthosus");
        System.out.println("[Community] Asthosus remove: " + asthOut.summary());
        assertTrue(asthOut.success, "Asthosus hotRemove failed: " + asthOut.summary());
        Vars.content.logContent();
        assertTrue(Vars.content.items().size == baseItems, "Items must return to vanilla count after Asthosus unload");
        assertTrue(Vars.content.blocks().size == baseBlocks, "Blocks must return to vanilla count after Asthosus unload");
        assertTrue(Vars.content.units().size == baseUnits, "Units must return to vanilla count after Asthosus unload");

        // 3. Extended UI+ (real 50-file Rhino JS mod + 5 bundles!)
        Fi extUi = new Fi(new File(communityDir, "salivionextended-ui.zip"));
        assertTrue(extUi.exists(), "Missing Extended UI archive: " + extUi);
        HotOperationResult extIn = engine.hotInstall(extUi);
        System.out.println("[Community] Extended UI install: " + extIn.summary());
        assertTrue(extIn.success, "Extended UI hotInstall failed: " + extIn.summary());
        assertTrue(extIn.bundlesAffected > 0, "Extended UI should load bundle keys");
        HotOperationResult extOut = engine.hotRemove("extended-ui");
        System.out.println("[Community] Extended UI remove: " + extOut.summary());
        assertTrue(extOut.success, "Extended UI hotRemove failed: " + extOut.summary());

        // 4. Extended UI disable -> re-enable -> unload regression (Rhino global.eui & Require cache cleanup)
        testExtendedUiDisableReenableCycle(engine, extUi, tempModsDir);

        // 5. Mindustry Tool (real Java mod) live hot-install & clean unload/remove
        testMindustryToolLifecycle(engine, new Fi(new File(communityDir, "mindustrytoolmindustrytoolmod.zip")), baseLoaders, tempModsDir);

        // 6. New Horizon (real Java content + planet mod) live hot-install & clean unload/remove
        testNewHorizonLifecycle(engine, new Fi(new File(communityDir, "yuria-shikibenewhorizonmod.zip")), baseItems, baseBlocks, baseUnits, baseLoaders, tempModsDir);

        // 7. Regression: Asthosus ContentParser.readBundle Core.bundle cleanup (0 leaked block.*.name keys)
        testAsthosusContentBundleCleanup(engine, asthosus, tempModsDir);

        // 8. Regression: Batch enable/disable of heavy multi-mod stack (Asthosus + New Horizon + Extended UI)
        testBatchEnableDisableHeavyCommunityMods(engine, asthosus,
            new Fi(new File(communityDir, "yuria-shikibenewhorizonmod.zip")), extUi,
            baseItems, baseBlocks, baseUnits, baseLoaders, tempModsDir);

        // 9. Regression: Real modding-tools-melu (Mod Editor) JS JavaAdapter listener & menu button unwind
        File sandboxModsDir = new File(communityDir.getParentFile(), "data/AppData/Mindustry/mods");
        Fi meluZip = new Fi(new File(sandboxModsDir, "meleychmodding-tools-melu.zip"));
        if(meluZip.exists()){
            testModdingToolsMeluFullUnwind(engine, meluZip, tempModsDir);
        }

        Vars.content.logContent();
        System.out.println("COMMUNITY_MODS_PASS");
    }

    private static void testExtendedUiDisableReenableCycle(
        HotwireEngine engine,
        Fi extUi,
        File tempModsDir
    ){
        HotOperationResult in = engine.hotInstall(extUi);
        System.out.println("[Community] Extended UI (cycle) install: " + in.summary());
        assertTrue(in.success, "Extended UI cycle hotInstall failed: " + in.summary());

        Scripts scripts = Vars.mods.getScripts();
        Scriptable scope = scripts.scope;
        Object g = scope.get("global", scope);
        Scriptable globalObj = (g instanceof Scriptable s) ? s : scope;

        Object euiBefore = globalObj.get("eui", globalObj);
        assertTrue(euiBefore instanceof Scriptable, "Extended UI must define global.eui on initial enable");
        assertTrue(Boolean.TRUE.equals(((Scriptable)euiBefore).get("_loaded", (Scriptable)euiBefore)),
            "global.eui._loaded must be true after initial enable");

        Require req = ModsReflect.getRequire(scripts);
        Map<String, Scriptable> exported = ModsReflect.getRequireExportedModules(req);
        assertTrue(exported != null && hasPrefixedKey(exported.keySet(), "extended-ui/"),
            "Require exportedModuleInterfaces must contain extended-ui modules after enable");

        HotOperationResult dis = engine.hotDisable("extended-ui");
        System.out.println("[Community] Extended UI (cycle) disable: " + dis.summary());
        assertTrue(dis.success, "Extended UI hotDisable failed: " + dis.summary());
        assertTrue(globalObj.get("eui", globalObj) == Scriptable.NOT_FOUND,
            "global.eui must be removed from Rhino scope on hotDisable");
        assertTrue(exported == null || !hasPrefixedKey(exported.keySet(), "extended-ui/"),
            "Require exportedModuleInterfaces must clear extended-ui/* modules on hotDisable");
        Map<String, ?> cache = ModsReflect.getRequireModuleCache(req);
        assertTrue(cache == null || !hasPrefixedKey(cache.keySet(), "extended-ui/"),
            "Require module cache must clear extended-ui/* modules on hotDisable");

        HotOperationResult reen = engine.hotEnable("extended-ui");
        System.out.println("[Community] Extended UI (cycle) re-enable: " + reen.summary());
        assertTrue(reen.success, "Extended UI hotEnable failed after disable: " + reen.summary());
        assertTrue(reen.bundlesAffected > 0, "Extended UI re-enable must reload bundle keys");

        Object euiAfter = globalObj.get("eui", globalObj);
        assertTrue(euiAfter instanceof Scriptable && euiAfter != euiBefore,
            "Extended UI re-enable must re-create global.eui rather than no-op");
        assertTrue(Boolean.TRUE.equals(((Scriptable)euiAfter).get("_loaded", (Scriptable)euiAfter)),
            "global.eui._loaded must be true after re-enable");
        assertTrue(exported != null && hasPrefixedKey(exported.keySet(), "extended-ui/"),
            "Require exportedModuleInterfaces must re-populate extended-ui/* modules on re-enable");

        LoadedMod mod = engine.findMod("extended-ui");
        Fi archive = mod != null ? mod.file : null;
        HotOperationResult out = engine.hotRemove("extended-ui");
        System.out.println("[Community] Extended UI (cycle) remove: " + out.summary());
        assertTrue(out.success, "Extended UI cycle hotRemove failed: " + out.summary());
        assertTrue(globalObj.get("eui", globalObj) == Scriptable.NOT_FOUND,
            "global.eui must be cleaned up after hotRemove");
        assertTrue(archive == null || !archive.exists(), "Extended UI archive must be deleted with zero locks");
        assertNoRemainingModArchives(tempModsDir, "extended-ui");
    }

    private static void testMindustryToolLifecycle(
        HotwireEngine engine,
        Fi modZip,
        int baseLoaders,
        File tempModsDir
    ) throws Exception{
        assertTrue(modZip.exists(), "Missing Mindustry Tool archive: " + modZip);

        // Populate Icon drawables & minimal Net/GameState in headless harness for Mindustry Tool
        Map<Field, Object> savedIcons = new LinkedHashMap<>();
        TextureRegionDrawable dummyIcon = new TextureRegionDrawable();
        for(Field f : Icon.class.getDeclaredFields()){
            if(Modifier.isStatic(f.getModifiers()) && f.getType() == TextureRegionDrawable.class){
                f.setAccessible(true);
                savedIcons.put(f, f.get(null));
                if(f.get(null) == null){
                    f.set(null, dummyIcon);
                    Icon.icons.put(f.getName(), dummyIcon);
                }
            }
        }
        Net prevNet = Vars.net;
        NetClient prevNetClient = Vars.netClient;
        GameState prevState = Vars.state;
        if(Vars.net == null) Vars.net = new Net(Vars.platform.getNet());
        if(Vars.netClient == null) Vars.netClient = new NetClient();
        if(Vars.state == null) Vars.state = new GameState();

        try{
            HotOperationResult in = engine.hotInstall(modZip);
            System.out.println("[Community] Mindustry Tool install: " + in.summary());
            assertTrue(in.success, "Mindustry Tool hotInstall failed: " + in.summary());
            LoadedMod mod = engine.findMod("mindustry-tool");
            assertTrue(mod != null && mod.enabled(), "Mindustry Tool must be enabled after hotInstall");
            assertTrue(engine.isClientOnlySafe(mod), "Mindustry Tool should be flagged client-only safe");
            Fi archive = mod.file;

            HotOperationResult out = engine.hotRemove("mindustry-tool");
            System.out.println("[Community] Mindustry Tool remove: " + out.summary());
            assertTrue(out.success, "Mindustry Tool hotRemove failed: " + out.summary());
            assertTrue(out.classLoaderClosed, "Mindustry Tool ClassLoader must close cleanly");
            assertTrue(engine.classLoaderRegistry().childCount() == baseLoaders,
                "ClassLoader count must return to baseline after Mindustry Tool remove");
            assertTrue(engine.findMod("mindustry-tool") == null, "Mindustry Tool must be removed from Vars.mods");
            assertTrue(archive == null || !archive.exists(), "Mindustry Tool archive must be deleted with zero file locks");
            assertNoRemainingModArchives(tempModsDir, "mindustrytool");
        }finally{
            Vars.net = prevNet;
            Vars.netClient = prevNetClient;
            Vars.state = prevState;
            for(var entry : savedIcons.entrySet()){
                entry.getKey().set(null, entry.getValue());
                if(entry.getValue() == null){
                    Icon.icons.remove(entry.getKey().getName());
                }
            }
        }
    }

    private static void testNewHorizonLifecycle(
        HotwireEngine engine,
        Fi modZip,
        int baseItems,
        int baseBlocks,
        int baseUnits,
        int baseLoaders,
        File tempModsDir
    ) throws Exception{
        assertTrue(modZip.exists(), "Missing New Horizon archive: " + modZip);
        Net prevNet = Vars.net;
        NetClient prevNetClient = Vars.netClient;
        if(Vars.net == null) Vars.net = new Net(Vars.platform.getNet());
        if(Vars.netClient == null) Vars.netClient = new NetClient();
        try{
            HotOperationResult in = engine.hotInstall(modZip);
            System.out.println("[Community] New Horizon install: " + in.summary());
            assertTrue(in.success, "New Horizon hotInstall failed: " + in.summary());
            assertTrue(in.contentAffected >= 50, "New Horizon should load >= 50 content entries, got " + in.contentAffected);
            assertTrue(Vars.content.items().size > baseItems, "New Horizon must add items");
            assertTrue(Vars.content.blocks().size > baseBlocks, "New Horizon must add blocks");
            assertTrue(Vars.content.units().size > baseUnits, "New Horizon must add units");

            LoadedMod mod = engine.findMod("new-horizon");
            assertTrue(mod != null && mod.enabled(), "New Horizon must be enabled after hotInstall");
            Fi archive = mod.file;

            HotOperationResult out = engine.hotRemove("new-horizon");
            System.out.println("[Community] New Horizon remove: " + out.summary());
            assertTrue(out.success, "New Horizon hotRemove failed: " + out.summary());
            assertTrue(out.classLoaderClosed, "New Horizon ClassLoader must close cleanly");
            assertTrue(engine.classLoaderRegistry().childCount() == baseLoaders,
                "ClassLoader count must return to baseline after New Horizon remove");
            assertTrue(Vars.content.items().size == baseItems, "Items must return to baseline after New Horizon remove");
            assertTrue(Vars.content.blocks().size == baseBlocks, "Blocks must return to baseline after New Horizon remove");
            assertTrue(Vars.content.units().size == baseUnits, "Units must return to baseline after New Horizon remove");
            assertTrue(ModsReflect.getCustomPacketHandlers(Vars.netClient).isEmpty(),
                "NetClient text packet handlers must be empty after New Horizon remove");
            assertTrue(ModsReflect.getCustomBinaryPacketHandlers(Vars.netClient).isEmpty(),
                "NetClient binary packet handlers must be empty after New Horizon remove");
            assertTrue(engine.findMod("new-horizon") == null, "New Horizon must be removed from Vars.mods");
            assertTrue(archive == null || !archive.exists(), "New Horizon archive must be deleted with zero file locks");
            assertNoRemainingModArchives(tempModsDir, "newhorizon");
        }finally{
            Vars.net = prevNet;
            Vars.netClient = prevNetClient;
        }
    }

    private static void testAsthosusContentBundleCleanup(
        HotwireEngine engine,
        Fi asthosus,
        File tempModsDir
    ){
        int baseBundleKeys = Core.bundle.getProperties().size;
        HotOperationResult in = engine.hotInstall(asthosus);
        assertTrue(in.success, "Asthosus bundle regression hotInstall failed: " + in.summary());
        assertTrue(Core.bundle.has("block.asthosus-kelp.name"),
            "Asthosus must inject content bundle keys (e.g. block.asthosus-kelp.name) while enabled");

        HotOperationResult dis = engine.hotDisable("asthosus");
        assertTrue(dis.success, "Asthosus bundle regression hotDisable failed: " + dis.summary());
        assertTrue(!Core.bundle.has("block.asthosus-kelp.name"),
            "ContentParser-injected key block.asthosus-kelp.name must be removed on hotDisable");
        assertTrue(Core.bundle.getProperties().size == baseBundleKeys,
            "Core.bundle property count must return to baseline (" + baseBundleKeys + "), got " + Core.bundle.getProperties().size);

        HotOperationResult rm = engine.hotRemove("asthosus");
        assertTrue(rm.success, "Asthosus bundle regression hotRemove failed: " + rm.summary());
        assertTrue(Core.bundle.getProperties().size == baseBundleKeys,
            "Core.bundle property count must remain at baseline after hotRemove");
        assertNoRemainingModArchives(tempModsDir, "asthosus");
    }

    private static void testBatchEnableDisableHeavyCommunityMods(
        HotwireEngine engine,
        Fi asthosusSrc,
        Fi newHorizonSrc,
        Fi extUiSrc,
        int baseItems,
        int baseBlocks,
        int baseUnits,
        int baseLoaders,
        File tempModsDir
    ) throws Exception{
        Net prevNet = Vars.net;
        NetClient prevNetClient = Vars.netClient;
        if(Vars.net == null) Vars.net = new Net(Vars.platform.getNet());
        if(Vars.netClient == null) Vars.netClient = new NetClient();

        Fi dstAsth = new Fi(new File(tempModsDir, "batch-asthosus.zip"));
        Fi dstNh = new Fi(new File(tempModsDir, "batch-newhorizon.zip"));
        Fi dstEui = new Fi(new File(tempModsDir, "batch-extui.zip"));
        try{
            asthosusSrc.copyTo(dstAsth);
            newHorizonSrc.copyTo(dstNh);
            extUiSrc.copyTo(dstEui);

            LoadedMod shAsth = ModsReflect.loadModGuarded(Vars.mods, dstAsth, false, false);
            shAsth.state = ModState.disabled;
            LoadedMod shNh = ModsReflect.loadModGuarded(Vars.mods, dstNh, false, false);
            shNh.state = ModState.disabled;
            LoadedMod shEui = ModsReflect.loadModGuarded(Vars.mods, dstEui, false, false);
            shEui.state = ModState.disabled;
            ModsReflect.getModsList(Vars.mods).addAll(shAsth, shNh, shEui);

            engine.queueTask(HotwireEngine.PendingAction.ENABLE, shAsth.name);
            engine.queueTask(HotwireEngine.PendingAction.ENABLE, shNh.name);
            engine.queueTask(HotwireEngine.PendingAction.ENABLE, shEui.name);
            arc.struct.Seq<HotOperationResult> enRes = engine.applyPendingQueue();
            System.out.println("[Community] Heavy batch enable count: " + enRes.size);
            assertTrue(enRes.size == 3, "Expected 3 batch enable results, got " + enRes.size);
            for(int i = 0; i < enRes.size; i++){
                assertTrue(enRes.get(i).success, "Heavy batch enable failed for " + enRes.get(i).modName + ": " + enRes.get(i).summary());
            }
            assertTrue(Vars.content.items().size > baseItems + 10, "Heavy batch must load items from both Asthosus and New Horizon");
            assertTrue(Vars.content.blocks().size > baseBlocks + 50, "Heavy batch must load blocks from both Asthosus and New Horizon");

            engine.queueTask(HotwireEngine.PendingAction.REMOVE, shAsth.name);
            engine.queueTask(HotwireEngine.PendingAction.REMOVE, shNh.name);
            engine.queueTask(HotwireEngine.PendingAction.REMOVE, shEui.name);
            arc.struct.Seq<HotOperationResult> rmRes = engine.applyPendingQueue();
            assertTrue(rmRes.size == 3, "Expected 3 batch remove results, got " + rmRes.size);
            for(int i = 0; i < rmRes.size; i++){
                assertTrue(rmRes.get(i).success, "Heavy batch remove failed for " + rmRes.get(i).modName + ": " + rmRes.get(i).summary());
            }

            assertTrue(Vars.content.items().size == baseItems, "Items must return to baseline after heavy batch remove");
            assertTrue(Vars.content.blocks().size == baseBlocks, "Blocks must return to baseline after heavy batch remove");
            assertTrue(Vars.content.units().size == baseUnits, "Units must return to baseline after heavy batch remove");
            assertTrue(engine.classLoaderRegistry().childCount() == baseLoaders, "ClassLoaders must return to baseline after heavy batch remove");
            assertNoRemainingModArchives(tempModsDir, "batch-");
        }finally{
            Vars.net = prevNet;
            Vars.netClient = prevNetClient;
            if(dstAsth.exists()) dstAsth.delete();
            if(dstNh.exists()) dstNh.delete();
            if(dstEui.exists()) dstEui.delete();
        }
    }

    private static void testModdingToolsMeluFullUnwind(
        HotwireEngine engine,
        Fi meluZip,
        File tempModsDir
    ){
        HotOperationResult in = engine.hotInstall(meluZip);
        System.out.println("[Community] modding-tools-melu install: " + in.summary());
        assertTrue(in.success, "modding-tools-melu hotInstall failed: " + in.summary());
        assertTrue(in.eventsAffected >= 2,
            "modding-tools-melu must have >= 2 tracked Rhino JavaAdapter events (ClientLoadEvent + Trigger.update), got " + in.eventsAffected);

        HotOperationResult rm = engine.hotRemove("modding-tools-melu");
        System.out.println("[Community] modding-tools-melu remove: " + rm.summary());
        assertTrue(rm.success, "modding-tools-melu hotRemove failed: " + rm.summary());
        assertTrue(rm.eventsAffected >= 2,
            "modding-tools-melu hotRemove must unwind >= 2 Rhino JavaAdapter events, got " + rm.eventsAffected);
        assertNoRemainingModArchives(tempModsDir, "modding-tools-melu");
    }

    private static boolean hasPrefixedKey(Collection<String> keys, String prefix){
        for(String key : keys){
            if(key != null && key.startsWith(prefix)) return true;
        }
        return false;
    }

    private static void assertNoRemainingModArchives(File tempModsDir, String substr){
        File[] files = tempModsDir.listFiles();
        if(files == null) return;
        for(File f : files){
            assertTrue(!f.getName().toLowerCase(Locale.ROOT).contains(substr),
                "Leaked mod archive remained in mods dir: " + f.getName());
        }
    }
}
