package hotwire;

import arc.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.g2d.TextureAtlas.*;
import arc.mock.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.net.*;
import mindustry.type.*;

import hotwire.core.*;
import hotwire.core.HotwireEngine.*;

import java.io.*;
import java.lang.reflect.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.*;

/**
 * Comprehensive JVM integration test harness for HotWire v1.0 running against real Mindustry v160.9 classes:
 * Events, Timers, Content, TechTree, Bundles, FileTree, ClientLoadEvent replay, Pending Queue,
 * Undo, DevFileWatcher, CrashGuard, and Windows file-lock-free hotRemove.
 */
public final class HotwireEngineIntegrationTest{

    private static void assertTrue(boolean cond, String msg){
        if(!cond){
            throw new AssertionError("ASSERTION FAILED: " + msg);
        }
    }

    public static void main(String[] args) throws Exception{
        if(args.length < 4){
            throw new IllegalArgumentException("Expected args: <tempModsDir> <dummyJavaJar> <crashTestJar> <dummyContentZip>");
        }

        File tempModsDir = new File(args[0]);
        Fi dummyJavaJar = new Fi(args[1]);
        Fi crashTestJar = new Fi(args[2]);
        Fi dummyContentZip = new Fi(args[3]);

        // 1. Bootstrap real Mindustry v160.9 headless environment
        Core.app = new MockApplication();
        Core.files = new MockFiles();
        Core.settings = new Settings();
        Core.settings.setDataDirectory(new Fi(tempModsDir.getParentFile()));
        Core.bundle = I18NBundle.createEmptyBundle();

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
        int baseChildLoaders = ModsReflect.getChildren(ModsReflect.getMainLoader(Vars.mods)).size;

        HotwireModsProxy proxy = HotwireModsProxy.install();
        assertTrue(Vars.mods == proxy, "HotwireModsProxy must be installed onto Vars.mods");
        HotwireEngine engine = proxy.engine();
        // Simulate post-boot runtime so targeted ClientLoadEvent replay is active!
        engine.markClientLoaded();

        // 1b. Verify vanilla Mods API (setEnabled/importMod/removeMod/requiresReload/reload) works LIVE with zero restart!
        LoadedMod viaVanillaImport = Vars.mods.importMod(dummyJavaJar, true);
        assertTrue(viaVanillaImport != null && viaVanillaImport.enabled(), "Vanilla Vars.mods.importMod must hot-load live");
        assertTrue(!Vars.mods.requiresReload(), "Vars.mods.requiresReload() must stay false after vanilla importMod");
        Vars.mods.setEnabled(viaVanillaImport, false);
        assertTrue(!Vars.mods.getMod("dummy-java-mod").enabled(), "Vanilla Vars.mods.setEnabled(false) must hot-disable live");
        assertTrue(!Vars.mods.requiresReload(), "Vars.mods.requiresReload() must stay false after vanilla setEnabled(false)");
        Vars.mods.setEnabled(Vars.mods.getMod("dummy-java-mod"), true);
        assertTrue(Vars.mods.getMod("dummy-java-mod").enabled(), "Vanilla Vars.mods.setEnabled(true) must hot-enable live");
        Vars.mods.reload(); // Must NOT exit JVM!
        Vars.mods.removeMod(Vars.mods.getMod("dummy-java-mod"));
        assertTrue(Vars.mods.getMod("dummy-java-mod") == null, "Vanilla Vars.mods.removeMod must hot-remove live");
        assertTrue(!Vars.mods.requiresReload(), "Vars.mods.requiresReload() must stay false after vanilla removeMod");
        Vars.content.logContent();

        // 2. Test hot-installing a Java mod live + targeted ClientLoadEvent replay
        HotOperationResult installJava = engine.hotInstall(dummyJavaJar);
        assertTrue(installJava.success, "hotInstall(dummy-java-mod) failed: " + installJava.summary());
        assertTrue(installJava.eventsAffected == 2, "Expected 2 journaled events, got " + installJava.eventsAffected);
        assertTrue(installJava.timersAffected == 1, "Expected 1 journaled timer, got " + installJava.timersAffected);
        assertTrue(installJava.contentAffected == 1, "Expected 1 journaled content item, got " + installJava.contentAffected);
        assertTrue(!Vars.mods.requiresReload(), "requiresReload must be false after HotWire live install");
        assertTrue(Vars.content.getByName(ContentType.item, "dummy-java-mod-hot-alloy") != null, "hot-alloy item must be registered");

        LoadedMod dummyMod = engine.findMod("dummy-java-mod");
        assertTrue(dummyMod != null && dummyMod.main != null && dummyMod.loader != null, "dummy-java-mod must be active");
        java.util.concurrent.atomic.AtomicInteger hits =
            (java.util.concurrent.atomic.AtomicInteger)dummyMod.main.getClass().getField("triggerHits").get(null);
        // ClientLoadEvent listener inside DummyHotMod increments triggerHits on replay!
        assertTrue(hits.get() == 1, "Expected ClientLoadEvent replay to fire once on post-boot hot-load, got " + hits.get());

        Events.fire(Trigger.update);
        assertTrue(hits.get() == 2, "Trigger.update listener must fire while mod is enabled");

        // 3. Test hot-installing a JSON/HJSON content mod with Bundles + FileTree shaders
        HotOperationResult installContent = engine.hotInstall(dummyContentZip);
        assertTrue(installContent.success, "hotInstall(dummy-content-mod) failed: " + installContent.summary());
        assertTrue(Vars.content.getByName(ContentType.item, "dummy-content-mod-hotwire-crystal") != null, "hotwire-crystal must be registered");
        assertTrue(installContent.bundlesAffected >= 2, "Expected >=2 bundle keys loaded, got " + installContent.bundlesAffected);
        assertTrue(Core.bundle.has("hotwire.test.greeting"), "Bundle key must exist in Core.bundle after hot-load");
        assertTrue(installContent.treeFilesAffected >= 1, "Expected >=1 FileTree file loaded, got " + installContent.treeFilesAffected);
        assertTrue(ModsReflect.getFileTreeFiles(Vars.tree).containsKey("shaders/hotwire-dummy.frag"), "Shader must be in Vars.tree after hot-load");

        // 4. Test hot-unloading the Java mod (creating a gap in item IDs that HotWire must re-compact!)
        ClassLoader oldLoader = dummyMod.loader;
        HotOperationResult disableJava = engine.hotDisable("dummy-java-mod");
        assertTrue(disableJava.success, "hotDisable(dummy-java-mod) failed: " + disableJava.summary());
        assertTrue(disableJava.classLoaderClosed, "ClassLoader must be detached and closed");
        assertTrue(!engine.classLoaderRegistry().contains(oldLoader), "Old ClassLoader must be detached");
        assertTrue(Vars.content.getByName(ContentType.item, "dummy-java-mod-hot-alloy") == null, "hot-alloy must be removed");
        Vars.content.logContent();

        int hitsAfterUnload = hits.get();
        Events.fire(Trigger.update);
        assertTrue(hits.get() == hitsAfterUnload, "Trigger.update listener must NOT fire after hot-unload");

        // 5. Test Undo stack (re-enables dummy-java-mod automatically!)
        assertTrue(engine.canUndo(), "Undo stack must record the disable operation");
        HotOperationResult undoRes = engine.undoLast();
        assertTrue(undoRes.success, "undoLast() failed: " + undoRes.summary());
        assertTrue(engine.findMod("dummy-java-mod").enabled(), "undoLast() must restore dummy-java-mod to enabled");

        // 6. Test Pending Queue batch execution
        engine.queueTask(PendingAction.RELOAD, "dummy-java-mod");
        engine.queueTask(PendingAction.DISABLE, "dummy-content-mod");
        assertTrue(engine.pendingQueue().size == 2, "Expected 2 queued tasks");
        Seq<HotOperationResult> batchRes = engine.applyPendingQueue();
        assertTrue(batchRes.size == 2 && batchRes.get(0).success && batchRes.get(1).success, "Batch queue apply failed");
        assertTrue(!Core.bundle.has("hotwire.test.greeting"), "Bundle key must be removed after hot-unload");
        assertTrue(!ModsReflect.getFileTreeFiles(Vars.tree).containsKey("shaders/hotwire-dummy.frag"), "Shader must be removed from Vars.tree after hot-unload");
        Vars.content.logContent();

        // 7. Test DevFileWatcher detects mtime change and triggers auto-reload
        LoadedMod watchedMod = engine.findMod("dummy-java-mod");
        engine.devWatcher().watchInstalledMod(watchedMod);
        assertTrue(engine.devWatcher().isWatching("dummy-java-mod"), "Mod must be watched");
        File modFile = watchedMod.file.file();
        assertTrue(modFile.setLastModified(modFile.lastModified() + 5000L), "Failed to bump mtime for watcher test");
        int triggered = engine.devWatcher().pollOnce();
        assertTrue(triggered == 1, "DevFileWatcher must detect mtime change and trigger 1 reload, got " + triggered);
        assertTrue(engine.devWatcher().targets().first().reloadCount == 1, "WatchTarget reloadCount must be 1");
        engine.devWatcher().setEnabled(false);

        // 8. Test CrashGuard rollback on a crashing mod
        HotOperationResult crashRes = engine.hotInstall(crashTestJar);
        assertTrue(!crashRes.success, "Crashing mod must fail install cleanly");
        assertTrue(engine.crashGuard().isQuarantined("crash-test-mod"), "Crashing mod must be quarantined");
        assertTrue(engine.findMod("crash-test-mod") == null, "Failed hotInstall must roll back mod entry cleanly");

        // 9. Test hotRemove deletes both files cleanly on Windows (zero lock leaks!)
        assertTrue(engine.hotRemove("dummy-java-mod").success, "hotRemove(dummy-java-mod) failed");
        assertTrue(engine.hotRemove("dummy-content-mod").success, "hotRemove(dummy-content-mod) failed");
        Vars.content.logContent();
        assertTrue(Vars.content.items().size == baseItems, "Item count must return cleanly to vanilla baseline");
        assertTrue(engine.classLoaderRegistry().childCount() == baseChildLoaders, "ClassLoader count must return to baseline");

        // 10. Self-protection check
        assertTrue(!engine.hotDisable(HotwireEngine.SELF_MOD_NAME).success, "HotWire must refuse to disable itself");

        // 11. Regression: hotInstall over already-enabled mod cleanly unloads old instance first
        testHotInstallOverwriteUnloadsOldInstance(engine, dummyJavaJar, baseItems, baseChildLoaders);

        // 12. Regression: DevFileWatcher thread-safe pollOnce + single RELOAD notification
        testDevFileWatcherThreadSafeAndSingleNotification(engine, dummyJavaJar);

        // 13. Regression: ModDownloader rejects invalid/traversal/non-GitHub repo slugs cleanly
        testModDownloaderRejectsInvalidRepos(engine);

        // 14. Regression: BundleHotPatcher / hotRemove leaves zero file locks on Windows
        testBundleHotPatcherAndHotRemoveZeroFileLocks(engine, dummyContentZip, tempModsDir);

        // 15. Regression: AtlasHotPatcher drawables eviction & orphanKeys prefix safety
        testAtlasHotPatcherDrawablesAndOrphanPrefixSafety(tempModsDir);

        // 16. Regression: RegistrationJournal NetClient custom packet handler snapshot/unwind
        testNetClientPacketHandlerUnwind(engine);

        // 17. Regression: AtlasHotPatcher sprites-override restoration & enable/disable spr count parity
        testAtlasHotPatcherSpritesOverrideAndDisableParity(engine, tempModsDir);

        // 18. Regression: Circular mod dependency rejected cleanly without StackOverflowError
        testCircularDependencyRejected(engine, tempModsDir);

        // 19. Regression: ModDownloader rejects embedded userinfo in HTTPS URLs
        testModDownloaderRejectsUserInfoUrl();

        // 20. Regression: SectorInfo.items (ItemSeq) and Block.itemFilter resync after hot-adding/removing items
        testSectorInfoItemSeqAndBlockFilterResync(engine, dummyJavaJar);

        // 21. Regression: All 17 localization bundles parse cleanly with 100% key parity
        testAllLocalizationBundlesValidAndComplete(dummyJavaJar);

        // 22. Regression: ModOwnershipResolver longest-prefix match avoids JS foo vs foo-bar collision
        testModOwnershipResolverLongestPrefixWins(tempModsDir);

        // 23. Regression: ContentArrayResync prunes removed SectorInfo.contentIcon and bestCoreType
        testContentArrayResyncPrunesRemovedSectorRefs(engine, dummyJavaJar);

        // 24. Regression: ItemModule.take() with high takeRotation & LiquidModule.current after shrink
        testItemModuleTakeRotationAndLiquidModuleResync(engine, dummyJavaJar);

        // 25. Regression: AtlasHotPatcher no whiteTex binding & shared batch GPU texture refcounting
        testAtlasHotPatcherNoWhiteTexBindingAndBatchSharedPages(engine, tempModsDir);

        // 26. Regression: GlobalHooksRestorer restores replaced Groups.* EntityGroup & Net.packetProvs
        testGlobalHooksRestorerGroupsAndNetPackets();

        // 27. Regression: ModOwnershipResolver matches Rhino JavaAdapter (adapter* / NativeObject delegee)
        testRhinoJavaAdapterOwnershipAndMenuButtonCleanup(tempModsDir);

        // 28. Regression: TaskQueue pending Core.app.post cleanup & desktopButtons @play preservation
        testTaskQueuePurgeAndDesktopPlayButtonPreservation();

        // 29. Regression: Dialog$5 (shown) / Element$4 (clicked) ownership & hidden Vars.ui.* dialog hook cleanup
        testHiddenDialogShownListenerAndOpenModDialogCleanup();

        System.out.println("HOTWIRE_INTEGRATION_PASS");
    }

