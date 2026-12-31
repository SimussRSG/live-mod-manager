package hotwire;

import arc.*;
import arc.audio.*;
import arc.files.*;
import arc.func.*;
import arc.input.*;
import arc.struct.*;
import arc.util.*;
import hotwire.core.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.io.*;
import mindustry.logic.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.Files;
import java.util.jar.*;

/**
 * Automated verification for Package В global registry restoration & Package Д bundle conflict detection.
 */
public final class PackageCDEVerificationTest{

    public static void main(String[] args) throws Exception{
        Vars.headless = true;
        Vars.loadLocales = false;
        Vars.skipModCode = false;
        Core.settings = new Settings();
        Core.files = new arc.mock.MockFiles();
        Core.app = new arc.mock.MockApplication();
        File tmpRoot = Files.createTempDirectory("hw-cde-test").toFile();
        Vars.dataDirectory = new Fi(tmpRoot);
        Vars.modDirectory = new Fi(new File(tmpRoot, "mods"));
        Vars.modDirectory.mkdirs();
        Vars.tree = new FileTree();
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.state = new GameState();
        Vars.mods = new Mods();

        try{
            testRegistryRestorers(tmpRoot);
            testBundleKeyConflictDetector(tmpRoot);
            System.out.println("PACKAGE_CDE_PASS");
        }finally{
            new Fi(tmpRoot).deleteDirectory();
        }
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void testRegistryRestorers(File tmpRoot) throws Exception{
        File srcDir = Files.createTempDirectory("hw-reg-src").toFile();
        try{
            File pkg = new File(srcDir, "fakereg");
            pkg.mkdirs();
            Files.writeString(new File(pkg, "FakeProv.java").toPath(),
                "package fakereg;\npublic class FakeProv implements arc.func.Prov { @Override public Object get() { return null; } }\n");
            Files.writeString(new File(pkg, "FakeLayer.java").toPath(),
                "package fakereg;\npublic class FakeLayer extends mindustry.graphics.CacheLayer {}\n");
            Files.writeString(new File(pkg, "FakeParser.java").toPath(),
                "package fakereg;\npublic class FakeParser implements arc.func.Func<String[], mindustry.logic.LStatement> {\n" +
                "    @Override public mindustry.logic.LStatement get(String[] a) { return null; }\n}\n");
            Files.writeString(new File(pkg, "FakeChunk.java").toPath(),
                "package fakereg;\npublic class FakeChunk implements mindustry.io.SaveFileReader.CustomChunk {\n" +
                "    @Override public void write(java.io.DataOutput s) {}\n" +
                "    @Override public void read(java.io.DataInput s) {}\n}\n");
            Files.writeString(new File(pkg, "FakeMusic.java").toPath(),
                "package fakereg;\npublic class FakeMusic extends arc.audio.Music {}\n");
            Files.writeString(new File(pkg, "FakeLogHandler.java").toPath(),
                "package fakereg;\npublic class FakeLogHandler implements arc.util.Log.LogHandler {\n" +
                "    @Override public void log(arc.util.Log.LogLevel l, String t) {}\n}\n");

            String cp = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", cp, "-d", srcDir.getAbsolutePath(),
                new File(pkg, "FakeProv.java").getAbsolutePath(),
                new File(pkg, "FakeLayer.java").getAbsolutePath(),
                new File(pkg, "FakeParser.java").getAbsolutePath(),
                new File(pkg, "FakeChunk.java").getAbsolutePath(),
                new File(pkg, "FakeMusic.java").getAbsolutePath(),
                new File(pkg, "FakeLogHandler.java").getAbsolutePath()
            ).inheritIO().start();
            assertTrue(p.waitFor() == 0, "javac fake registry classes failed");

            Music origMenuMusic = new Music();
            Musics.menu = origMenuMusic;
            Log.LogHandler origLogger = Log.logger;
            float origMaxDelta = Vars.maxDeltaClient;
            boolean origEnableLight = Vars.enableLight;
            int origLayerCount = CacheLayer.all.length;
            KeyBind existingBind = KeyBind.all.isEmpty()
                ? KeyBind.add("hw-test-existing", KeyCode.f10)
                : KeyBind.all.first();
            KeyBind.Axis origAxis = existingBind.value;

            RegistryRestorer rr = new RegistryRestorer();
            rr.captureBaseline();

            try(URLClassLoader cl = new URLClassLoader(new URL[]{srcDir.toURI().toURL()}, PackageCDEVerificationTest.class.getClassLoader())){
                rr.capturePreModSnapshot("fake-reg-mod");

                // 1. EntityMapping
                Prov fakeProv = (Prov)cl.loadClass("fakereg.FakeProv").getDeclaredConstructor().newInstance();
                EntityMapping.nameMap.put("fake-entity", fakeProv);
                int slot = EntityMapping.register("fake-entity-id", fakeProv);

                // 2. CacheLayer
                CacheLayer fakeLayer = (CacheLayer)cl.loadClass("fakereg.FakeLayer").getDeclaredConstructor().newInstance();
                CacheLayer.add(fakeLayer);

                // 3. LAssembler.customParsers
                Func fakeParser = (Func)cl.loadClass("fakereg.FakeParser").getDeclaredConstructor().newInstance();
                LAssembler.customParsers.put("fakeop", fakeParser);

                // 4. SaveVersion.customChunks
                SaveFileReader.CustomChunk fakeChunk = (SaveFileReader.CustomChunk)cl.loadClass("fakereg.FakeChunk").getDeclaredConstructor().newInstance();
                SaveVersion.addCustomChunk("fakechunk", fakeChunk);

                // 5. Musics.menu
                Musics.menu = (Music)cl.loadClass("fakereg.FakeMusic").getDeclaredConstructor().newInstance();

                // 6. KeyBind added + value mutated
                KeyBind addedBind = KeyBind.add("fake-reg-bind", KeyCode.f9);
                existingBind.value = new KeyBind.Axis(KeyCode.f11);

                // 7. Vars flags & Log.logger
                Vars.maxDeltaClient = 99f;
                Vars.enableLight = !origEnableLight;
                Log.logger = (Log.LogHandler)cl.loadClass("fakereg.FakeLogHandler").getDeclaredConstructor().newInstance();

                rr.commitPostModSnapshot("fake-reg-mod");

                // 8. TechTree.context stuck
                Field fCtx = TechTree.class.getDeclaredField("context");
                fCtx.setAccessible(true);
                fCtx.set(null, new TechTree.TechNode(null, Items.copper, mindustry.type.ItemStack.empty));
                RegistryRestorer.clearTechTreeContext();
                assertTrue(fCtx.get(null) == null, "TechTree.context must be cleared");

                // Now unwind!
                int restored = rr.unwindForMod("fake-reg-mod", cl);
                assertTrue(restored >= 8, "Expected >=8 restored registry hooks, got " + restored);
                assertTrue(!EntityMapping.nameMap.containsKey("fake-entity"), "EntityMapping.nameMap must remove fake-entity");
                assertTrue(EntityMapping.idMap[slot] == null, "EntityMapping.idMap slot must be nulled");
                assertTrue(CacheLayer.all.length == origLayerCount, "CacheLayer.all must shrink back to original length");
                assertTrue(!LAssembler.customParsers.containsKey("fakeop"), "LAssembler.customParsers must remove fakeop");
                Field fChunks = SaveVersion.class.getDeclaredField("customChunks");
                fChunks.setAccessible(true);
                OrderedMap chunks = (OrderedMap)fChunks.get(null);
                assertTrue(!chunks.containsKey("fakechunk"), "SaveVersion.customChunks must remove fakechunk");
                assertTrue(Musics.menu == origMenuMusic, "Musics.menu must be restored");
                assertTrue(!KeyBind.all.contains(addedBind, true), "Added KeyBind must be removed");
                assertTrue(existingBind.value == origAxis, "Mutated KeyBind.value must be restored");
                assertTrue(Vars.maxDeltaClient == origMaxDelta, "Vars.maxDeltaClient must be restored");
                assertTrue(Vars.enableLight == origEnableLight, "Vars.enableLight must be restored");
                assertTrue(Log.logger == origLogger, "Log.logger must be restored");
            }
        }finally{
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void testBundleKeyConflictDetector(File tmpRoot) throws Exception{
        File aZip = new File(tmpRoot, "bundle-a.zip");
        File bZip = new File(tmpRoot, "bundle-b.zip");
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(aZip))){
            jos.putNextEntry(new JarEntry("mod.hjson"));
            jos.write("name: bundle-a\nversion: 1\nminGameVersion: 146\n".getBytes("UTF-8"));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("bundles/bundle.properties"));
            jos.write("shared.ui.title = From A\n".getBytes("UTF-8"));
            jos.closeEntry();
        }
        try(JarOutputStream jos = new JarOutputStream(new FileOutputStream(bZip))){
            jos.putNextEntry(new JarEntry("mod.hjson"));
            jos.write("name: bundle-b\nversion: 1\nminGameVersion: 146\n".getBytes("UTF-8"));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("bundles/bundle.properties"));
            jos.write("shared.ui.title = From B\n".getBytes("UTF-8"));
            jos.closeEntry();
        }
        ModMeta ma = new ModMeta(); ma.name = "bundle-a";
        ModMeta mb = new ModMeta(); mb.name = "bundle-b";
        LoadedMod la = new LoadedMod(new Fi(aZip), new ZipFi(new Fi(aZip)), null, null, ma); la.state = ModState.enabled;
        LoadedMod lb = new LoadedMod(new Fi(bZip), new ZipFi(new Fi(bZip)), null, null, mb); lb.state = ModState.enabled;
        try{
            Seq<ModConflictDetector.Conflict> conflicts = ModConflictDetector.detect(Seq.with(la, lb), true);
            assertTrue(conflicts.contains(c -> "bundle-key".equals(c.category) && "shared.ui.title".equals(c.resource)),
                "ModConflictDetector must detect overlapping bundle key 'shared.ui.title'");
        }finally{
            la.root.delete();
            lb.root.delete();
        }
    }
}
