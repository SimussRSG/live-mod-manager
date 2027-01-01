package hotwire.core;

import arc.files.*;
import arc.struct.*;
import mindustry.mod.Mods.*;

import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.EnumSet;
import java.util.zip.*;

/**
 * Fast pure-Java bytecode &amp; script risk scanner for Mindustry mods.
 * Reads class constant-pool UTF-8 strings and JS files directly from mod archives/directories
 * without spawning external processes ({@code javap}), caching results by file timestamp &amp; size.
 */
public final class ModRiskScanner{

    public enum RiskLevel{ LOW, MEDIUM, HIGH }

    public enum RiskFlag{
        UI_OVERRIDE("UI-Override"),
        GLOBALS("Globals"),
        GROUPS("Groups"),
        NET("Net"),
        THREADS("Threads"),
        HTTP("Http"),
        UNSAFE("Unsafe"),
        COMMANDS("Commands"),
        ENTITY_MAPPING("EntityMapping"),
        CACHE_LAYER("CacheLayer"),
        KEYBINDS("KeyBinds"),
        SHADERS("Shaders"),
        RHINO_JS("JS"),
        COMPAT("Compat?");

        public final String label;

        RiskFlag(String label){
            this.label = label;
        }
    }

    public static final class RiskReport{
        public final String modName;
        public final EnumSet<RiskFlag> flags;
        public final RiskLevel level;
        public final Seq<String> singleSlotHooks;
        public final Seq<String> spriteOverrides;
        public final Seq<String> compatIssues;
        public final int scannedClasses;
        public final int scannedScripts;

        RiskReport(
            String modName,
            EnumSet<RiskFlag> flags,
            RiskLevel level,
            Seq<String> singleSlotHooks,
            Seq<String> spriteOverrides,
            Seq<String> compatIssues,
            int scannedClasses,
            int scannedScripts
        ){
            this.modName = modName;
            this.flags = flags;
            this.level = level;
            this.singleSlotHooks = singleSlotHooks;
            this.spriteOverrides = spriteOverrides;
            this.compatIssues = compatIssues;
            this.scannedClasses = scannedClasses;
            this.scannedScripts = scannedScripts;
        }

        public String summaryBadges(){
            if(flags.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for(RiskFlag f : flags){
                if(sb.length() > 0) sb.append(" · ");
                sb.append(f.label);
            }
            return sb.toString();
        }
    }

    private static final class CacheEntry{
        final long lastModified;
        final long length;
        final RiskReport report;

        CacheEntry(long lastModified, long length, RiskReport report){
            this.lastModified = lastModified;
            this.length = length;
            this.report = report;
        }
    }

    private static final Map<String, CacheEntry> cache = new HashMap<>();

    private ModRiskScanner(){}

    public static RiskReport scan(LoadedMod mod){
        if(mod == null || mod.file == null || !mod.file.exists()){
            return new RiskReport(mod != null ? mod.name : "unknown",
                EnumSet.noneOf(RiskFlag.class), RiskLevel.LOW, new Seq<>(), new Seq<>(), new Seq<>(), 0, 0);
        }
        String key = mod.file.absolutePath();
        long lm = mod.file.lastModified();
        long len = mod.file.isDirectory() ? 0L : mod.file.length();
        synchronized(cache){
            CacheEntry ce = cache.get(key);
            if(ce != null && ce.lastModified == lm && ce.length == len){
                return ce.report;
            }
        }
        RiskReport report = scanFile(mod.name, mod.file.file());
        if(mod.isJava() && mod.meta != null && mod.meta.getMinMajor() > 0 && mod.meta.getMinMajor() < 154){
            report.flags.add(RiskFlag.COMPAT);
            report.compatIssues.add("Targets older Mindustry v" + mod.meta.minGameVersion + " (may crash on v160+ APIs)");
        }
        synchronized(cache){
            cache.put(key, report == null ? null : new CacheEntry(lm, len, report));
        }
        return report;
    }