    private static void testHotInstallOverwriteUnloadsOldInstance(
        HotwireEngine engine,
        Fi dummyJavaJar,
        int baseItems,
        int baseChildLoaders
    ) throws Exception{
        int baseTimers = ModsReflect.getTimerTasks().size;

        HotOperationResult first = engine.hotInstall(dummyJavaJar);
        assertTrue(first.success, "Initial hotInstall failed: " + first.summary());
        LoadedMod mod1 = engine.findMod("dummy-java-mod");
        assertTrue(mod1 != null && mod1.main != null && mod1.loader != null, "First dummy-java-mod must be active");
        ClassLoader loader1 = mod1.loader;
        AtomicInteger hits1 = (AtomicInteger)mod1.main.getClass().getField("triggerHits").get(null);
        int hits1BeforeReinstall = hits1.get();
        assertTrue(hits1BeforeReinstall == 1, "Expected 1 initial ClientLoadEvent hit, got " + hits1BeforeReinstall);

        HotOperationResult update = engine.hotInstall(dummyJavaJar);
        assertTrue(update.success, "Overwrite hotInstall failed: " + update.summary());
        LoadedMod mod2 = engine.findMod("dummy-java-mod");
        assertTrue(mod2 != null && mod2 != mod1 && mod2.enabled(), "New LoadedMod instance must be active after overwrite hotInstall");
        assertTrue(mod2.loader != null && mod2.loader != loader1, "Overwrite hotInstall must create a fresh ClassLoader");
        assertTrue(!engine.classLoaderRegistry().contains(loader1), "Old ClassLoader must be detached on overwrite hotInstall");
        assertTrue(engine.classLoaderRegistry().childCount() == baseChildLoaders + 1, "No duplicate ClassLoader may leak on overwrite");
        assertTrue(Vars.content.items().size == baseItems + 1, "No duplicate Content items may leak on overwrite");
        assertTrue(ModsReflect.getTimerTasks().size == baseTimers + 1, "Old Timer task must be cancelled on overwrite");

        AtomicInteger hits2 = (AtomicInteger)mod2.main.getClass().getField("triggerHits").get(null);
        assertTrue(hits2.get() == 1, "Fresh instance must receive ClientLoadEvent replay once, got " + hits2.get());

        Events.fire(Trigger.update);
        assertTrue(hits1.get() == hits1BeforeReinstall, "Old mod instance Trigger.update listener leaked after overwrite hotInstall");
        assertTrue(hits2.get() == 2, "New mod instance Trigger.update listener must fire, got " + hits2.get());

        HotOperationResult rm = engine.hotRemove("dummy-java-mod");
        assertTrue(rm.success, "Cleanup hotRemove failed after overwrite test: " + rm.summary());
        assertTrue(Vars.content.items().size == baseItems, "Item count must return to baseline after overwrite cleanup");
        assertTrue(engine.classLoaderRegistry().childCount() == baseChildLoaders, "ClassLoader count must return to baseline");
        assertTrue(ModsReflect.getTimerTasks().size == baseTimers, "Timer task count must return to baseline");
    }

