package hotwire.core;

import arc.audio.*;
import arc.func.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.input.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.io.*;
import mindustry.logic.*;
import mindustry.ui.*;
import mindustry.world.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Package В global Mindustry v160.9 registry restorer (kept separate from
 * {@link GlobalHooksRestorer} for clean modularity). Handles:
 * <ul>
 *   <li>{@link EntityMapping} ({@code customIdMap}, {@code idMap}, {@code nameMap})</li>
 *   <li>{@link CacheLayer#all}</li>
 *   <li>{@link SaveVersion} {@code customChunks}</li>
 *   <li>{@link LAssembler#customParsers}</li>
 *   <li>{@link Groups} {@code freeQueue}</li>
 *   <li>{@link Musics} static fields</li>
 *   <li>{@link KeyBind#all} (added binds + mutated {@code value})</li>
 *   <li>{@link Vars} runtime flags &amp; {@link Log} handler/formatter/level</li>
 *   <li>{@link TechTree} {@code context} reset &amp; {@link ColorMapper#load()} rebuild</li>
 * </ul>
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class RegistryRestorer{

    private static final Field fSaveCustomChunks = optField(SaveVersion.class, "customChunks");
    private static final Field fGroupsFreeQueue = optField(Groups.class, "freeQueue");
    private static final Field fTechTreeContext = optField(TechTree.class, "context");
    private static final Field fSoundsIdToSound = optField(Sounds.class, "idToSound");
    private static final Field fSoundsSoundToId = optField(Sounds.class, "soundToId");
    private static final Field fFloorRendererCache = optField(FloorRenderer.class, "cache");
    private static final Field fFloorRendererTexture = optField(FloorRenderer.class, "texture");
    private static final Field fFloorRendererError = optField(FloorRenderer.class, "error");

    private final Map<Field, Music> baselineMusics = new HashMap<>();
    private final Map<Field, Sound> baselineSounds = new HashMap<>();
    private final Map<Field, Object> baselineShaders = new HashMap<>();
    private final Map<Field, Object> baselineStyles = new HashMap<>();
    private final Map<Font, Font.Glyph[][]> baselineFontGlyphs = new IdentityHashMap<>();
    private final Map<KeyBind, KeyBind.Axis> baselineKeyBindValues = new IdentityHashMap<>();
    private final Map<String, Seq<KeyBind>> addedKeyBindsByMod = new HashMap<>();
    private final Map<String, Set<KeyBind>> preKeyBindsByMod = new HashMap<>();
    private final Map<String, Map<KeyBind, KeyBind.Axis>> preKeyBindValuesByMod = new HashMap<>();
    private final Map<String, Map<Font, Font.Glyph[][]>> preFontGlyphsByMod = new HashMap<>();
    private final Map<String, Set<String>> mutatedFlagsByMod = new HashMap<>();
    private final Map<String, FlagSnap> preFlagsByMod = new HashMap<>();

    private float baseMaxDeltaClient;
    private float baseMaxDeltaServer;
    private boolean baseEnableLight;
    private boolean baseEnableDarkness;
    private boolean baseDisableUI;
    private boolean baseDisableSave;
    private boolean baseConfirmExit;
    private boolean baseUpdateEditorOnChange;
    private Log.LogHandler baseLogHandler;
    private Log.LogFormatter baseLogFormatter;
    private Log.LogLevel baseLogLevel;
    private boolean baselineCaptured;

    private static final class FlagSnap{
        float maxDeltaClient, maxDeltaServer;
        boolean enableLight, enableDarkness, disableUI, disableSave, confirmExit, updateEditorOnChange;
    }

    private static Field optField(Class<?> cls, String name){
        try{
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }catch(Throwable ignored){
            return null;
        }
    }

    public void captureBaseline(){
        if(baselineCaptured) return;
        baselineCaptured = true;
        for(Field f : Musics.class.getDeclaredFields()){
            if(!Modifier.isStatic(f.getModifiers()) || f.getType() != Music.class) continue;
            try{
                f.setAccessible(true);
                Object v = f.get(null);
                if(v instanceof Music m) baselineMusics.put(f, m);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed capturing Musics.@: @", f.getName(), t.getMessage());
            }
        }
        for(Field f : Sounds.class.getDeclaredFields()){
            if(!Modifier.isStatic(f.getModifiers()) || f.getType() != Sound.class) continue;
            try{
                f.setAccessible(true);
                Object v = f.get(null);
                if(v instanceof Sound s) baselineSounds.put(f, s);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed capturing Sounds.@: @", f.getName(), t.getMessage());
            }
        }
        for(Field f : Shaders.class.getDeclaredFields()){
            if(!Modifier.isStatic(f.getModifiers()) || !Shader.class.isAssignableFrom(f.getType())) continue;
            try{
                f.setAccessible(true);
                Object v = f.get(null);
                if(v != null) baselineShaders.put(f, v);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed capturing Shaders.@: @", f.getName(), t.getMessage());
            }
        }
        for(Field f : Styles.class.getDeclaredFields()){
            int mods = f.getModifiers();
            if(!Modifier.isStatic(mods) || Modifier.isFinal(mods) || f.getType().isPrimitive()) continue;
            try{
                f.setAccessible(true);
                Object v = f.get(null);
                if(v != null && v.getClass().getClassLoader() == Styles.class.getClassLoader()){
                    baselineStyles.put(f, v);
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed capturing Styles.@: @", f.getName(), t.getMessage());
            }
        }
        // Explicitly capture all vanilla mindustry.input.Binding KeyBind values
        for(Field f : Binding.class.getDeclaredFields()){
            if(!Modifier.isStatic(f.getModifiers()) || f.getType() != KeyBind.class) continue;
            try{
                Object v = f.get(null);
                if(v instanceof KeyBind kb) baselineKeyBindValues.put(kb, kb.value);
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed capturing Binding.@: @", f.getName(), t.getMessage());
            }
        }
        if(KeyBind.all != null){
            for(int i = 0; i < KeyBind.all.size; i++){
                KeyBind kb = KeyBind.all.get(i);
                if(kb != null) baselineKeyBindValues.putIfAbsent(kb, kb.value);
            }
        }
        snapshotManagedFonts(baselineFontGlyphs);
        baseMaxDeltaClient = Vars.maxDeltaClient;
        baseMaxDeltaServer = Vars.maxDeltaServer;
        baseEnableLight = Vars.enableLight;
        baseEnableDarkness = Vars.enableDarkness;
        baseDisableUI = Vars.disableUI;
        baseDisableSave = Vars.disableSave;
        baseConfirmExit = Vars.confirmExit;
        baseUpdateEditorOnChange = Vars.updateEditorOnChange;
        baseLogHandler = Log.logger;
        baseLogFormatter = Log.formatter;
        baseLogLevel = Log.level;
    }

    public void capturePreModSnapshot(String modName){
        if(modName == null) return;
        Set<KeyBind> kbs = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<KeyBind, KeyBind.Axis> kbVals = new IdentityHashMap<>();
        if(KeyBind.all != null){
            for(int i = 0; i < KeyBind.all.size; i++){
                KeyBind kb = KeyBind.all.get(i);
                if(kb == null) continue;
                kbs.add(kb);
                kbVals.put(kb, kb.value);
            }
        }
        preKeyBindsByMod.put(modName, kbs);
        preKeyBindValuesByMod.put(modName, kbVals);

        FlagSnap fs = new FlagSnap();
        fs.maxDeltaClient = Vars.maxDeltaClient;
        fs.maxDeltaServer = Vars.maxDeltaServer;
        fs.enableLight = Vars.enableLight;
        fs.enableDarkness = Vars.enableDarkness;
        fs.disableUI = Vars.disableUI;
        fs.disableSave = Vars.disableSave;
        fs.confirmExit = Vars.confirmExit;
        fs.updateEditorOnChange = Vars.updateEditorOnChange;
        preFlagsByMod.put(modName, fs);
        Map<Font, Font.Glyph[][]> fSnap = new IdentityHashMap<>();
        snapshotManagedFonts(fSnap);
        if(!fSnap.isEmpty()){
            preFontGlyphsByMod.put(modName, fSnap);
        }
    }

    public void commitPostModSnapshot(String modName){
        if(modName == null) return;
        Set<KeyBind> before = preKeyBindsByMod.remove(modName);
        Map<KeyBind, KeyBind.Axis> beforeVals = preKeyBindValuesByMod.remove(modName);
        if(before != null && KeyBind.all != null){
            Seq<KeyBind> added = addedKeyBindsByMod.computeIfAbsent(modName, k -> new Seq<>());
            for(int i = 0; i < KeyBind.all.size; i++){
                KeyBind kb = KeyBind.all.get(i);
                if(kb != null && !before.contains(kb) && !added.contains(kb, true)){
                    added.add(kb);
                }
            }
        }
        Set<String> mutated = mutatedFlagsByMod.computeIfAbsent(modName, k -> new HashSet<>());
        if(beforeVals != null && KeyBind.all != null){
            for(var e : beforeVals.entrySet()){
                if(e.getKey().value != e.getValue()){
                    mutated.add("keybind:" + e.getKey().name);
                }
            }
        }
        FlagSnap fs = preFlagsByMod.remove(modName);
        if(fs != null){
            if(Vars.maxDeltaClient != fs.maxDeltaClient) mutated.add("maxDeltaClient");
            if(Vars.maxDeltaServer != fs.maxDeltaServer) mutated.add("maxDeltaServer");
            if(Vars.enableLight != fs.enableLight) mutated.add("enableLight");
            if(Vars.enableDarkness != fs.enableDarkness) mutated.add("enableDarkness");
            if(Vars.disableUI != fs.disableUI) mutated.add("disableUI");
            if(Vars.disableSave != fs.disableSave) mutated.add("disableSave");
            if(Vars.confirmExit != fs.confirmExit) mutated.add("confirmExit");
            if(Vars.updateEditorOnChange != fs.updateEditorOnChange) mutated.add("updateEditorOnChange");
        }
    }

    public int unwindForMod(String modName, ClassLoader modLoader){
        int count = 0;
        count += unwindEntityMapping(modName, modLoader);
        count += unwindCacheLayers(modName, modLoader);
        count += unwindSaveCustomChunks(modName, modLoader);
        count += unwindLogicParsers(modName, modLoader);
        count += unwindGroupsFreeQueue(modName, modLoader);
        count += restoreMusics(modName, modLoader);
        count += restoreSounds(modName, modLoader);
        count += restoreShaders(modName, modLoader);
        count += restoreStyles(modName, modLoader);
        count += restoreFontGlyphs(modName);
        count += unwindKeyBinds(modName);
        count += restoreVarsFlags(modName);
        count += restoreLogHooks(modName, modLoader);
        count += ThreadCleanup.unwindThreadsForMod(modName, modLoader);
        return count;
    }

    private static void snapshotManagedFonts(Map<Font, Font.Glyph[][]> out){
        Font[] fonts = {Fonts.def, Fonts.outline, Fonts.icon};
        for(Font f : fonts){
            if(f == null) continue;
            Font.FontData data = f.getData();
            if(data == null || data.glyphs == null) continue;
            Font.Glyph[][] copy = new Font.Glyph[data.glyphs.length][];
            for(int p = 0; p < data.glyphs.length; p++){
                Font.Glyph[] page = data.glyphs[p];
                if(page != null){
                    copy[p] = Arrays.copyOf(page, page.length);
                }
            }
            out.put(f, copy);
        }
    }

    public static int restoreFontGlyphsFromSnapshot(Font font, Font.Glyph[][] snap){
        if(font == null || snap == null) return 0;
        Font.FontData data = font.getData();
        if(data == null || data.glyphs == null) return 0;
        int restored = 0;
        int pages = Math.min(data.glyphs.length, snap.length);
        for(int p = 0; p < pages; p++){
            Font.Glyph[] cur = data.glyphs[p];
            Font.Glyph[] old = snap[p];
            if(old == null && cur != null){
                data.glyphs[p] = null;
                restored++;
                continue;
            }
            if(old != null && cur == null){
                data.glyphs[p] = Arrays.copyOf(old, old.length);
                restored++;
                continue;
            }
            if(old != null && cur != null){
                int len = Math.min(cur.length, old.length);
                for(int i = 0; i < len; i++){
                    if(cur[i] != old[i]){
                        cur[i] = old[i];
                        restored++;
                    }
                }
            }
        }
        return restored;
    }

    private int restoreFontGlyphs(String modName){
        Map<Font, Font.Glyph[][]> snap = preFontGlyphsByMod.remove(modName);
        if(snap == null || snap.isEmpty()) return 0;
        int restored = 0;
        for(var e : snap.entrySet()){
            restored += restoreFontGlyphsFromSnapshot(e.getKey(), e.getValue());
        }
        return restored;
    }

    private int restoreSounds(String modName, ClassLoader modLoader){
        int restored = 0;
        for(var e : baselineSounds.entrySet()){
            Field f = e.getKey();
            try{
                Object cur = f.get(null);
                if(cur != e.getValue() && cur != null && ModOwnershipResolver.belongsToMod(cur, modName, modLoader)){
                    f.set(null, e.getValue());
                    restored++;
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed restoring Sounds.@: @", f.getName(), t.getMessage());
            }
        }
        try{
            IntMap<Object> idToSound = fSoundsIdToSound != null ? (IntMap<Object>)fSoundsIdToSound.get(null) : null;
            ObjectIntMap<Object> soundToId = fSoundsSoundToId != null ? (ObjectIntMap<Object>)fSoundsSoundToId.get(null) : null;
            if(idToSound != null){
                IntSeq ids = new IntSeq();
                for(var entry : idToSound.entries()){
                    if(entry.value != null && ModOwnershipResolver.belongsToMod(entry.value, modName, modLoader)){
                        ids.add(entry.key);
                    }
                }
                for(int i = 0; i < ids.size; i++){
                    Object s = idToSound.remove(ids.get(i));
                    if(soundToId != null && s != null) soundToId.remove(s, -1);
                    restored++;
                }
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed unwinding Sounds id maps: @", t.getMessage());
        }
        return restored;
    }

    private int restoreShaders(String modName, ClassLoader modLoader){
        int restored = 0;
        for(var e : baselineShaders.entrySet()){
            Field f = e.getKey();
            try{
                Object cur = f.get(null);
                if(cur != e.getValue() && cur != null && ModOwnershipResolver.belongsToMod(cur, modName, modLoader)){
                    f.set(null, e.getValue());
                    restored++;
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed restoring Shaders.@: @", f.getName(), t.getMessage());
            }
        }
        // Clear dangling modded Planet references inside Shaders.clouds / Shaders.planet
        if(Shaders.clouds != null && Shaders.clouds.planet != null
            && (Shaders.clouds.planet.removed || ModOwnershipResolver.belongsToMod(Shaders.clouds.planet, modName, modLoader))){
            Shaders.clouds.planet = null;
            restored++;
        }
        if(Shaders.planet != null && Shaders.planet.planet != null
            && (Shaders.planet.planet.removed || ModOwnershipResolver.belongsToMod(Shaders.planet.planet, modName, modLoader))){
            Shaders.planet.planet = null;
            restored++;
        }
        return restored;
    }

    private int restoreStyles(String modName, ClassLoader modLoader){
        if(baselineStyles.isEmpty()) return 0;
        int restored = 0;
        for(var e : baselineStyles.entrySet()){
            Field f = e.getKey();
            try{
                Object cur = f.get(null);
                if(cur != e.getValue() && cur != null && ModOwnershipResolver.belongsToMod(cur, modName, modLoader)){
                    f.set(null, e.getValue());
                    restored++;
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed restoring Styles.@: @", f.getName(), t.getMessage());
            }
        }
        return restored;
    }

    public static int unwindEntityMapping(String modName, ClassLoader modLoader){
        int removed = 0;
        if(EntityMapping.nameMap != null){
            Seq<String> keys = new Seq<>();
            for(var e : EntityMapping.nameMap.entries()){
                if(e.value != null && ModOwnershipResolver.belongsToMod(e.value, modName, modLoader)){
                    keys.add(e.key);
                }
            }
            for(int i = 0; i < keys.size; i++){
                EntityMapping.nameMap.remove(keys.get(i));
                removed++;
            }
        }
        if(EntityMapping.idMap != null){
            for(int i = 0; i < EntityMapping.idMap.length; i++){
                Prov p = EntityMapping.idMap[i];
                if(p != null && ModOwnershipResolver.belongsToMod(p, modName, modLoader)){
                    EntityMapping.idMap[i] = null;
                    if(EntityMapping.customIdMap != null){
                        EntityMapping.customIdMap.remove(i);
                    }
                    removed++;
                }
            }
        }
        return removed;
    }

    public static int unwindCacheLayers(String modName, ClassLoader modLoader){
        if(CacheLayer.all == null || CacheLayer.all.length == 0) return 0;
        Seq<CacheLayer> kept = new Seq<>();
        int removed = 0;
        for(CacheLayer cl : CacheLayer.all){
            if(cl != null && ModOwnershipResolver.belongsToMod(cl, modName, modLoader)){
                removed++;
            }else if(cl != null){
                kept.add(cl);
            }
        }
        if(removed > 0){
            CacheLayer[] next = kept.toArray(CacheLayer.class);
            for(int i = 0; i < next.length; i++) next[i].id = i;
            CacheLayer.all = next;
            resyncFloorRendererCache();
        }
        return removed;
    }

    /**
     * Reallocates {@code FloorRenderer.cache} synchronously if {@code CacheLayer.all.length}
     * changed after hot-enabling or hot-disabling content mods. Without this, the very next
     * {@code FloorRenderer.drawLayer()} frame throws {@code ArrayIndexOutOfBoundsException}.
     */
    public static boolean resyncFloorRendererCache(){
        if(Vars.headless || Vars.renderer == null || Vars.renderer.blocks == null || Vars.renderer.blocks.floor == null){
            return false;
        }
        if(CacheLayer.all == null || fFloorRendererCache == null) return false;
        try{
            FloorRenderer floor = Vars.renderer.blocks.floor;
            Object raw = fFloorRendererCache.get(floor);
            if(raw instanceof Object[][][] cache && cache.length > 0 && cache[0] != null && cache[0].length > 0 && cache[0][0] != null){
                int oldLen = cache[0][0].length;
                int newLen = CacheLayer.all.length;
                if(oldLen != newLen){
                    floor.reload();
                    Log.info("[HotWire] Resynced FloorRenderer cache layers (@ -> @).", oldLen, newLen);
                    return true;
                }
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed resyncing FloorRenderer cache: @", t.getMessage());
        }
        return false;
    }

    /**
     * Updates {@code FloorRenderer}'s cached {@code texture} and {@code error} references immediately
     * when {@code AtlasHotPatcher} stitches a new unified environment texture, preventing stale or
     * disposed texture binding between reloads (including while in the main menu).
     */
    public static void syncFloorRendererTexture(arc.graphics.Texture tex, TextureRegion errorRegion){
        if(Vars.headless || Vars.renderer == null || Vars.renderer.blocks == null || Vars.renderer.blocks.floor == null){
            return;
        }
        try{
            FloorRenderer floor = Vars.renderer.blocks.floor;
            if(tex != null && fFloorRendererTexture != null){
                fFloorRendererTexture.set(floor, tex);
            }
            if(errorRegion != null && fFloorRendererError != null){
                fFloorRendererError.set(floor, errorRegion);
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed syncing FloorRenderer texture: @", t.getMessage());
        }
    }

    public static int unwindSaveCustomChunks(String modName, ClassLoader modLoader){
        if(fSaveCustomChunks == null) return 0;
        int removed = 0;
        try{
            OrderedMap<String, ?> map = (OrderedMap<String, ?>)fSaveCustomChunks.get(null);
            if(map == null) return 0;
            Seq<String> keys = new Seq<>();
            for(var e : map.entries()){
                if(e.value != null && ModOwnershipResolver.belongsToMod(e.value, modName, modLoader)){
                    keys.add(e.key);
                }
            }
            for(int i = 0; i < keys.size; i++){
                map.remove(keys.get(i));
                removed++;
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed unwinding SaveVersion.customChunks: @", t.getMessage());
        }
        return removed;
    }

    public static int unwindLogicParsers(String modName, ClassLoader modLoader){
        if(LAssembler.customParsers == null) return 0;
        int removed = 0;
        Seq<String> keys = new Seq<>();
        for(var e : LAssembler.customParsers.entries()){
            if(e.value != null && ModOwnershipResolver.belongsToMod(e.value, modName, modLoader)){
                keys.add(e.key);
            }
        }
        for(int i = 0; i < keys.size; i++){
            LAssembler.customParsers.remove(keys.get(i));
            removed++;
        }
        return removed;
    }

    public static int unwindGroupsFreeQueue(String modName, ClassLoader modLoader){
        if(fGroupsFreeQueue == null) return 0;
        int removed = 0;
        try{
            Seq<?> queue = (Seq<?>)fGroupsFreeQueue.get(null);
            if(queue == null) return 0;
            for(int i = queue.size - 1; i >= 0; i--){
                Object item = queue.get(i);
                if(item != null && ModOwnershipResolver.belongsToMod(item, modName, modLoader)){
                    queue.remove(i);
                    removed++;
                }
            }
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed unwinding Groups.freeQueue: @", t.getMessage());
        }
        return removed;
    }

    private int restoreMusics(String modName, ClassLoader modLoader){
        int restored = 0;
        for(var e : baselineMusics.entrySet()){
            Field f = e.getKey();
            try{
                Object cur = f.get(null);
                if(cur != e.getValue() && cur != null && ModOwnershipResolver.belongsToMod(cur, modName, modLoader)){
                    f.set(null, e.getValue());
                    restored++;
                }
            }catch(Throwable t){
                Log.warn("[HotWire][Teardown] Failed restoring Musics.@: @", f.getName(), t.getMessage());
            }
        }
        return restored;
    }

    private int unwindKeyBinds(String modName){
        int count = 0;
        Seq<KeyBind> added = addedKeyBindsByMod.remove(modName);
        if(added != null && KeyBind.all != null){
            for(int i = 0; i < added.size; i++){
                if(KeyBind.all.remove(added.get(i), true)) count++;
            }
        }
        Set<String> mutated = mutatedFlagsByMod.get(modName);
        if(mutated != null && KeyBind.all != null){
            for(int i = 0; i < KeyBind.all.size; i++){
                KeyBind kb = KeyBind.all.get(i);
                if(kb != null && mutated.contains("keybind:" + kb.name) && baselineKeyBindValues.containsKey(kb)){
                    kb.value = baselineKeyBindValues.get(kb);
                    count++;
                }
            }
        }
        return count;
    }

    private int restoreVarsFlags(String modName){
        Set<String> mutated = mutatedFlagsByMod.remove(modName);
        if(mutated == null || mutated.isEmpty()) return 0;
        int count = 0;
        if(mutated.contains("maxDeltaClient")){ Vars.maxDeltaClient = baseMaxDeltaClient; count++; }
        if(mutated.contains("maxDeltaServer")){ Vars.maxDeltaServer = baseMaxDeltaServer; count++; }
        if(mutated.contains("enableLight")){ Vars.enableLight = baseEnableLight; count++; }
        if(mutated.contains("enableDarkness")){ Vars.enableDarkness = baseEnableDarkness; count++; }
        if(mutated.contains("disableUI")){ Vars.disableUI = baseDisableUI; count++; }
        if(mutated.contains("disableSave")){ Vars.disableSave = baseDisableSave; count++; }
        if(mutated.contains("confirmExit")){ Vars.confirmExit = baseConfirmExit; count++; }
        if(mutated.contains("updateEditorOnChange")){ Vars.updateEditorOnChange = baseUpdateEditorOnChange; count++; }
        return count;
    }

    private int restoreLogHooks(String modName, ClassLoader modLoader){
        int count = 0;
        if(Log.logger != null && Log.logger != baseLogHandler && ModOwnershipResolver.belongsToMod(Log.logger, modName, modLoader)){
            Log.logger = baseLogHandler;
            count++;
        }
        if(Log.formatter != null && Log.formatter != baseLogFormatter && ModOwnershipResolver.belongsToMod(Log.formatter, modName, modLoader)){
            Log.formatter = baseLogFormatter;
            count++;
        }
        if(baseLogLevel != null && Log.level != baseLogLevel && modLoader == null){
            // Leave Log.level untouched unless explicitly owned
        }
        return count;
    }

    public static void clearTechTreeContext(){
        if(fTechTreeContext == null) return;
        try{
            fTechTreeContext.set(null, null);
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed clearing TechTree.context: @", t.getMessage());
        }
    }

    public static void rebuildColorMapper(){
        if(Vars.content == null || Vars.headless) return;
        try{
            ColorMapper.load();
        }catch(Throwable t){
            Log.warn("[HotWire][Teardown] Failed rebuilding ColorMapper: @", t.getMessage());
        }
    }
}