    public static RiskReport scanFile(String modName, File file){
        EnumSet<RiskFlag> flags = EnumSet.noneOf(RiskFlag.class);
        Set<String> hooks = new TreeSet<>();
        Set<String> overrides = new TreeSet<>();
        Set<String> compat = new TreeSet<>();
        int[] counts = new int[2]; // [classes, scripts]

        if(file == null || !file.exists()){
            return new RiskReport(modName, flags, RiskLevel.LOW, new Seq<>(), new Seq<>(), new Seq<>(), 0, 0);
        }

        if(file.isDirectory()){
            scanDirectory(file, file, flags, hooks, overrides, compat, counts);
        }else{
            try(ZipFile zip = new ZipFile(file)){
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while(entries.hasMoreElements()){
                    ZipEntry e = entries.nextElement();
                    if(e.isDirectory()) continue;
                    String entryName = e.getName().replace('\\', '/');
                    String lower = entryName.toLowerCase(Locale.ROOT);
                    if(lower.contains("sprites-override/") && lower.endsWith(".png")){
                        String rel = entryName.substring(lower.indexOf("sprites-override/") + "sprites-override/".length());
                        overrides.add(rel);
                    }
                    if(lower.endsWith(".class") && !isSkippedBundledLib(lower)){
                        counts[0]++;
                        try(InputStream in = zip.getInputStream(e)){
                            scanClassBytes(in.readAllBytes(), flags, hooks, compat);
                        }catch(Throwable ignored){
                        }
                    }else if(lower.endsWith(".js")){
                        counts[1]++;
                        flags.add(RiskFlag.RHINO_JS);
                        try(InputStream in = zip.getInputStream(e)){
                            scanJsText(new String(in.readAllBytes(), StandardCharsets.UTF_8), flags, hooks, compat);
                        }catch(Throwable ignored){
                        }
                    }
                }
            }catch(Throwable ignored){
            }
        }

        if(!compat.isEmpty()){
            flags.add(RiskFlag.COMPAT);
        }
        RiskLevel level = computeLevel(flags);
        Seq<String> hookSeq = new Seq<>();
        for(String h : hooks) hookSeq.add(h);
        Seq<String> ovSeq = new Seq<>();
        for(String o : overrides) ovSeq.add(o);
        Seq<String> compatSeq = new Seq<>();
        for(String c : compat) compatSeq.add(c);
        return new RiskReport(modName, flags, level, hookSeq, ovSeq, compatSeq, counts[0], counts[1]);
    }

    public static void clearCache(){
        synchronized(cache){
            cache.clear();
        }
    }

    private static boolean isSkippedBundledLib(String lower){
        return lower.startsWith("kotlin/") || lower.startsWith("kotlinx/")
            || lower.startsWith("org/jetbrains/") || lower.startsWith("org/intellij/")
            || lower.startsWith("com/google/") || lower.startsWith("rhino/");
    }

    private static void scanDirectory(File root, File dir, EnumSet<RiskFlag> flags, Set<String> hooks, Set<String> overrides, Set<String> compat, int[] counts){
        File[] list = dir.listFiles();
        if(list == null) return;
        for(File f : list){
            if(f.isDirectory()){
                scanDirectory(root, f, flags, hooks, overrides, compat, counts);
                continue;
            }
            String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
            String lower = rel.toLowerCase(Locale.ROOT);
            if(lower.contains("sprites-override/") && lower.endsWith(".png")){
                overrides.add(rel.substring(lower.indexOf("sprites-override/") + "sprites-override/".length()));
            }
            if(lower.endsWith(".class") && !isSkippedBundledLib(lower)){
                counts[0]++;
                try{
                    scanClassBytes(new Fi(f).readBytes(), flags, hooks, compat);
                }catch(Throwable ignored){
                }
            }else if(lower.endsWith(".js")){
                counts[1]++;
                flags.add(RiskFlag.RHINO_JS);
                try{
                    scanJsText(new Fi(f).readString("UTF-8"), flags, hooks, compat);
                }catch(Throwable ignored){
                }
            }
        }
    }

    /**
     * Parses JVM classfile constant-pool UTF-8 entries directly (zero external tools).
     */
    static void scanClassBytes(byte[] data, EnumSet<RiskFlag> flags, Set<String> hooks){
        scanClassBytes(data, flags, hooks, new HashSet<>());
    }

    static void scanClassBytes(byte[] data, EnumSet<RiskFlag> flags, Set<String> hooks, Set<String> compat){
        if(data == null || data.length < 10) return;
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        try{
            int magic = in.readInt();
            if(magic != 0xCAFEBABE) return;
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int cpCount = in.readUnsignedShort();
            String[] utf8 = new String[cpCount];
            for(int i = 1; i < cpCount; i++){
                int tag = in.readUnsignedByte();
                switch(tag){
                    case 1 -> utf8[i] = in.readUTF(); // Utf8
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> { in.skipBytes(8); i++; } // Long / Double occupy 2 slots
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    default -> { return; }
                }
            }
            // Check exact UTF-8 tokens for known Mindustry/Arc/JVM mutation targets & v7->v8 incompatibilities
            boolean hasObjectIntMapKeys = false;
            boolean hasToArrayKeysSeq = false;
            for(int i = 1; i < cpCount; i++){
                String s = utf8[i];
                if(s == null) continue;
                classifyToken(s, flags, hooks);
                if(s.equals("arc/struct/ObjectIntMap$Keys")) hasObjectIntMapKeys = true;
                if(s.equals("()Larc/struct/Seq;")) hasToArrayKeysSeq = true;
                if(s.equals("mindustry/ui/dialogs/ModsDialog$ModInfo")){
                    compat.add("Uses removed ModsDialog$ModInfo class");
                }
            }
            if(hasObjectIntMapKeys && hasToArrayKeysSeq){
                compat.add("Uses removed Arc method ObjectIntMap$Keys.toArray() -> Seq (crashes on Mindustry v160+)");
            }
        }catch(Throwable ignored){
        }
    }

