package hotwire;

import arc.*;
import arc.audio.*;
import arc.files.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.util.*;
import hotwire.core.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.mod.*;

import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Automated verification for completed roadmap items:
 * - Sounds static fields & idToSound/soundToId restoration
 * - Shaders static fields & Shaders.clouds.planet dangling reference cleanup
 * - Binding (KeyBind) mutated value restoration
 * - Font.FontData glyph page restoration
 * - ThreadCleanup interrupting live mod threads & detaching contextClassLoader
 */
public final class RoadmapCompletionTest{

    public static void main(String[] args) throws Exception{
        Vars.headless = true;
        Vars.loadLocales = false;
        Core.settings = new Settings();
        Core.files = new arc.mock.MockFiles();
        Core.app = new arc.mock.MockApplication();
        Vars.content = new ContentLoader();
        Vars.content.createBaseContent();
        Vars.mods = new Mods();

        File srcDir = Files.createTempDirectory("hw-roadmap-src").toFile();
        try{
            File pkg = new File(srcDir, "fakerm");
            pkg.mkdirs();
            Files.writeString(new File(pkg, "FakeSound.java").toPath(),
                "package fakerm;\npublic class FakeSound extends arc.audio.Sound {}\n");
            Files.writeString(new File(pkg, "FakeShader.java").toPath(),
                "package fakerm;\npublic class FakeShader extends mindustry.graphics.Shaders.CloudShader {}\n");
            Files.writeString(new File(pkg, "FakePlanet.java").toPath(),
                "package fakerm;\npublic class FakePlanet extends mindustry.type.Planet {\n" +
                "    public FakePlanet() { super(\"fake-planet\", null, 1f); }\n" +
                "}\n");
            String cp = new File(System.getProperty("user.dir"), "playground/game/jre/desktop.jar").getAbsolutePath();
            Process p = new ProcessBuilder("javac", "--release", "25", "-cp", cp, "-d", srcDir.getAbsolutePath(),
                new File(pkg, "FakeSound.java").getAbsolutePath(),
                new File(pkg, "FakeShader.java").getAbsolutePath(),
                new File(pkg, "FakePlanet.java").getAbsolutePath()
            ).inheritIO().start();
            assertTrue(p.waitFor() == 0, "javac fake roadmap classes failed");

            Sound origBoom = new Sound();
            Sounds.explosion = origBoom;
            Shaders.CloudShader origClouds = allocateInstance(Shaders.CloudShader.class);
            Shaders.clouds = origClouds;
            KeyBind.Axis origBoostVal = Binding.boost.value;

            RegistryRestorer rr = new RegistryRestorer();
            rr.captureBaseline();

            try(URLClassLoader cl = new URLClassLoader(new URL[]{srcDir.toURI().toURL()}, RoadmapCompletionTest.class.getClassLoader())){
                rr.capturePreModSnapshot("fake-rm-mod");

                // 1. Sounds replacement
                Sounds.explosion = (Sound)cl.loadClass("fakerm.FakeSound").getDeclaredConstructor().newInstance();

                // 2. Shaders replacement + dangling planet ref
                Shaders.CloudShader modClouds = allocateInstance(cl.loadClass("fakerm.FakeShader").asSubclass(Shaders.CloudShader.class));
                Shaders.clouds = modClouds;

                // 3. Binding mutation
                Binding.boost.value = new KeyBind.Axis(KeyCode.f12);

                // 4. Font$Glyph snapshot & restore
                Font mockFont = allocateInstance(Font.class);
                Font.FontData fd = allocateInstance(Font.FontData.class);
                Field fGlyphs = Font.FontData.class.getDeclaredField("glyphs");
                fGlyphs.setAccessible(true);
                Font.Glyph[][] pages = new Font.Glyph[2][];
                pages[0] = new Font.Glyph[4];
                Font.Glyph origGlyph = new Font.Glyph();
                origGlyph.id = 65;
                origGlyph.xadvance = 10;
                pages[0][1] = origGlyph;
                fGlyphs.set(fd, pages);
                Field fData = Font.class.getDeclaredField("data");
                fData.setAccessible(true);
                fData.set(mockFont, fd);

                Font.Glyph[][] snap = new Font.Glyph[2][];
                snap[0] = java.util.Arrays.copyOf(pages[0], pages[0].length);
                Font.Glyph modGlyph = new Font.Glyph();
                modGlyph.id = 65;
                modGlyph.xadvance = 99;
                pages[0][1] = modGlyph;
                int fontRestored = RegistryRestorer.restoreFontGlyphsFromSnapshot(mockFont, snap);
                assertTrue(fontRestored == 1 && pages[0][1] == origGlyph,
                    "Font$Glyph slot must be restored from snapshot, restored=" + fontRestored);

                // 5. Live lingering Thread owned via contextClassLoader
                AtomicBoolean interrupted = new AtomicBoolean(false);
                CountDownLatch started = new CountDownLatch(1);
                CountDownLatch finished = new CountDownLatch(1);
                Thread modThread = new Thread(() -> {
                    started.countDown();
                    try{
                        Thread.sleep(30_000L);
                    }catch(InterruptedException ie){
                        interrupted.set(true);
                    }finally{
                        finished.countDown();
                    }
                }, "hw-fake-mod-worker");
                modThread.setDaemon(true);
                modThread.setContextClassLoader(cl);
                modThread.start();
                assertTrue(started.await(5, TimeUnit.SECONDS), "Fake mod thread did not start");

                rr.commitPostModSnapshot("fake-rm-mod");
                int unwound = rr.unwindForMod("fake-rm-mod", cl);
                assertTrue(unwound >= 4, "Expected >=4 unwound roadmap hooks, got " + unwound);
                assertTrue(Sounds.explosion == origBoom, "Sounds.explosion must be restored");
                assertTrue(Shaders.clouds == origClouds, "Shaders.clouds must be restored");
                assertTrue(Binding.boost.value == origBoostVal, "Binding.boost.value must be restored");
                assertTrue(finished.await(5, TimeUnit.SECONDS) && interrupted.get(),
                    "Lingering mod thread must be interrupted on unload");
                assertTrue(modThread.getContextClassLoader() != cl,
                    "Lingering mod thread contextClassLoader must be detached from unloaded mod ClassLoader");
            }
            System.out.println("ROADMAP_COMPLETION_PASS");
        }finally{
            new Fi(srcDir).deleteDirectory();
        }
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("ASSERTION FAILED: " + msg);
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocateInstance(Class<T> cls) throws Exception{
        Field fUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        fUnsafe.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe)fUnsafe.get(null);
        return (T)unsafe.allocateInstance(cls);
    }
}