    private static void testDevFileWatcherThreadSafeAndSingleNotification(HotwireEngine engine, Fi dummyJavaJar) throws Exception{
        HotOperationResult install = engine.hotInstall(dummyJavaJar);
        assertTrue(install.success, "hotInstall for watcher concurrency test failed: " + install.summary());

        AtomicInteger reloadNotifications = new AtomicInteger(0);
        AtomicInteger totalTriggered = new AtomicInteger(0);
        try{
            engine.setOnNotification(res -> {
                if(res != null && "RELOAD".equals(res.action)){
                    reloadNotifications.incrementAndGet();
                }
            });

            LoadedMod watched = engine.findMod("dummy-java-mod");
            assertTrue(watched != null && watched.file != null, "Watched mod must exist");
            engine.devWatcher().watchInstalledMod(watched);
            File modFile = watched.file.file();
            assertTrue(modFile.setLastModified(modFile.lastModified() + 5000L), "Failed to bump mtime for concurrent watcher test");

            int threads = 4;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            Seq<Future<?>> futures = new Seq<>();
            for(int i = 0; i < threads; i++){
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    if(idx == threads - 1){
                        // Concurrent reader exercising lock synchronization alongside pollOnce
                        engine.devWatcher().targets();
                        engine.devWatcher().isWatching("dummy-java-mod");
                    }
                    totalTriggered.addAndGet(engine.devWatcher().pollOnce());
                    return null;
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS), "Watcher threads failed to start");
            go.countDown();
            for(int i = 0; i < futures.size; i++){
                futures.get(i).get(15, TimeUnit.SECONDS);
            }
            pool.shutdownNow();

            assertTrue(totalTriggered.get() == 1, "Concurrent pollOnce must trigger exactly 1 reload, got " + totalTriggered.get());
            assertTrue(reloadNotifications.get() == 1, "Auto-reload must emit exactly 1 RELOAD notification, got " + reloadNotifications.get());
            assertTrue(engine.devWatcher().targets().size == 1 && engine.devWatcher().targets().first().reloadCount == 1,
                "WatchTarget reloadCount must be exactly 1");
        }finally{
            engine.setOnNotification(null);
            engine.devWatcher().setEnabled(false);
            engine.devWatcher().unwatch("dummy-java-mod");
            engine.hotRemove("dummy-java-mod");
        }
    }

    private static void testModDownloaderRejectsInvalidRepos(HotwireEngine engine){
        String[] invalidRepos = {
            null,
            "",
            "   ",
            "noslash",
            "../escape",
            "owner/..",
            "owner/repo/extra",
            "https://evil.com/owner/repo",
            "ftp://github.com/owner/repo",
            "owner/repo?query=1",
            "owner/repo#fragment"
        };

        for(String badRepo : invalidRepos){
            AtomicReference<HotOperationResult> callbackResult = new AtomicReference<>();
            engine.downloader().downloadAndHotInstall(badRepo, status -> {}, callbackResult::set);
            HotOperationResult res = callbackResult.get();
            assertTrue(res != null, "ModDownloader must invoke completion callback for invalid repo: " + badRepo);
            assertTrue(!res.success, "ModDownloader must reject invalid repo: " + badRepo);
            assertTrue("BROWSE_INSTALL".equals(res.action), "Expected BROWSE_INSTALL action on rejection, got " + res.action);
        }
    }

    private static void testBundleHotPatcherAndHotRemoveZeroFileLocks(
        HotwireEngine engine,
        Fi dummyContentZip,
        File tempModsDir
    ){
        Fi scratchCopy = new Fi(new File(tempModsDir.getParentFile(), "bundle-lock-check.zip"));
        dummyContentZip.copyTo(scratchCopy);
        try{
            HotOperationResult install = engine.hotInstall(scratchCopy);
            assertTrue(install.success, "hotInstall(bundle-lock-check) failed: " + install.summary());
            assertTrue(Core.bundle.has("hotwire.test.greeting"), "Bundle key must exist after hotInstall");

            LoadedMod loaded = engine.findMod("dummy-content-mod");
            assertTrue(loaded != null && loaded.file != null, "Loaded mod archive must exist");
            Fi installedArchive = loaded.file;

            assertTrue(engine.hotDisable("dummy-content-mod").success, "hotDisable failed before re-enable");
            assertTrue(!Core.bundle.has("hotwire.test.greeting"), "Bundle key must be removed after hotDisable");
            assertTrue(engine.hotEnable("dummy-content-mod").success, "hotEnable failed after bundle disable");
            assertTrue(Core.bundle.has("hotwire.test.greeting"), "Bundle key must be restored after hotEnable");

            HotOperationResult remove = engine.hotRemove("dummy-content-mod");
            assertTrue(remove.success, "hotRemove must succeed with zero file locks: " + remove.summary());
            assertTrue(!installedArchive.exists(), "Installed mod archive must be deleted immediately by hotRemove");
            assertTrue(!Core.bundle.has("hotwire.test.greeting"), "Bundle key must be cleaned up after hotRemove");
        }finally{
            scratchCopy.delete();
        }
    }

    private static void testAtlasHotPatcherDrawablesAndOrphanPrefixSafety(File tempModsDir){
        Fi dummyRoot = new Fi(new File(tempModsDir.getParentFile(), "atlas-test-root"));
        dummyRoot.mkdirs();

        TextureAtlas prevAtlas = Core.atlas;
        Graphics prevGraphics = Core.graphics;
        boolean prevHeadless = Vars.headless;
        try{
            TextureAtlas atlas = new TextureAtlas();
            Core.atlas = atlas;
            if(Core.graphics == null){
                Core.graphics = new MockGraphics();
            }
            Vars.headless = false;

            ModMeta fooMeta = new ModMeta();
            fooMeta.name = "foo";
            ModMeta addonMeta = new ModMeta();
            addonMeta.name = "foo-addon";

            LoadedMod fooMod = new LoadedMod(dummyRoot, dummyRoot, null, null, fooMeta);
            LoadedMod addonMod = new LoadedMod(dummyRoot, dummyRoot, null, null, addonMeta);
            addonMod.state = ModState.enabled;

            AtlasHotPatcher patcher = new AtlasHotPatcher();

            // 1. Journaled SpriteEntry eviction removes stale Drawable cache entry
            AtlasRegion trackedReg = new AtlasRegion();
            trackedReg.name = "foo-turret";
            trackedReg.width = 16;
            trackedReg.height = 16;
            atlas.getRegionMap().put("foo-turret", trackedReg);
            atlas.getRegions().add(trackedReg);
            assertTrue(atlas.drawable("foo-turret") != null, "Drawable must resolve before unload");
            assertTrue(atlas.getDrawables().containsKey("foo-turret"), "Drawables cache must contain foo-turret");

            RegistrationJournal.ModRecord rec = new RegistrationJournal.ModRecord("foo");
            rec.sprites.add(new RegistrationJournal.SpriteEntry("foo-turret", trackedReg, null));
            int evictedCount = patcher.unloadModSprites(fooMod, rec, new Seq<>());
            assertTrue(evictedCount >= 1, "Expected >= 1 sprite unloaded, got " + evictedCount);
            assertTrue(!atlas.getRegionMap().containsKey("foo-turret"), "Region must be removed from regionMap");
            assertTrue(!atlas.getDrawables().containsKey("foo-turret"), "Drawables cache must not retain stale foo-turret");

            // 2. Startup orphanKeys sweep removes foo-* but preserves foo-addon-* belonging to another enabled mod
            AtlasRegion fooStartup = new AtlasRegion();
            fooStartup.name = "foo-wall";
            fooStartup.width = 16;
            fooStartup.height = 16;
            AtlasRegion addonStartup = new AtlasRegion();
            addonStartup.name = "foo-addon-wall";
            addonStartup.width = 16;
            addonStartup.height = 16;
            atlas.getRegionMap().put("foo-wall", fooStartup);
            atlas.getRegions().add(fooStartup);
            atlas.getRegionMap().put("foo-addon-wall", addonStartup);
            atlas.getRegions().add(addonStartup);
            atlas.drawable("foo-wall");
            atlas.drawable("foo-addon-wall");

            patcher.unloadModSprites(fooMod, null, Seq.with(fooMod, addonMod));
            assertTrue(!atlas.getRegionMap().containsKey("foo-wall"), "Orphan foo-wall sprite must be removed");
            assertTrue(!atlas.getDrawables().containsKey("foo-wall"), "Orphan foo-wall drawable must be evicted");
            assertTrue(atlas.getRegionMap().containsKey("foo-addon-wall"), "Unloading foo must NOT remove foo-addon-wall");
            assertTrue(atlas.getDrawables().containsKey("foo-addon-wall"), "Unloading foo must NOT evict foo-addon-wall drawable");
        }finally{
            Core.atlas = prevAtlas;
            Core.graphics = prevGraphics;
            Vars.headless = prevHeadless;
            dummyRoot.deleteDirectory();
        }
    }

    private static void testNetClientPacketHandlerUnwind(HotwireEngine engine){
        Net prevNet = Vars.net;
        NetClient prevNetClient = Vars.netClient;
        try{
            if(Vars.net == null) Vars.net = new Net(Vars.platform.getNet());
            Vars.netClient = new NetClient();
            RegistrationJournal journal = engine.journal();
            RegistrationJournal.Snapshot snap = journal.captureSnapshot();
            Vars.netClient.addPacketHandler("override_check", msg -> {});
            Vars.netClient.addBinaryPacketHandler("override_bin", bytes -> {});
            journal.commitDiff("net-test-mod", snap, null);

            assertTrue(Vars.netClient.getPacketHandlers("override_check").size == 1,
                "Text packet handler must be registered");
            assertTrue(Vars.netClient.getBinaryPacketHandlers("override_bin").size == 1,
                "Binary packet handler must be registered");

            int[] unwound = journal.unwindEventsAndTimers("net-test-mod", null);
            assertTrue(unwound[0] >= 2, "Expected >= 2 packet handlers unwound, got " + unwound[0]);
            assertTrue(Vars.netClient.getPacketHandlers("override_check").isEmpty(),
                "Text packet handler must be unwound cleanly");
            assertTrue(Vars.netClient.getBinaryPacketHandlers("override_bin").isEmpty(),
                "Binary packet handler must be unwound cleanly");
            journal.removeRecord("net-test-mod");
        }finally{
            Vars.net = prevNet;
            Vars.netClient = prevNetClient;
        }
    }

    private static void testAtlasHotPatcherSpritesOverrideAndDisableParity(HotwireEngine engine, File tempModsDir) throws Exception{
        GL20 prevGl = Core.gl;
        GL20 prevGl20 = Core.gl20;
        TextureAtlas prevAtlas = Core.atlas;
        Graphics prevGraphics = Core.graphics;
        boolean prevHeadless = Vars.headless;

        File sprZip = new File(tempModsDir.getParentFile(), "spr-override-parity-test.zip");
        Texture whiteTex = null;
        try{
            AtomicInteger nextTexId = new AtomicInteger(100);
            GL20 mockGl = (GL20)Proxy.newProxyInstance(
                GL20.class.getClassLoader(),
                new Class<?>[]{GL20.class},
                (proxyObj, method, args) -> {
                    String n = method.getName();
                    if("glGenTexture".equals(n)) return nextTexId.getAndIncrement();
                    if("glGenTextures".equals(n) && args != null && args.length == 2 && args[1] instanceof IntBuffer buf){
                        int count = (Integer)args[0];
                        for(int i = 0; i < count; i++) buf.put(nextTexId.getAndIncrement());
                        return null;
                    }
                    if("glGetIntegerv".equals(n) && args != null && args.length == 2 && args[1] instanceof IntBuffer buf){
                        buf.put(0, 4096);
                        return null;
                    }
                    Class<?> rt = method.getReturnType();
                    if(rt == int.class) return 0;
                    if(rt == boolean.class) return false;
                    if(rt == float.class) return 0f;
                    return null;
                }
            );
            Core.gl = mockGl;
            Core.gl20 = mockGl;
            if(Core.graphics == null) Core.graphics = new MockGraphics();
            Vars.headless = false;

            TextureAtlas liveAtlas = new TextureAtlas();
            Pixmap whitePm = new Pixmap(4, 4);
            whitePm.fill(Color.white);
            whiteTex = new Texture(whitePm);
            whitePm.dispose();
            AtlasRegion whiteReg = new AtlasRegion(whiteTex, 0, 0, 4, 4);
            whiteReg.name = "white";
            AtlasRegion errReg = new AtlasRegion(whiteTex, 0, 0, 4, 4);
            errReg.name = "error";
            AtlasRegion logoReg = new AtlasRegion(whiteTex, 0, 0, 4, 4);
            logoReg.name = "logo";
            liveAtlas.getRegionMap().put("white", whiteReg);
            liveAtlas.getRegionMap().put("error", errReg);
            liveAtlas.getRegionMap().put("logo", logoReg);
            liveAtlas.getRegions().addAll(whiteReg, errReg, logoReg);
            liveAtlas.getTextures().add(whiteTex);
            Core.atlas = liveAtlas;

            Pixmap pngPm = new Pixmap(8, 8);
            pngPm.fill(Color.valueOf("10b981"));
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            PixmapIO.PngWriter writer = new PixmapIO.PngWriter();
            try{
                writer.write(baos, pngPm);
            }finally{
                pngPm.dispose();
                writer.dispose();
            }
            byte[] png = baos.toByteArray();

            try(ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(sprZip))){
                zos.putNextEntry(new ZipEntry("mod.hjson"));
                zos.write("name: \"spr-parity-mod\"\ndisplayName: \"Spr Parity Mod\"\nversion: \"1.0\"\nminGameVersion: 146".getBytes("UTF-8"));
                zos.closeEntry();
                for(String entryName : new String[]{"sprites/a.png", "sprites/b.png", "sprites/c.png", "sprites-override/logo.png"}){
                    zos.putNextEntry(new ZipEntry(entryName));
                    zos.write(png);
                    zos.closeEntry();
                }
            }

            HotOperationResult en = engine.hotInstall(new Fi(sprZip));
            assertTrue(en.success, "spr-parity-mod hotInstall failed: " + en.summary());
            assertTrue(en.spritesAffected == 4, "Expected 4 spritesAffected on enable, got " + en.spritesAffected);
            assertTrue(liveAtlas.getRegionMap().get("logo") != logoReg, "logo must be overridden on enable");

            HotOperationResult dis = engine.hotDisable("spr-parity-mod");
            assertTrue(dis.success, "spr-parity-mod hotDisable failed: " + dis.summary());
            assertTrue(dis.spritesAffected == 4,
                "Disable sprite count must match enable (4), got " + dis.spritesAffected);
            assertTrue(liveAtlas.getRegionMap().get("logo") == logoReg,
                "logo must be restored to custom previousRegion without vanilla fallback overwrite");

            HotOperationResult rm = engine.hotRemove("spr-parity-mod");
            assertTrue(rm.success, "spr-parity-mod hotRemove failed: " + rm.summary());
            assertTrue(rm.spritesAffected == 0,
                "hotRemove on already-disabled mod must report 0 spritesAffected, got " + rm.spritesAffected);
        }finally{
            if(whiteTex != null){
                try{ whiteTex.dispose(); }catch(Throwable ignored){}
            }
            Core.gl = prevGl;
            Core.gl20 = prevGl20;
            Core.atlas = prevAtlas;
            Core.graphics = prevGraphics;
            Vars.headless = prevHeadless;
            sprZip.delete();
        }
    }

    private static void testCircularDependencyRejected(HotwireEngine engine, File tempModsDir) throws Exception{
        File modA = new File(tempModsDir.getParentFile(), "cycle-dep-a.zip");
        File modB = new File(tempModsDir.getParentFile(), "cycle-dep-b.zip");
        try(ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(modA))){
            zos.putNextEntry(new ZipEntry("mod.hjson"));
            zos.write("name: \"cycle-dep-a\"\nversion: \"1.0\"\nminGameVersion: 146\ndependencies: [\"cycle-dep-b\"]".getBytes("UTF-8"));
            zos.closeEntry();
        }
        try(ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(modB))){
            zos.putNextEntry(new ZipEntry("mod.hjson"));
            zos.write("name: \"cycle-dep-b\"\nversion: \"1.0\"\nminGameVersion: 146\ndependencies: [\"cycle-dep-a\"]".getBytes("UTF-8"));
            zos.closeEntry();
        }

        LoadedMod shellA = ModsReflect.loadModGuarded(Vars.mods, new Fi(modA), false, false);
        shellA.state = ModState.disabled;
        LoadedMod shellB = ModsReflect.loadModGuarded(Vars.mods, new Fi(modB), false, false);
        shellB.state = ModState.disabled;
        ModsReflect.getModsList(Vars.mods).addAll(shellA, shellB);

        try{
            HotOperationResult res = engine.hotEnable("cycle-dep-a");
            assertTrue(!res.success, "Circular dependency must fail cleanly instead of succeeding");
            assertTrue(res.errorMessage != null && res.errorMessage.contains("Circular mod dependency detected"),
                "Expected 'Circular mod dependency detected', got: " + res.errorMessage);
        }finally{
            ModsReflect.getModsList(Vars.mods).remove(shellA, true);
            ModsReflect.getModsList(Vars.mods).remove(shellB, true);
            modA.delete();
            modB.delete();
        }
    }

    private static void testModDownloaderRejectsUserInfoUrl() throws Exception{
        Method mUrl = ModDownloader.class.getDeclaredMethod("isValidGitHubDownloadUrl", String.class);
        mUrl.setAccessible(true);
        assertTrue(!(Boolean)mUrl.invoke(null, "https://user@github.com/a/b.zip"),
            "isValidGitHubDownloadUrl must reject user@github.com");
        assertTrue(!(Boolean)mUrl.invoke(null, "https://user:pass@objects.githubusercontent.com/a/b.zip"),
            "isValidGitHubDownloadUrl must reject user:pass@objects.githubusercontent.com");
        assertTrue((Boolean)mUrl.invoke(null, "https://github.com/owner/repo/releases/download/v1/mod.zip"),
            "isValidGitHubDownloadUrl must allow valid github.com HTTPS URL");
    }

    private static void testSectorInfoItemSeqAndBlockFilterResync(HotwireEngine engine, Fi dummyJavaJar) throws Exception{
        // Pick a real vanilla sector whose SectorInfo.items was created at vanilla item count (22)
        Planet serpulo = Planets.serpulo;
        assertTrue(serpulo != null && serpulo.sectors != null && !serpulo.sectors.isEmpty(), "Serpulo sectors must exist");
        Sector sector = serpulo.sectors.first();
        sector.info = new mindustry.game.SectorInfo();
        sector.info.items.add(Items.copper, 42);

        // Hot-install a mod that adds a new Item (grows items().size from 22 to 23)
        HotOperationResult in = engine.hotInstall(dummyJavaJar);
        assertTrue(in.success, "hotInstall for SectorInfo resync test failed: " + in.summary());
        try{
            // Calling JsonIO.write(sector.info) invokes ItemSeq.write — previously threw ArrayIndexOutOfBoundsException!
            String json = mindustry.io.JsonIO.write(sector.info);
            assertTrue(json != null && json.contains("copper"), "Serialized SectorInfo must preserve copper count");
            assertTrue(sector.info.items.get(Items.copper) == 42, "Copper count must survive ItemSeq resize");

            // Vanilla blocks' itemFilter must also match the grown items().size
            assertTrue(Blocks.conveyor.itemFilter.length == Vars.content.items().size,
                "Vanilla Block.itemFilter length must match new items().size");
        }finally{
            HotOperationResult rm = engine.hotRemove("dummy-java-mod");
            assertTrue(rm.success, "hotRemove cleanup failed: " + rm.summary());
        }

        // After unloading back down to vanilla count, serialization & Block.itemFilter must still match cleanly
        String jsonAfter = mindustry.io.JsonIO.write(sector.info);
        assertTrue(jsonAfter != null && jsonAfter.contains("copper"), "Serialized SectorInfo after unload must succeed");
        assertTrue(Blocks.conveyor.itemFilter.length == Vars.content.items().size,
            "Vanilla Block.itemFilter length must shrink back cleanly after unload");
    }

    private static void testAllLocalizationBundlesValidAndComplete(Fi dummyJavaJar) throws Exception{
        // Locate hotwire-mod/bundles relative to hotwire-mod/build/test-mods/dummy-java-mod.jar
        Fi bundlesDir = dummyJavaJar.parent().parent().parent().child("bundles");
        assertTrue(bundlesDir.exists() && bundlesDir.isDirectory(),
            "hotwire-mod/bundles directory must exist at " + bundlesDir.absolutePath());

        String[] expectedFiles = {
            "bundle.properties",
            "bundle_ru.properties",
            "bundle_es.properties",
            "bundle_zh_CN.properties",
            "bundle_zh_TW.properties",
            "bundle_ar.properties",
            "bundle_tr.properties",
            "bundle_fr.properties",
            "bundle_de.properties",
            "bundle_pt_BR.properties",
            "bundle_uk_UA.properties",
            "bundle_pl.properties",
            "bundle_ja.properties",
            "bundle_ko.properties",
            "bundle_it.properties",
            "bundle_id_ID.properties",
            "bundle_vi.properties"
        };

        ObjectMap<String, String> baseProps = new ObjectMap<>();
        arc.util.io.PropertiesUtils.load(baseProps, bundlesDir.child("bundle.properties").reader("UTF-8"));
        assertTrue(baseProps.size >= 85, "Expected >= 85 base localization keys, got " + baseProps.size);

        for(String fileName : expectedFiles){
            Fi f = bundlesDir.child(fileName);
            assertTrue(f.exists(), "Missing localization bundle: " + fileName);
            ObjectMap<String, String> locProps = new ObjectMap<>();
            arc.util.io.PropertiesUtils.load(locProps, f.reader("UTF-8"));
            for(ObjectMap.Entry<String, String> e : baseProps){
                String val = locProps.get(e.key);
                assertTrue(val != null && !val.trim().isEmpty(),
                    "Bundle " + fileName + " missing or empty key: " + e.key);
            }
        }

        // Verify HotwireI18n fallback & bundle formatting
        I18NBundle prevBundle = Core.bundle;
        try{
            Core.bundle = I18NBundle.createEmptyBundle();
            assertTrue("Fallback".equals(hotwire.ui.HotwireI18n.tr("hotwire.nonexistent", "Fallback")),
                "HotwireI18n.tr must return fallback when key missing");
            assertTrue("Queued Disable for 'foo'".equals(
                hotwire.ui.HotwireI18n.trf("hotwire.nonexistent", "Queued {0} for ''{1}''", "Disable", "foo")),
                "HotwireI18n.trf fallback must substitute placeholders and unescape quotes");

            Core.bundle.getProperties().putAll(baseProps);
            assertTrue("Install JAR/ZIP".equals(hotwire.ui.HotwireI18n.tr("hotwire.btn.install", "X")),
                "HotwireI18n.tr must read loaded Core.bundle property");
        }finally{
            Core.bundle = prevBundle;
        }
    }

    private static void testModOwnershipResolverLongestPrefixWins(File tempModsDir){
        Fi dummyRoot = new Fi(new File(tempModsDir.getParentFile(), "ownership-prefix-dummy"));
        dummyRoot.mkdirs();
        try{
            ModMeta shortMeta = new ModMeta();
            shortMeta.name = "foo";
            ModMeta longMeta = new ModMeta();
            longMeta.name = "foo-bar";

            LoadedMod shortMod = new LoadedMod(dummyRoot, dummyRoot, null, null, shortMeta);
            LoadedMod longMod = new LoadedMod(dummyRoot, dummyRoot, null, null, longMeta);
            shortMod.state = ModState.enabled;
            longMod.state = ModState.enabled;

            // Put shorter "foo" BEFORE "foo-bar" in Vars.mods list to verify descending length sort
            Seq<LoadedMod> list = ModsReflect.getModsList(Vars.mods);
            list.add(shortMod);
            list.add(longMod);
            try{
                // Compile a real Rhino JS function with sourceName "foo-bar/scripts/main.js" (compiled + interpreted)
                rhino.Context cx = rhino.Context.enter();
                try{
                    rhino.Scriptable scope = cx.initStandardObjects();
                    // 1. Compiled JS closure (`rhino.gen.foo_bar_scripts_main_js_*`)
                    cx.setOptimizationLevel(0);
                    Object compiledFn = cx.evaluateString(scope, "(function(){ return 1; })", "foo-bar/scripts/main.js", 1);
                    assertTrue(ModOwnershipResolver.resolveOwner(compiledFn, list) == longMod,
                        "resolveOwner must attribute compiled foo-bar JS function to 'foo-bar', not shorter 'foo'");
                    assertTrue(ModOwnershipResolver.belongsToMod(compiledFn, "foo-bar", null),
                        "belongsToMod must return true for actual owner 'foo-bar'");
                    assertTrue(!ModOwnershipResolver.belongsToMod(compiledFn, "foo", null),
                        "belongsToMod must NOT falsely match shorter prefix 'foo' for 'foo-bar' compiled JS");

                    // 2. Interpreted JS closure (`rhino.InterpretedFunction` with `idata.sourceName`)
                    cx.setOptimizationLevel(-1);
                    Object interpFn = cx.evaluateString(scope, "(function(){ return 2; })", "foo-bar/scripts/main.js", 1);
                    assertTrue(ModOwnershipResolver.resolveOwner(interpFn, list) == longMod,
                        "resolveOwner must attribute interpreted foo-bar JS function to 'foo-bar'");
                    assertTrue(!ModOwnershipResolver.belongsToMod(interpFn, "foo", null),
                        "belongsToMod must NOT falsely match shorter prefix 'foo' for 'foo-bar' interpreted JS");
                }finally{
                    rhino.Context.exit();
                }

                // Also verify vanilla objects return null
                assertTrue(ModOwnershipResolver.resolveOwner(new Object(), list) == null,
                    "Vanilla Object must not be attributed to any mod");
            }finally{
                list.remove(shortMod, true);
                list.remove(longMod, true);
            }
        }finally{
            dummyRoot.deleteDirectory();
        }
    }

    private static void testContentArrayResyncPrunesRemovedSectorRefs(HotwireEngine engine, Fi dummyJavaJar){
        Planet serpulo = Planets.serpulo;
        Sector sector = serpulo.sectors.first();
        sector.info = new mindustry.game.SectorInfo();

        HotOperationResult in = engine.hotInstall(dummyJavaJar);
        assertTrue(in.success, "hotInstall for SectorInfo ref pruning test failed: " + in.summary());
        Item modItem = Vars.content.items().peek();
        assertTrue(modItem != null && modItem.minfo != null && modItem.minfo.mod != null && "dummy-java-mod".equals(modItem.minfo.mod.name),
            "Expected newly registered item from dummy-java-mod");
        sector.info.contentIcon = modItem;

        HotOperationResult rm = engine.hotRemove("dummy-java-mod");
        assertTrue(rm.success, "hotRemove for SectorInfo ref pruning test failed: " + rm.summary());
        assertTrue(sector.info.contentIcon == null,
            "ContentArrayResync must null out SectorInfo.contentIcon referencing a hot-unloaded mod item");
    }

    private static void testItemModuleTakeRotationAndLiquidModuleResync(HotwireEngine engine, Fi dummyJavaJar) throws Exception{
        int baseItems = Vars.content.items().size;
        int baseLiquids = Vars.content.liquids().size;

        HotOperationResult in = engine.hotInstall(dummyJavaJar);
        assertTrue(in.success, "hotInstall for ItemModule/LiquidModule resync test failed: " + in.summary());
        try{
            mindustry.world.modules.ItemModule itemMod = new mindustry.world.modules.ItemModule();
            itemMod.add(Items.copper, 3);
            Item modItem = Vars.content.items().peek();
            itemMod.add(modItem, 5);

            // Simulate high takeRotation from before mod unload (caused Index 54 out of bounds for length 54 in ItemModule.take!)
            Field rotF = mindustry.world.modules.ItemModule.class.getDeclaredField("takeRotation");
            rotF.setAccessible(true);
            rotF.setInt(itemMod, baseItems * 2 + 1);

            mindustry.world.modules.LiquidModule liqMod = new mindustry.world.modules.LiquidModule();
            Liquid syntheticRemovedLiq = new Liquid("synthetic-removed-liq");
            syntheticRemovedLiq.id = (short)(baseLiquids + 5);
            Field curF = mindustry.world.modules.LiquidModule.class.getDeclaredField("current");
            curF.setAccessible(true);
            curF.set(liqMod, syntheticRemovedLiq);

            // Shrink back to vanilla counts via ContentArrayResync
            ContentArrayResync.resyncItemModule(itemMod, baseItems);
            ContentArrayResync.resyncLiquidModule(liqMod, baseLiquids);

            // Previously threw ArrayIndexOutOfBoundsException in ItemModule.take()!
            Item taken = itemMod.take();
            assertTrue(taken == Items.copper, "ItemModule.take() must succeed and return copper after shrink, got " + taken);
            assertTrue(itemMod.total() == 2, "ItemModule.total() must be recomputed cleanly after truncating removed items, got " + itemMod.total());

            // Previously threw ArrayIndexOutOfBoundsException in LiquidModule.currentAmount()!
            float amt = liqMod.currentAmount();
            assertTrue(amt == 0f && liqMod.current() != null && liqMod.current().id < baseLiquids,
                "LiquidModule.current must fall back to valid vanilla liquid after shrink");
        }finally{
            HotOperationResult rm = engine.hotRemove("dummy-java-mod");
            assertTrue(rm.success, "hotRemove cleanup failed after ItemModule test: " + rm.summary());
        }
    }

    private static void testAtlasHotPatcherNoWhiteTexBindingAndBatchSharedPages(HotwireEngine engine, File tempModsDir) throws Exception{
        GL20 prevGl = Core.gl;
        GL20 prevGl20 = Core.gl20;
        TextureAtlas prevAtlas = Core.atlas;
        Graphics prevGraphics = Core.graphics;
        boolean prevHeadless = Vars.headless;

        File zipA = new File(tempModsDir, "batch-tex-a.zip");
        File zipB = new File(tempModsDir, "batch-tex-b.zip");
        Texture whiteTex = null;
        try{
            AtomicInteger nextTexId = new AtomicInteger(500);
            GL20 mockGl = (GL20)Proxy.newProxyInstance(
                GL20.class.getClassLoader(),
                new Class<?>[]{GL20.class},
                (proxyObj, method, args) -> {
                    String n = method.getName();
                    if("glGenTexture".equals(n)) return nextTexId.getAndIncrement();
                    if("glGenTextures".equals(n) && args != null && args.length == 2 && args[1] instanceof IntBuffer buf){
                        int count = (Integer)args[0];
                        for(int i = 0; i < count; i++) buf.put(nextTexId.getAndIncrement());
                        return null;
                    }
                    if("glGetIntegerv".equals(n) && args != null && args.length == 2 && args[1] instanceof IntBuffer buf){
                        buf.put(0, 4096);
                        return null;
                    }
                    Class<?> rt = method.getReturnType();
                    if(rt == int.class) return 0;
                    if(rt == boolean.class) return false;
                    if(rt == float.class) return 0f;
                    return null;
                }
            );
            Core.gl = mockGl;
            Core.gl20 = mockGl;
            if(Core.graphics == null) Core.graphics = new MockGraphics();
            Vars.headless = false;

            TextureAtlas liveAtlas = new TextureAtlas();
            Pixmap whitePm = new Pixmap(4, 4);
            whitePm.fill(Color.white);
            whiteTex = new Texture(whitePm);
            whitePm.dispose();
            AtlasRegion whiteReg = new AtlasRegion(whiteTex, 0, 0, 4, 4);
            whiteReg.name = "white";
            AtlasRegion errReg = new AtlasRegion(whiteTex, 0, 0, 4, 4);
            errReg.name = "error";
            liveAtlas.getRegionMap().put("white", whiteReg);
            liveAtlas.getRegionMap().put("error", errReg);
            liveAtlas.getRegions().addAll(whiteReg, errReg);
            liveAtlas.getTextures().add(whiteTex);
            liveAtlas.setErrorRegion("error");
            Core.atlas = liveAtlas;

            Pixmap pngPm = new Pixmap(16, 16);
            pngPm.fill(Color.valueOf("10b981"));
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            PixmapIO.PngWriter writer = new PixmapIO.PngWriter();
            try{
                writer.write(baos, pngPm);
            }finally{
                pngPm.dispose();
                writer.dispose();
            }
            byte[] png = baos.toByteArray();

            try(ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipA))){
                zos.putNextEntry(new ZipEntry("mod.hjson"));
                zos.write("name: \"batch-tex-a\"\ndisplayName: \"Batch Tex A\"\nversion: \"1.0\"\nminGameVersion: 146".getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("content/items/gem-a.hjson"));
                zos.write("name: \"Gem A\"\ncolor: \"10b981\"".getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("sprites/gem-a.png"));
                zos.write(png);
                zos.closeEntry();
            }
            try(ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipB))){
                zos.putNextEntry(new ZipEntry("mod.hjson"));
                zos.write("name: \"batch-tex-b\"\ndisplayName: \"Batch Tex B\"\nversion: \"1.0\"\nminGameVersion: 146".getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("content/items/gem-b.hjson"));
                zos.write("name: \"Gem B\"\ncolor: \"34d399\"".getBytes("UTF-8"));
                zos.closeEntry();
                zos.putNextEntry(new ZipEntry("sprites/gem-b.png"));
                zos.write(png);
                zos.closeEntry();
            }

            LoadedMod shellA = ModsReflect.loadModGuarded(Vars.mods, new Fi(zipA), false, false);
            shellA.state = ModState.disabled;
            LoadedMod shellB = ModsReflect.loadModGuarded(Vars.mods, new Fi(zipB), false, false);
            shellB.state = ModState.disabled;
            ModsReflect.getModsList(Vars.mods).addAll(shellA, shellB);

            engine.queueTask(PendingAction.ENABLE, "batch-tex-a");
            engine.queueTask(PendingAction.ENABLE, "batch-tex-b");
            Seq<HotOperationResult> batchRes = engine.applyPendingQueue();
            assertTrue(batchRes.size == 2 && batchRes.get(0).success && batchRes.get(1).success,
                "Batch enable of batch-tex-a and batch-tex-b must succeed");

            Item gemA = Vars.content.item("batch-tex-a-gem-a");
            Item gemB = Vars.content.item("batch-tex-b-gem-b");
            assertTrue(gemA != null && gemB != null, "Both batch items must be registered");
            assertTrue(gemA.fullIcon != null && gemA.fullIcon.texture != null && gemA.fullIcon.texture != whiteTex,
                "gemA.fullIcon must be bound to real packed GPU texture, not temporary whiteTex");
            assertTrue(gemB.fullIcon != null && gemB.fullIcon.texture != null && gemB.fullIcon.texture != whiteTex,
                "gemB.fullIcon must be bound to real packed GPU texture, not temporary whiteTex");
            assertTrue(gemA.fullIcon.texture == gemB.fullIcon.texture,
                "Batch enable must pack both mods into ONE shared GPU texture page");

            Texture sharedTex = gemA.fullIcon.texture;
            assertTrue(liveAtlas.getTextures().contains(sharedTex), "Core.atlas must contain shared GPU texture");

            // Unload batch-tex-a: shared GPU texture MUST stay alive for batch-tex-b!
            HotOperationResult disA = engine.hotRemove("batch-tex-a");
            assertTrue(disA.success, "hotRemove(batch-tex-a) failed: " + disA.summary());
            assertTrue(liveAtlas.getTextures().contains(sharedTex),
                "Shared batch GPU texture must NOT be disposed while batch-tex-b still references it");
            assertTrue(liveAtlas.getRegionMap().containsKey("batch-tex-b-gem-b"),
                "batch-tex-b sprite must remain intact in Core.atlas after unloading batch-tex-a");

            // Unload batch-tex-b: refcount drops to 0 -> shared GPU texture MUST be disposed & removed!
            HotOperationResult disB = engine.hotRemove("batch-tex-b");
            assertTrue(disB.success, "hotRemove(batch-tex-b) failed: " + disB.summary());
            assertTrue(!liveAtlas.getTextures().contains(sharedTex),
                "Shared batch GPU texture must be disposed once last referencing mod unloads");
        }finally{
            if(whiteTex != null){
                try{ whiteTex.dispose(); }catch(Throwable ignored){}
            }
            Core.gl = prevGl;
            Core.gl20 = prevGl20;
            Core.atlas = prevAtlas;
            Core.graphics = prevGraphics;
            Vars.headless = prevHeadless;
            zipA.delete();
            zipB.delete();
        }
    }

    private static void testGlobalHooksRestorerGroupsAndNetPackets() throws Exception{
        mindustry.gen.Groups.init();
        var prevBuildGroup = mindustry.gen.Groups.build;
        var prevNet = Vars.net;
        var prevInput = Core.input;

        // Build a tiny isolated ClassLoader with a custom EntityGroup subclass & custom Packet Prov
        java.io.File srcDir = java.nio.file.Files.createTempDirectory("hw-hook-test").toFile();
        try{
            java.io.File pkgDir = new java.io.File(srcDir, "fakehook");
            pkgDir.mkdirs();
            java.io.File srcFile = new java.io.File(pkgDir, "FakeGroup.java");
            java.nio.file.Files.writeString(srcFile.toPath(),
                "package fakehook;\n" +
                "import arc.func.*;\n" +
                "import mindustry.entities.*;\n" +
                "import mindustry.gen.*;\n" +
                "import mindustry.net.*;\n" +
                "public class FakeGroup extends EntityGroup<Building> {\n" +
                "    public static boolean hookCalled;\n" +
                "    public FakeGroup() { super(Building.class, false, false, null); }\n" +
                "    @Override public void add(Building b) { hookCalled = true; super.add(b); }\n" +
                "    public static Prov<Packet> makePacketProv() { return () -> new mindustry.net.Packets.ConnectPacket(); }\n" +
                "}\n"
            );
            Process p = new ProcessBuilder("javac", "--release", "25",
                "-cp", System.getProperty("java.class.path"),
                "-d", srcDir.getAbsolutePath(),
                srcFile.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "Failed to compile FakeGroup test fixture");

            try(java.net.URLClassLoader fakeCl = new java.net.URLClassLoader(
                new java.net.URL[]{srcDir.toURI().toURL()},
                HotwireEngineIntegrationTest.class.getClassLoader()
            )){
                Class<?> fakeGroupCls = fakeCl.loadClass("fakehook.FakeGroup");
                @SuppressWarnings("unchecked")
                mindustry.entities.EntityGroup<mindustry.gen.Building> fakeGroup =
                    (mindustry.entities.EntityGroup<mindustry.gen.Building>)fakeGroupCls.getDeclaredConstructor().newInstance();

                @SuppressWarnings("unchecked")
                arc.func.Prov<mindustry.net.Packet> fakeProv =
                    (arc.func.Prov<mindustry.net.Packet>)fakeGroupCls.getMethod("makePacketProv").invoke(null);

                GlobalHooksRestorer restorer = new GlobalHooksRestorer();
                restorer.captureBaseline();

                // Inject fake mod EntityGroup onto Groups.build (exact Helium crash pattern!)
                mindustry.gen.Groups.build = fakeGroup;
                // Inject fake mod Prov into Net.packetProvs slot 3 (exact Mindustry Tool SendMessageCallPacket pattern!)
                Field fProvs = mindustry.net.Net.class.getDeclaredField("packetProvs");
                fProvs.setAccessible(true);
                @SuppressWarnings("unchecked")
                Seq<arc.func.Prov<? extends mindustry.net.Packet>> provs =
                    (Seq<arc.func.Prov<? extends mindustry.net.Packet>>)fProvs.get(null);
                arc.func.Prov<? extends mindustry.net.Packet> origProv = provs.get(3);
                provs.set(3, fakeProv);

                // Unwind hooks for fake-helium
                int restored = restorer.unwindForMod("fake-helium", fakeCl);
                assertTrue(restored >= 2, "Expected >= 2 global hooks restored (Groups.build + Net.packetProvs), got " + restored);
                assertTrue(mindustry.gen.Groups.build.getClass() == mindustry.entities.EntityGroup.class,
                    "Groups.build must be restored to vanilla EntityGroup, got " + mindustry.gen.Groups.build.getClass());
                assertTrue(provs.get(3) == origProv,
                    "Net.packetProvs[3] must be restored to vanilla provider after mod unload");

                // Regression: trailing custom packet neutralization must NEVER leave null Prov entries
                // (fixes Mindustry Tool PacketReplacer.lambda$replace$0 NPE crash!)
                mindustry.net.Net.registerPacket(fakeProv);
                int sizeAfterCustom = provs.size;
                restorer.unwindForMod("fake-helium", fakeCl);
                for(int i = 0; i < provs.size; i++){
                    assertTrue(provs.get(i) != null,
                        "Net.packetProvs[" + i + "] must NEVER be null after mod unload (breaks PacketReplacer)");
                    assertTrue(provs.get(i).get() != null,
                        "Net.packetProvs[" + i + "].get() must NEVER return null after mod unload");
                }
                assertTrue(provs.size < sizeAfterCustom,
                    "Trailing custom packet slots must be trimmed on unload (before=" + sizeAfterCustom + " after=" + provs.size + ")");
            }
        }finally{
            mindustry.gen.Groups.build = prevBuildGroup;
            Vars.net = prevNet;
            Core.input = prevInput;
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void testRhinoJavaAdapterOwnershipAndMenuButtonCleanup(File tempModsDir){
        Fi dummyRoot = new Fi(new File(tempModsDir.getParentFile(), "melu-adapter-dummy"));
        dummyRoot.mkdirs();
        try{
            ModMeta meluMeta = new ModMeta();
            meluMeta.name = "modding-tools-melu";
            LoadedMod meluMod = new LoadedMod(dummyRoot, dummyRoot, null, null, meluMeta);
            meluMod.state = ModState.enabled;

            ModMeta otherMeta = new ModMeta();
            otherMeta.name = "other-mod";
            LoadedMod otherMod = new LoadedMod(dummyRoot, dummyRoot, null, null, otherMeta);
            otherMod.state = ModState.enabled;

            Seq<LoadedMod> list = ModsReflect.getModsList(Vars.mods);
            list.addAll(meluMod, otherMod);
            try{
                rhino.Context cx = rhino.Context.enter();
                try{
                    rhino.Scriptable scope = new rhino.ImporterTopLevel(cx);
                    cx.setOptimizationLevel(0);
                    cx.evaluateString(scope,
                        "var run = function(m){ return new java.lang.Runnable({run: m}); };\n" +
                        "var cons = function(m){ return new Packages.arc.func.Cons({get: m}); };",
                        "global.js", 1);

                    // Compiled JavaAdapter (exact modding-tools-melu pattern: `adapter1` -> `NativeObject` -> `rhino.gen.*`)
                    Object adapterRunnable = cx.evaluateString(scope,
                        "run(function(){ return 1; })", "modding-tools-melu/main.js", 1);
                    Object rawRunnable = rhino.Context.jsToJava(adapterRunnable, Runnable.class);
                    assertTrue(ModOwnershipResolver.belongsToMod(rawRunnable, "modding-tools-melu", null),
                        "ModOwnershipResolver must match Rhino JavaAdapter runnable for modding-tools-melu");
                    assertTrue(!ModOwnershipResolver.belongsToMod(rawRunnable, "other-mod", null),
                        "ModOwnershipResolver must NOT falsely attribute modding-tools-melu JavaAdapter to other-mod");

                    Object adapterCons = cx.evaluateString(scope,
                        "cons(function(e){ return e; })", "modding-tools-melu/main.js", 1);
                    Object rawCons = rhino.Context.jsToJava(adapterCons, arc.func.Cons.class);
                    assertTrue(ModOwnershipResolver.belongsToMod(rawCons, "modding-tools-melu", null),
                        "ModOwnershipResolver must match Rhino JavaAdapter Cons for modding-tools-melu");
                    assertTrue(!ModOwnershipResolver.belongsToMod(rawCons, "other-mod", null),
                        "ModOwnershipResolver must NOT falsely attribute modding-tools-melu Cons to other-mod");
                }finally{
                    rhino.Context.exit();
                }
            }finally{
                list.remove(meluMod, true);
                list.remove(otherMod, true);
            }
        }finally{
            dummyRoot.deleteDirectory();
        }
    }

    private static void testTaskQueuePurgeAndDesktopPlayButtonPreservation() throws Exception{
        // 1. TaskQueue.purgeTaskQueue removes mod-owned runnables while keeping unrelated vanilla runnables
        TaskQueue queue = new TaskQueue();
        AtomicInteger vanillaRan = new AtomicInteger(0);
        AtomicInteger modRan = new AtomicInteger(0);

        // Compile a tiny runnable inside an isolated URLClassLoader
        File srcDir = java.nio.file.Files.createTempDirectory("hw-tq-test").toFile();
        try{
            File pkg = new File(srcDir, "faketq");
            pkg.mkdirs();
            File src = new File(pkg, "FakeModTask.java");
            java.nio.file.Files.writeString(src.toPath(),
                "package faketq;\n" +
                "public class FakeModTask implements Runnable {\n" +
                "    private final java.util.concurrent.atomic.AtomicInteger flag;\n" +
                "    public FakeModTask(java.util.concurrent.atomic.AtomicInteger f) { this.flag = f; }\n" +
                "    @Override public void run() { flag.incrementAndGet(); }\n" +
                "}\n"
            );
            Process p = new ProcessBuilder("javac", "--release", "25",
                "-d", srcDir.getAbsolutePath(), src.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "Failed to compile FakeModTask");

            try(java.net.URLClassLoader fakeCl = new java.net.URLClassLoader(
                new java.net.URL[]{srcDir.toURI().toURL()},
                HotwireEngineIntegrationTest.class.getClassLoader()
            )){
                Runnable modTask = (Runnable)fakeCl.loadClass("faketq.FakeModTask")
                    .getConstructor(AtomicInteger.class).newInstance(modRan);
                queue.post(vanillaRan::incrementAndGet);
                queue.post(modTask);

                int purged = GlobalHooksRestorer.purgeTaskQueue(queue, "fake-tq-mod", fakeCl);
                assertTrue(purged == 1, "Expected 1 pending mod runnable purged from TaskQueue, got " + purged);
                queue.run();
                assertTrue(vanillaRan.get() == 1, "Vanilla runnable must still execute in TaskQueue");
                assertTrue(modRan.get() == 0, "Purged mod runnable must NOT execute after unload");
            }

            // 2. UiHotTracker.isMenuButtonOwned must NOT match vanilla parent @play when a mod adds a submenu item!
            try(java.net.URLClassLoader fakeCl2 = new java.net.URLClassLoader(
                new java.net.URL[]{srcDir.toURI().toURL()},
                HotwireEngineIntegrationTest.class.getClassLoader()
            )){
                Runnable modSubRun = (Runnable)fakeCl2.loadClass("faketq.FakeModTask")
                    .getConstructor(AtomicInteger.class).newInstance(modRan);
                mindustry.ui.fragments.MenuFragment.MenuButton modChild =
                    new mindustry.ui.fragments.MenuFragment.MenuButton("CLaJ Join", null, modSubRun);
                mindustry.ui.fragments.MenuFragment.MenuButton vanillaPlay =
                    new mindustry.ui.fragments.MenuFragment.MenuButton("@play", null, () -> {}, modChild);

                Method mOwned = UiHotTracker.class.getDeclaredMethod("isMenuButtonOwned",
                    mindustry.ui.fragments.MenuFragment.MenuButton.class, String.class, ClassLoader.class);
                mOwned.setAccessible(true);
                assertTrue(!(Boolean)mOwned.invoke(null, vanillaPlay, "claj", fakeCl2),
                    "Vanilla parent @play button must NOT be flagged as owned just because a mod added a submenu item!");
                assertTrue((Boolean)mOwned.invoke(null, modChild, "claj", fakeCl2),
                    "Mod-owned submenu child button MUST be flagged as owned for removal!");
            }
        }finally{
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void testHiddenDialogShownListenerAndOpenModDialogCleanup() throws Exception{
        File srcDir = java.nio.file.Files.createTempDirectory("hw-dlg-test").toFile();
        mindustry.core.UI prevUi = Vars.ui;
        try{
            File pkg = new File(srcDir, "fakedlg");
            pkg.mkdirs();
            File src = new File(pkg, "FakeModHook.java");
            java.nio.file.Files.writeString(src.toPath(),
                "package fakedlg;\n" +
                "public class FakeModHook implements Runnable {\n" +
                "    private final java.util.concurrent.atomic.AtomicInteger hits;\n" +
                "    public FakeModHook(java.util.concurrent.atomic.AtomicInteger h) { this.hits = h; }\n" +
                "    @Override public void run() { hits.incrementAndGet(); }\n" +
                "}\n"
            );
            String desktopJar = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", desktopJar,
                "-d", srcDir.getAbsolutePath(), src.getAbsolutePath()).inheritIO().start();
            assertTrue(p.waitFor() == 0, "Failed to compile FakeModHook");

            try(java.net.URLClassLoader fakeCl = new java.net.URLClassLoader(
                new java.net.URL[]{srcDir.toURI().toURL()},
                HotwireEngineIntegrationTest.class.getClassLoader()
            )){
                AtomicInteger modShownHits = new AtomicInteger(0);
                AtomicInteger vanillaShownHits = new AtomicInteger(0);
                Runnable modShown = (Runnable)fakeCl.loadClass("fakedlg.FakeModHook")
                    .getConstructor(AtomicInteger.class).newInstance(modShownHits);
                Runnable modClicked = (Runnable)fakeCl.loadClass("fakedlg.FakeModHook")
                    .getConstructor(AtomicInteger.class).newInstance(modShownHits);

                // Create a vanilla-style hidden ModsDialog attached to Vars.ui.mods (NOT in Core.scene.root)
                arc.scene.ui.Dialog fakeVanillaMods = allocateInstance(arc.scene.ui.Dialog.class);
                initMinimalElementLists(fakeVanillaMods);
                fakeVanillaMods.shown(vanillaShownHits::incrementAndGet);
                fakeVanillaMods.shown(modShown);
                fakeVanillaMods.clicked(modClicked);

                // Verify ModOwnershipResolver detects Dialog$5 (shown) and Element$4 (clicked) wrappers!
                int matchedListeners = 0;
                for(arc.scene.event.EventListener l : fakeVanillaMods.getListeners()){
                    if(ModOwnershipResolver.belongsToMod(l, "he", fakeCl)){
                        matchedListeners++;
                    }
                }
                assertTrue(matchedListeners == 2,
                    "Expected ModOwnershipResolver to detect both Dialog.shown (Dialog$5) and Element.clicked (Element$4), got " + matchedListeners);

                // Inject into a mock UI instance via Unsafe/reflection (avoid full UI constructor in headless)
                mindustry.core.UI mockUi = allocateInstance(mindustry.core.UI.class);
                // Store fakeVanillaMods into a Dialog-typed field (database is Dialog subclass, so test with reflection on a real-typed field)
                java.lang.reflect.Field fMods = mindustry.core.UI.class.getDeclaredField("mods");
                fMods.setAccessible(true);
                mindustry.ui.dialogs.ModsDialog mockModsDialog = allocateInstance(mindustry.ui.dialogs.ModsDialog.class);
                initMinimalElementLists(mockModsDialog);
                mockModsDialog.shown(vanillaShownHits::incrementAndGet);
                mockModsDialog.shown(modShown);
                mockModsDialog.clicked(modClicked);
                // Also test a mod-owned child element added inside a hidden vanilla dialog
                arc.scene.Element modChild = new arc.scene.Element();
                modChild.visibility = () -> false; // non-mod lambda
                modChild.clicked(modClicked);
                mockModsDialog.addChild(modChild);
                fMods.set(mockUi, mockModsDialog);
                Vars.ui = mockUi;

                int beforeListeners = mockModsDialog.getListeners().size;
                UiHotTracker tracker = new UiHotTracker();
                int removed = tracker.unwindUi("he", fakeCl, null);
                assertTrue(removed >= 3,
                    "Expected UiHotTracker to remove mod shown + clicked listeners + child from hidden Vars.ui.mods, removed=" + removed);
                assertTrue(mockModsDialog.getListeners().size == beforeListeners - 2,
                    "Expected only the 2 mod listeners removed from hidden Vars.ui.mods (keeping vanilla shown listener), before="
                    + beforeListeners + " after=" + mockModsDialog.getListeners().size);
                assertTrue(mockModsDialog.getChildren().size == 0,
                    "Expected mod-owned child removed from hidden Vars.ui.mods");
            }
        }finally{
            Vars.ui = prevUi;
            new Fi(srcDir).deleteDirectory();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocateInstance(Class<T> cls) throws Exception{
        java.lang.reflect.Field fUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        fUnsafe.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe)fUnsafe.get(null);
        return (T)unsafe.allocateInstance(cls);
    }

    private static void initMinimalElementLists(arc.scene.Group group) throws Exception{
        java.lang.reflect.Field fListeners = arc.scene.Element.class.getDeclaredField("listeners");
        fListeners.setAccessible(true);
        fListeners.set(group, new arc.struct.DelayedRemovalSeq<>());
        java.lang.reflect.Field fCap = arc.scene.Element.class.getDeclaredField("captureListeners");
        fCap.setAccessible(true);
        fCap.set(group, new arc.struct.DelayedRemovalSeq<>());
        java.lang.reflect.Field fActions = arc.scene.Element.class.getDeclaredField("actions");
        fActions.setAccessible(true);
        fActions.set(group, new arc.struct.Seq<>());
        java.lang.reflect.Field fChildren = arc.scene.Group.class.getDeclaredField("children");
        fChildren.setAccessible(true);
        fChildren.set(group, new arc.struct.SnapshotSeq<>(true, 4, arc.scene.Element.class));
        java.lang.reflect.Field fScaleX = arc.scene.Element.class.getDeclaredField("scaleX");
        fScaleX.setAccessible(true);
        fScaleX.setFloat(group, 1f);
        java.lang.reflect.Field fScaleY = arc.scene.Element.class.getDeclaredField("scaleY");
        fScaleY.setAccessible(true);
        fScaleY.setFloat(group, 1f);
        if(group instanceof arc.scene.ui.layout.Table){
            java.lang.reflect.Field fCells = arc.scene.ui.layout.Table.class.getDeclaredField("cells");
            fCells.setAccessible(true);
            fCells.set(group, new arc.struct.Seq<>());
        }
    }
}