    private static void classifyToken(String s, EnumSet<RiskFlag> flags, Set<String> hooks){
        if(s.equals("sun/misc/Unsafe")){
            flags.add(RiskFlag.UNSAFE);
            hooks.add("sun.misc.Unsafe");
        }else if(s.equals("java/lang/Thread") || s.equals("java/util/concurrent/ExecutorService")
            || s.equals("java/util/concurrent/ScheduledExecutorService") || s.equals("java/util/Timer")
            || s.equals("arc/util/Threads")){
            flags.add(RiskFlag.THREADS);
        }else if(s.equals("arc/util/Http") || s.startsWith("arc/util/Http$")){
            flags.add(RiskFlag.HTTP);
        }else if(s.equals("mindustry/gen/Groups")){
            flags.add(RiskFlag.GROUPS);
            hooks.add("Groups.*");
        }else if(s.equals("mindustry/net/Net") || s.equals("mindustry/core/NetClient") || s.equals("mindustry/core/NetServer")){
            flags.add(RiskFlag.NET);
        }else if(s.equals("mindustry/gen/EntityMapping")){
            flags.add(RiskFlag.ENTITY_MAPPING);
            hooks.add("EntityMapping");
        }else if(s.equals("mindustry/graphics/CacheLayer")){
            flags.add(RiskFlag.CACHE_LAYER);
            hooks.add("CacheLayer");
        }else if(s.equals("arc/util/CommandHandler")){
            flags.add(RiskFlag.COMMANDS);
            hooks.add("CommandHandler");
        }else if(s.equals("arc/input/KeyBind") || s.equals("mindustry/input/Binding")){
            flags.add(RiskFlag.KEYBINDS);
        }else if(s.startsWith("mindustry/graphics/Shaders")){
            flags.add(RiskFlag.SHADERS);
        }else if(s.equals("mindustry/ui/dialogs/ModsDialog") || s.equals("mindustry/ui/fragments/PlacementFragment")
            || s.equals("universe/ui/dialogs/AttachableDialog")){
            flags.add(RiskFlag.UI_OVERRIDE);
        }else if(s.equals("setInput")){
            hooks.add("Vars.control.input");
        }else if(s.equals("setDeltaProvider")){
            hooks.add("Time.deltaimpl");
        }else if(s.equals("maxSchematicSize") || s.equals("spawner") || s.equals("schematics")
            || s.equals("minZoom") || s.equals("maxZoom") || s.equals("testMobile")){
            flags.add(RiskFlag.GLOBALS);
            hooks.add(s);
        }else if(s.equals("campaignRules") || s.equals("listfrag")){
            flags.add(RiskFlag.UI_OVERRIDE);
            hooks.add("Vars.ui." + s);
        }else if(s.equals("AttachableDialog")){
            flags.add(RiskFlag.UI_OVERRIDE);
        }
    }

    private static void scanJsText(String text, EnumSet<RiskFlag> flags, Set<String> hooks, Set<String> compat){
        if(text == null || text.isEmpty()) return;
        if(text.contains("require(\"planet\")") || text.contains("require('planet')")){
            compat.add("JS script requires missing module 'planet'");
        }
        if(text.contains("Time.setDeltaProvider")){
            flags.add(RiskFlag.GLOBALS);
            hooks.add("Time.deltaimpl");
        }
        if(text.contains("Vars.control.setInput") || text.contains("Vars.control.input =")){
            flags.add(RiskFlag.GLOBALS);
            hooks.add("Vars.control.input");
        }
        if(text.contains("Vars.ui.mods") || text.contains("Vars.ui.database") || text.contains("Vars.ui.schematics")){
            flags.add(RiskFlag.UI_OVERRIDE);
        }
        if(text.contains("Http.get") || text.contains("Http.post") || text.contains("Http.request")){
            flags.add(RiskFlag.HTTP);
        }
        if(text.contains("Groups.") && text.contains("=")){
            flags.add(RiskFlag.GROUPS);
        }
        if(text.contains("KeyBind")){
            flags.add(RiskFlag.KEYBINDS);
        }
    }

    private static RiskLevel computeLevel(EnumSet<RiskFlag> flags){
        if(flags.contains(RiskFlag.UNSAFE)
            || flags.contains(RiskFlag.GROUPS)
            || flags.contains(RiskFlag.ENTITY_MAPPING)
            || flags.contains(RiskFlag.UI_OVERRIDE)
            || (flags.contains(RiskFlag.THREADS) && flags.contains(RiskFlag.NET))){
            return RiskLevel.HIGH;
        }
        if(flags.contains(RiskFlag.THREADS)
            || flags.contains(RiskFlag.NET)
            || flags.contains(RiskFlag.CACHE_LAYER)
            || flags.contains(RiskFlag.COMMANDS)
            || flags.contains(RiskFlag.GLOBALS)
            || flags.contains(RiskFlag.HTTP)
            || flags.contains(RiskFlag.SHADERS)){
            return RiskLevel.MEDIUM;
        }
        return RiskLevel.LOW;
    }
}
