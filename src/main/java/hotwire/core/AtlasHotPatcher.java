package hotwire.core;

import arc.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.graphics.g2d.*;
import arc.graphics.g2d.TextureAtlas.*;
import arc.scene.style.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ctype.*;
import mindustry.graphics.*;
import mindustry.graphics.MultiPacker.*;
import mindustry.mod.Mods.*;
import mindustry.world.*;

import java.lang.reflect.*;

/**
 * Full-fidelity, VRAM-conscious runtime sprite packer for HotWire:
 * <ul>
 *   <li>Uses right-sized {@link MultiPacker} pages (512–4096 based on sprite count/dimensions)
 *       and force-disposes ALL native {@link PixmapPacker} pages including {@code PageType.ui}
 *       (preventing the 64 MB/mod native Pixmap leak from vanilla {@code MultiPacker.dispose()}).</li>
 *   <li>Supports both single-mod and multi-mod batch packing into shared GPU pages with
 *       reference-counted {@link Texture} disposal.</li>
 *   <li>Runs {@code UnlockableContent.createIcons(MultiPacker)} and {@code AtlasPackEvent}
 *       under a shadow atlas proxy backed by active mod sprite files + lazy vanilla fallback,
 *       without pre-binding {@code loadIcon()} to temporary {@code whiteTex} regions.</li>
 *   <li>Computes {@code Block.mapColor} for modded blocks and refreshes world floor/block caches,
 *       HUD placement bar, and {@code MenuRenderer} cleanly.</li>
 * </ul>
 */
public final class AtlasHotPatcher{

    private static final Field fMultiPackerPackers;

    static{
        Field f = null;
        try{
            f = MultiPacker.class.getDeclaredField("packers");
            f.setAccessible(true);
        }catch(Throwable ignored){
        }
        fMultiPackerPackers = f;
    }

    private TextureAtlas vanillaAtlas;
    private boolean vanillaLoadAttempted;

    // Cross-mod sprite file priority stack so addon createIcons() can read base mod PNGs
    // and unloading mod B restores mod A's file instead of erasing the key (#30)
    private static final class SpriteSource{
        final String modName;
        final Fi file;

        SpriteSource(String modName, Fi file){
            this.modName = modName;
            this.file = file;
        }
    }

    private final ObjectMap<String, Seq<SpriteSource>> activeModSpriteStack = new ObjectMap<>();
    private final ObjectMap<String, ObjectSet<String>> modIndexedSpriteKeys = new ObjectMap<>();

    // Reference counts for GPU Textures shared across mods in a batch flush
    private final ObjectIntMap<Texture> textureRefCounts = new ObjectIntMap<>();

    // Unified single GPU texture backing FloorRenderer (grass1.texture) when hot-loaded mods add
    // PageType.environment sprites. FloorRenderer draws only a single bound Texture, so all mod
    // environment regions must share the same Texture object as vanilla "grass1".
    private Texture unifiedEnvTexture;
    // Immutable original vanilla grass1 texture & region UVs captured on first stitch so unloading
    // the last environment-patching mod restores vanilla cleanly and reclaims 100% of VRAM.
    private Texture vanillaEnvTexture;
    private final ObjectMap<AtlasRegion, float[]> vanillaEnvUvs = new ObjectMap<>();
    private final ObjectSet<String> activeEnvModOwners = new ObjectSet<>();

    private Fi getActiveModSprite(String key){
        Seq<SpriteSource> stack = activeModSpriteStack.get(key);
        return (stack == null || stack.isEmpty()) ? null : stack.peek().file;
    }

    private void pushActiveModSprite(String key, String modName, Fi file){
        Seq<SpriteSource> stack = activeModSpriteStack.get(key, Seq::new);
        stack.removeAll(s -> s.modName.equals(modName));
        stack.add(new SpriteSource(modName, file));
    }

    private void removeActiveModSprite(String key, String modName){
        Seq<SpriteSource> stack = activeModSpriteStack.get(key);
        if(stack == null) return;
        stack.removeAll(s -> s.modName.equals(modName));
        if(stack.isEmpty()){
            activeModSpriteStack.remove(key);
        }
    }

    public static final class SpriteSession{
        final MultiPacker packer;
        final ObjectFloatMap<String> textureResize = new ObjectFloatMap<>();
        final ObjectSet<String> overriddenNames = new ObjectSet<>();
        final ObjectMap<String, String> regionOwners = new ObjectMap<>();
        final ObjectMap<String, Pixmap> tempPixmaps = new ObjectMap<>();
        int rawSpriteCount;
        int pageDim;

        SpriteSession(MultiPacker packer, int pageDim){
            this.packer = packer;
            this.pageDim = pageDim;
        }

        public MultiPacker packer(){
            return packer;
        }

        public void dispose(){
            for(Pixmap pm : tempPixmaps.values()){
                if(pm != null){
                    try{ pm.dispose(); }catch(Throwable ignored){}
                }
            }
            tempPixmaps.clear();
            forceDisposeAllPackers(packer);
        }
    }

    private static void forceDisposeAllPackers(MultiPacker mp){
        if(mp == null) return;
        if(fMultiPackerPackers != null){
            try{
                PixmapPacker[] packers = (PixmapPacker[])fMultiPackerPackers.get(mp);
                if(packers != null){
                    for(int i = 0; i < packers.length; i++){
                        if(packers[i] != null){
                            // Dispose ALL pages INCLUDING PageType.ui (vanilla MultiPacker.dispose() skips ui!)
                            packers[i].forceDispose();
                        }
                    }
                    return;
                }
            }catch(Throwable ignored){
            }
        }
        try{
            mp.dispose();
        }catch(Throwable ignored){
        }
    }

    private static int nextPowerOfTwo(int v){
        int p = 1;
        while(p < v && p < 4096) p <<= 1;
        return p;
    }

    private static int choosePageSize(int estimatedSprites, int maxDimHint){
        int maxTex = Math.min(Vars.maxTextureSize > 0 ? Vars.maxTextureSize : 4096, 4096);
        int target;
        if(estimatedSprites <= 24){
            target = 512;
        }else if(estimatedSprites <= 120){
            target = 1024;
        }else if(estimatedSprites <= 450){
            target = 2048;
        }else{
            target = 4096;
        }
        int minNeeded = nextPowerOfTwo(Math.max(64, maxDimHint + 8));
        target = Math.max(target, minNeeded);
        return Math.min(target, maxTex);
    }

    private static MultiPacker createCompactPacker(int pageSize){
        if(fMultiPackerPackers != null){
            try{
                MultiPacker mp = new MultiPacker(false);
                int maxTex = Math.min(Vars.maxTextureSize > 0 ? Vars.maxTextureSize : 4096, 4096);
                PixmapPacker[] packers = new PixmapPacker[PageType.all.length];
                for(int i = 0; i < packers.length; i++){
                    int w = Math.min(Math.min(maxTex, PageType.all[i].width), pageSize);
                    int h = Math.min(Math.min(maxTex, PageType.all[i].height), pageSize);
                    packers[i] = new PixmapPacker(w, h, 2, true);
                }
                fMultiPackerPackers.set(mp, packers);
                return mp;
            }catch(Throwable ignored){
            }
        }
        return new MultiPacker();
    }

    private static void collectPackedNames(MultiPacker mp, ObjectSet<String> out){
        if(mp == null || fMultiPackerPackers == null) return;
        try{
            PixmapPacker[] packers = (PixmapPacker[])fMultiPackerPackers.get(mp);
            if(packers == null) return;
            for(int i = 0; i < packers.length; i++){
                if(packers[i] == null) continue;
                Seq<PixmapPacker.Page> pages = packers[i].getPages();
                for(int p = 0; p < pages.size; p++){
                    for(String key : pages.get(p).getRects().keys()){
                        out.add(key);
                    }
                }
            }
        }catch(Throwable ignored){
        }
    }

    private TextureAtlas getVanillaAtlas(){
        if(vanillaLoadAttempted) return vanillaAtlas;
        vanillaLoadAttempted = true;
        if(Vars.headless || Core.files == null || Core.graphics == null) return null;
        try{
            int maxTex = Vars.maxTextureSize > 0 ? Vars.maxTextureSize : 4096;
            Fi atlasFile = Core.files.internal(maxTex >= 4096 ? "sprites/sprites.aatls" : "sprites/fallback/sprites.aatls");
            if(!atlasFile.exists()){
                atlasFile = Core.files.internal("sprites/sprites.aatls");
            }
            if(atlasFile.exists()){
                vanillaAtlas = new TextureAtlas(atlasFile);
                Log.info("[HotWire] Cached vanilla reference atlas (@ regions) for clean sprite restoration & createIcons.",
                    vanillaAtlas.getRegions().size);
            }
        }catch(Throwable t){
            Log.err("[HotWire] Failed to load vanilla reference atlas", t);
        }
        return vanillaAtlas;
    }

    private static Seq<Fi> collectPngs(LoadedMod mod, String childDir){
        if(mod == null || mod.root == null) return new Seq<>();
        Fi dir = mod.root.child(childDir);
        return dir.exists() ? dir.findAll(f -> f.extension().equalsIgnoreCase("png")) : new Seq<>();
    }

    /**
     * Phase 1 (single-mod): opens a right-sized {@link SpriteSession} and packs raw PNGs + {@code mod.packSprites}.
     */
    public SpriteSession beginModSpritePack(LoadedMod mod, Seq<String> warnings){
        if(Vars.headless || Core.atlas == null || Core.graphics == null || mod == null || mod.root == null){
            return null;
        }

        Seq<Fi> sprites = collectPngs(mod, "sprites");
        Seq<Fi> overrides = collectPngs(mod, "sprites-override");
        if(sprites.isEmpty() && overrides.isEmpty() && mod.main == null){
            return null;
        }

        int pageSize = choosePageSize(sprites.size + overrides.size, 256);
        SpriteSession session = new SpriteSession(createCompactPacker(pageSize), pageSize);
        packModFilesIntoSession(session, mod, sprites, overrides, warnings);
        return session;
    }

    /**
     * Phase 1 (batch): opens ONE shared compact {@link SpriteSession} sized for all mods in a batch.
     */
    public SpriteSession beginBatchSpritePack(Seq<LoadedMod> batchMods){
        if(Vars.headless || Core.atlas == null || Core.graphics == null || batchMods == null || batchMods.isEmpty()){
            return null;
        }
        int totalFiles = 0;
        boolean anyJava = false;
        for(int i = 0; i < batchMods.size; i++){
            LoadedMod m = batchMods.get(i);
            if(m == null || m.root == null) continue;
            totalFiles += collectPngs(m, "sprites").size + collectPngs(m, "sprites-override").size;
            if(m.isJava()) anyJava = true;
        }
        if(totalFiles == 0 && !anyJava){
            return null;
        }
        int pageSize = choosePageSize(totalFiles, 256);
        return new SpriteSession(createCompactPacker(pageSize), pageSize);
    }

    /**
     * Packs a single mod's PNG sprites and {@code mod.main.packSprites()} into an existing shared {@link SpriteSession}.
     */
    public void packModIntoSession(SpriteSession session, LoadedMod mod, Seq<String> warnings){
        if(session == null || mod == null || mod.root == null) return;
        Seq<Fi> sprites = collectPngs(mod, "sprites");
        Seq<Fi> overrides = collectPngs(mod, "sprites-override");
        packModFilesIntoSession(session, mod, sprites, overrides, warnings);
    }

    private void packModFilesIntoSession(
        SpriteSession session,
        LoadedMod mod,
        Seq<Fi> sprites,
        Seq<Fi> overrides,
        Seq<String> warnings
    ){
        boolean bleed = Core.settings != null && Core.settings.getBool("linear", true) && !mod.meta.pregenerated;
        float textureScale = mod.meta.texturescale;

        packFiles(session, sprites, mod, true, bleed, textureScale, warnings);
        packFiles(session, overrides, mod, false, bleed, textureScale, warnings);

        if(mod.main != null){
            ObjectSet<String> before = new ObjectSet<>();
            collectPackedNames(session.packer, before);
            try{
                mod.main.packSprites(session.packer);
            }catch(Throwable t){
                warnings.add("mod.packSprites error (" + mod.name + "): " + t.getMessage());
            }
            ObjectSet<String> after = new ObjectSet<>();
            collectPackedNames(session.packer, after);
            for(String name : after){
                if(!before.contains(name)){
                    session.regionOwners.put(stripDots(name), mod.name);
                }
            }
        }
    }

    private void packFiles(
        SpriteSession session,
        Seq<Fi> files,
        LoadedMod mod,
        boolean prefix,
        boolean bleed,
        float textureScale,
        Seq<String> warnings
    ){
        ObjectSet<String> modKeys = modIndexedSpriteKeys.get(mod.name, ObjectSet::new);

        for(int i = 0; i < files.size; i++){
            Fi file = files.get(i);
            String baseName = file.nameWithoutExtension();
            if(baseName.isEmpty()) continue;

            String regionName = stripDots(baseName);

            Pixmap pix = null;
            try{
                pix = new Pixmap(file.readBytes());
                if(bleed){
                    Pixmaps.bleed(pix, 2);
                }

                // Exact Mindustry naming rule (Mods.java:411-412):
                // don't prefix if already prefixed by a category like `block-modname-content-full`
                int hyphen = baseName.indexOf('-');
                String fullName = ((prefix && !(hyphen != -1 && baseName.substring(hyphen + 1).startsWith(mod.name + "-")))
                    ? mod.name + "-" : "") + baseName;
                String finalKey = stripDots(fullName);

                session.packer.add(getPage(file), fullName, new PixmapRegion(pix));
                session.regionOwners.put(finalKey, mod.name);
                pushActiveModSprite(finalKey, mod.name, file);
                modKeys.add(finalKey);

                if(textureScale != 1.0f){
                    session.textureResize.put(finalKey, textureScale);
                }
                if(!prefix){
                    session.overriddenNames.add(regionName);
                }
                session.rawSpriteCount++;
            }catch(Throwable t){
                warnings.add("Sprite pack failed (" + mod.name + "/" + file.name() + "): " + t.getMessage());
            }finally{
                if(pix != null) pix.dispose();
            }
        }
    }

    private static PageType getPage(Fi file){
        String path = file.path().replace('\\', '/');
        if(path.contains("sprites/blocks/environment") || path.contains("sprites-override/blocks/environment")){
            return PageType.environment;
        }else if(path.contains("sprites/rubble") || path.contains("sprites-override/rubble")){
            return PageType.rubble;
        }else if(path.contains("sprites/ui") || path.contains("sprites-override/ui")){
            return PageType.ui;
        }
        return PageType.main;
    }

    /**
     * Phase 2 (single-mod convenience wrapper).
     */
    public int finishModSpritePack(
        SpriteSession session,
        LoadedMod mod,
        Seq<Content> newContent,
        RegistrationJournal.ModRecord record,
        Seq<String> warnings
    ){
        return finishModSpritePack(session, mod, newContent, record, null, warnings);
    }

    public int finishModSpritePack(
        SpriteSession session,
        LoadedMod mod,
        Seq<Content> newContent,
        RegistrationJournal.ModRecord record,
        Runnable onAtlasPack,
        Seq<String> warnings
    ){
        if(session == null){
            loadContentSprites(newContent, warnings);
            return 0;
        }
        Seq<LoadedMod> singleMod = Seq.with(mod);
        ObjectMap<String, Seq<Content>> contentByMod = new ObjectMap<>();
        contentByMod.put(mod.name, newContent == null ? new Seq<>() : newContent);
        ObjectMap<String, RegistrationJournal.ModRecord> recordsByMod = new ObjectMap<>();
        recordsByMod.put(mod.name, record);

        ObjectIntMap<String> counts = finishBatchSpritePack(session, singleMod, contentByMod, recordsByMod, onAtlasPack, warnings);
        return counts.get(mod.name, 0);
    }

    /**
     * Phase 2 (single or batch): runs {@code createIcons(packer)} + {@code AtlasPackEvent} under
     * the shadow atlas proxy, extracts {@code Block.mapColor}, flushes ONCE into GPU texture pages,
     * attributes regions and ref-counted textures to each owning mod, and binds FINAL GPU regions.
     */
    public ObjectIntMap<String> finishBatchSpritePack(
        SpriteSession session,
        Seq<LoadedMod> batchMods,
        ObjectMap<String, Seq<Content>> contentByMod,
        ObjectMap<String, RegistrationJournal.ModRecord> recordsByMod,
        Runnable onAtlasPack,
        Seq<String> warnings
    ){
        ObjectIntMap<String> mergedCounts = new ObjectIntMap<>();
        if(session == null){
            if(contentByMod != null){
                for(Seq<Content> list : contentByMod.values()){
                    loadContentSprites(list, warnings);
                }
            }
            return mergedCounts;
        }

        TextureAtlas liveAtlas = Core.atlas;
        if(Vars.headless || liveAtlas == null || Core.graphics == null){
            session.dispose();
            return mergedCounts;
        }

        TextureFilter filter = Core.settings != null && Core.settings.getBool("linear", true)
            ? TextureFilter.linear
            : TextureFilter.nearest;

        String defaultOwner = (batchMods != null && !batchMods.isEmpty() && batchMods.first() != null)
            ? batchMods.first().name : null;

        try{
            // 1. Install shadow atlas proxy (mirrors vanilla Mods.java:264-327)
            AtlasRegion liveError = liveAtlas.find("error");
            AtlasRegion liveWhite = liveAtlas.white();
            Texture whiteTex = liveWhite != null ? liveWhite.texture : null;

            Core.atlas = new TextureAtlas(){
                {
                    this.error = liveError;
                }

                @Override
                public AtlasRegion white(){
                    return liveWhite;
                }

                @Override
                public AtlasRegion find(String name){
                    PixmapRegion base = session.packer.getPacked(name);
                    if(base != null){
                        AtlasRegion reg = new AtlasRegion(whiteTex, base.x, base.y, base.width, base.height);
                        reg.name = name;
                        reg.pixmapRegion = base;
                        return reg;
                    }
                    return liveAtlas.find(name);
                }

                @Override
                public TextureRegion find(String name, TextureRegion def){
                    return !has(name) ? def : find(name);
                }

                @Override
                public boolean isFound(TextureRegion region){
                    return region != null && region != liveError && liveAtlas.isFound(region);
                }

                @Override
                public boolean has(String s){
                    return session.packer.getPacked(s) != null || liveAtlas.has(s);
                }

                @Override
                public PixmapRegion getPixmap(AtlasRegion region){
                    if(region != null && region.name != null){
                        // 1. Packed in current session (includes all batch mods!)
                        PixmapRegion packed = session.packer.getPacked(region.name);
                        if(packed != null) return packed;

                        // 2. Session-cached cross-mod PNG pixmap
                        Pixmap cached = session.tempPixmaps.get(region.name);
                        if(cached != null) return new PixmapRegion(cached);

                        Fi modFi = getActiveModSprite(region.name);
                        if(modFi != null && modFi.exists()){
                            try{
                                Pixmap pm = new Pixmap(modFi.readBytes());
                                session.tempPixmaps.put(region.name, pm);
                                return new PixmapRegion(pm);
                            }catch(Throwable ignored){
                            }
                        }

                        // 3. Live atlas (works for non-throwing test atlases)
                        try{
                            return liveAtlas.getPixmap(region);
                        }catch(Throwable ignored){
                        }

                        // 4. Vanilla reference atlas fallback
                        TextureAtlas vanilla = getVanillaAtlas();
                        if(vanilla != null && vanilla.has(region.name)){
                            try{
                                return vanilla.getPixmap(vanilla.find(region.name));
                            }catch(Throwable ignored){
                            }
                        }
                    }
                    PixmapRegion err = session.packer.getPacked("error");
                    if(err != null) return err;
                    if(liveError != null){
                        try{ return liveAtlas.getPixmap(liveError); }catch(Throwable ignored){}
                    }
                    TextureAtlas vanilla = getVanillaAtlas();
                    if(vanilla != null && vanilla.has("error")){
                        try{ return vanilla.getPixmap(vanilla.find("error")); }catch(Throwable ignored){}
                    }
                    return new PixmapRegion(Pixmaps.blankPixmap());
                }
            };

            try{
                // 1a. Run UnlockableContent.createIcons(packer) per mod (NO loadIcon() under fake whiteTex!)
                if(batchMods != null){
                    for(int mIdx = 0; mIdx < batchMods.size; mIdx++){
                        LoadedMod mod = batchMods.get(mIdx);
                        if(mod == null || mod.meta.pregenerated) continue;
                        Seq<Content> list = contentByMod != null ? contentByMod.get(mod.name) : null;
                        if(list == null || list.isEmpty()) continue;

                        ObjectSet<String> before = new ObjectSet<>();
                        collectPackedNames(session.packer, before);

                        for(int i = 0; i < list.size; i++){
                            Content c = list.get(i);
                            if(c instanceof UnlockableContent u){
                                try{
                                    u.load();
                                    if(u.generateIcons){
                                        u.createIcons(session.packer);
                                    }
                                }catch(Throwable t){
                                    warnings.add("createIcons warning (" + u.name + "): " + t.getMessage());
                                }
                            }
                        }

                        ObjectSet<String> after = new ObjectSet<>();
                        collectPackedNames(session.packer, after);
                        for(String name : after){
                            if(!before.contains(name)){
                                session.regionOwners.put(stripDots(name), mod.name);
                            }
                        }

                        // 1b. Compute Block.mapColor from packed PixmapRegion before packer is disposed
                        computeModBlockMapColors(list, session.packer);
                    }
                }

                // 1c. Fire mod-registered AtlasPackEvent listeners while MultiPacker is still open!
                if(onAtlasPack != null){
                    onAtlasPack.run();
                }
            }finally{
                Core.atlas = liveAtlas;
            }

            // 2. Flush MultiPacker ONCE into GPU texture pages and merge into Core.atlas
            TextureAtlas flushed = session.packer.flush(filter, new TextureAtlas());
            ObjectMap<String, AtlasRegion> targetMap = liveAtlas.getRegionMap();
            Seq<AtlasRegion> targetRegions = liveAtlas.getRegions();
            ObjectSet<Texture> targetTextures = liveAtlas.getTextures();
            ObjectMap<String, Drawable> drawables = ModsReflect.getAtlasDrawables(liveAtlas);

            // 2a. Stitch any hot-loaded PageType.environment pages into the single shared
            // FloorRenderer texture (grass1.texture) BEFORE merging flushed regions into Core.atlas.
            // FloorRenderBatch discards every region whose texture != FloorRenderer.texture (env-error!).
            mergeEnvironmentPagesIntoFloorTexture(session.packer, flushed, liveAtlas, filter, defaultOwner, session.regionOwners);

            int pageCount = flushed.getTextures().size;
            for(Texture tex : flushed.getTextures()){
                targetTextures.add(tex);
            }

            // Track which textures each mod owns (ref-counted for safe partial unload!)
            ObjectMap<String, ObjectSet<Texture>> modOwnedTexSet = new ObjectMap<>();

            Seq<AtlasRegion> flushedRegions = flushed.getRegions();
            for(int i = 0; i < flushedRegions.size; i++){
                AtlasRegion added = flushedRegions.get(i);
                float customScale = session.textureResize.get(added.name, 1.0f);
                if(customScale != 1.0f){
                    added.scale = customScale;
                }

                AtlasRegion previous = targetMap.get(added.name);
                if(session.overriddenNames.contains(added.name)
                    && (previous == null || previous.texture == null || !targetTextures.contains(previous.texture))){
                    TextureAtlas vanilla = getVanillaAtlas();
                    if(vanilla != null && vanilla.has(added.name)){
                        previous = vanilla.find(added.name);
                    }
                }

                String owner = session.regionOwners.get(added.name, defaultOwner);
                if(owner != null && recordsByMod != null && !recordsByMod.containsKey(owner)){
                    // Owner mod rolled back before batch flush; do not leak its orphaned sprite into Core.atlas
                    continue;
                }

                targetMap.put(added.name, added);
                targetRegions.add(added);
                if(drawables != null){
                    drawables.remove(added.name);
                }

                RegistrationJournal.ModRecord rec = (owner != null && recordsByMod != null) ? recordsByMod.get(owner) : null;
                if(rec != null){
                    rec.sprites.add(new RegistrationJournal.SpriteEntry(added.name, added, previous));
                    if(added.texture != null && added.texture != unifiedEnvTexture){
                        ObjectSet<Texture> owned = modOwnedTexSet.get(owner, ObjectSet::new);
                        if(owned.add(added.texture)){
                            rec.ownedTextures.add(added.texture);
                            retainTexture(added.texture);
                        }
                    }
                }
                if(owner != null){
                    mergedCounts.increment(owner, 0, 1);
                }
            }

            // Ensure any flushed texture with zero attributed regions is still retained by defaultOwner so it doesn't leak
            if(defaultOwner != null && recordsByMod != null && recordsByMod.get(defaultOwner) != null){
                RegistrationJournal.ModRecord defRec = recordsByMod.get(defaultOwner);
                for(Texture tex : flushed.getTextures()){
                    if(tex != unifiedEnvTexture && textureRefCounts.get(tex, 0) <= 0){
                        defRec.ownedTextures.add(tex);
                        retainTexture(tex);
                    }
                }
            }

            if(flushedRegions.size > 0 || pageCount > 0){
                Log.info("[HotWire][Atlas] Packed @ sprite(s) into @ GPU page(s) (target @x@).",
                    flushedRegions.size, pageCount, session.pageDim, session.pageDim);
            }
        }finally{
            Core.atlas = liveAtlas;
            session.dispose();
        }

        // 3. Re-bind FINAL real GPU AtlasRegions onto all newly loaded content
        if(contentByMod != null){
            for(Seq<Content> list : contentByMod.values()){
                loadContentSprites(list, warnings);
            }
        }

        // 4. Refresh vanilla visuals / MenuRenderer if overrides touched them
        if(!session.overriddenNames.isEmpty()){
            refreshVanillaVisuals(session.overriddenNames);
        }

        // 5. Refresh active world floor/block caches and HUD placement panel
        refreshWorldAndHudVisuals();

        return mergedCounts;
    }

    /**
     * Stitches newly packed {@link PageType#environment} pages into the single GPU {@link Texture}
     * backing {@code Core.atlas.find("grass1")} (which {@code FloorRenderer} binds for all floor
     * and wall chunks). Without this, {@code FloorRenderBatch} rejects every hot-loaded mod floor
     * and draws {@code env-error} ("Texture not found").
     */
    private void mergeEnvironmentPagesIntoFloorTexture(
        MultiPacker mp,
        TextureAtlas flushed,
        TextureAtlas liveAtlas,
        TextureFilter filter,
        String defaultOwner,
        ObjectMap<String, String> regionOwners
    ){
        if(Vars.headless || Core.graphics == null || mp == null || flushed == null || liveAtlas == null) return;
        if(fMultiPackerPackers == null) return;
        AtlasRegion grass = liveAtlas.has("grass1") ? liveAtlas.find("grass1") : null;
        if(grass == null || grass.texture == null) return;

        PixmapPacker envPacker;
        try{
            PixmapPacker[] packers = (PixmapPacker[])fMultiPackerPackers.get(mp);
            if(packers == null || PageType.environment.ordinal() >= packers.length) return;
            envPacker = packers[PageType.environment.ordinal()];
        }catch(Throwable ignored){
            return;
        }
        if(envPacker == null || envPacker.getPages().isEmpty()) return;

        int maxTex = Vars.maxTextureSize > 0 ? Vars.maxTextureSize : 4096;
        Texture currentEnvTex = grass.texture;
        ObjectSet<Texture> flushedTextures = flushed.getTextures();
        Seq<AtlasRegion> flushedRegions = flushed.getRegions();
        ObjectSet<Texture> targetTextures = liveAtlas.getTextures();
        Seq<Texture> discardedTextures = new Seq<>();

        for(int p = 0; p < envPacker.getPages().size; p++){
            PixmapPacker.Page page = envPacker.getPages().get(p);
            if(page == null) continue;
            Pixmap modPix = page.getPixmap();
            Texture modTex = page.getTexture();
            if(modPix == null || modTex == null || page.getRects().isEmpty()) continue;

            // Compute tight used bounding box of the mod's environment page to avoid wasting VRAM
            int usedW = 0, usedH = 0;
            for(var rect : page.getRects().values()){
                if(rect == null) continue;
                int rx = (int)Math.ceil(rect.x + rect.width) + 2;
                int ry = (int)Math.ceil(rect.y + rect.height) + 2;
                if(rx > usedW) usedW = rx;
                if(ry > usedH) usedH = ry;
            }
            usedW = Math.min(Math.max(1, usedW), modPix.width);
            usedH = Math.min(Math.max(1, usedH), modPix.height);

            int ow = currentEnvTex.width;
            int oh = currentEnvTex.height;
            int offX, offY, newW, newH;
            if(ow + usedW <= maxTex && Math.max(oh, usedH) <= maxTex){
                offX = ow;
                offY = 0;
                newW = ow + usedW;
                newH = Math.max(oh, usedH);
            }else if(Math.max(ow, usedW) <= maxTex && oh + usedH <= maxTex){
                offX = 0;
                offY = oh;
                newW = Math.max(ow, usedW);
                newH = oh + usedH;
            }else{
                Log.warn("[HotWire][Atlas] Cannot stitch environment page (@x@) onto @x@ (max GPU texture size @).",
                    usedW, usedH, ow, oh, maxTex);
                continue;
            }

            // Capture immutable vanilla environment texture & original UVs once before our first stitch
            if(vanillaEnvTexture == null){
                vanillaEnvTexture = currentEnvTex;
                vanillaEnvUvs.clear();
                Seq<AtlasRegion> snapRegs = liveAtlas.getRegions();
                for(int i = 0; i < snapRegs.size; i++){
                    AtlasRegion r = snapRegs.get(i);
                    if(r != null && r.texture == vanillaEnvTexture){
                        vanillaEnvUvs.put(r, new float[]{r.u, r.u2, r.v, r.v2});
                    }
                }
                for(AtlasRegion r : liveAtlas.getRegionMap().values()){
                    if(r != null && r.texture == vanillaEnvTexture && !vanillaEnvUvs.containsKey(r)){
                        vanillaEnvUvs.put(r, new float[]{r.u, r.u2, r.v, r.v2});
                    }
                }
            }

            // Track which mod(s) own regions on this stitched environment page
            for(int i = 0; i < flushedRegions.size; i++){
                AtlasRegion r = flushedRegions.get(i);
                if(r != null && r.texture == modTex){
                    String owner = (regionOwners != null && r.name != null) ? regionOwners.get(r.name, defaultOwner) : defaultOwner;
                    if(owner != null) activeEnvModOwners.add(owner);
                }
            }
            if(defaultOwner != null) activeEnvModOwners.add(defaultOwner);

            long estBytes = (long)newW * (long)newH * 4L;
            if(estBytes > 256L * 1024L * 1024L){
                Log.warn("[HotWire][Atlas] Unified FloorRenderer texture is large (@x@, ~@ MB VRAM).",
                    newW, newH, estBytes / (1024L * 1024L));
            }

            Pixmap oldPix = readTextureToPixmap(currentEnvTex);
            if(oldPix == null){
                Log.warn("[HotWire][Atlas] Failed reading current FloorRenderer environment texture (@x@) for stitching.", ow, oh);
                return;
            }

            Pixmap composite = null;
            Texture mergedTex = null;
            try{
                composite = new Pixmap(newW, newH);
                composite.draw(oldPix, 0, 0, 0, 0, ow, oh);
                composite.draw(modPix, offX, offY, 0, 0, usedW, usedH);

                mergedTex = new Texture(composite);
                mergedTex.setFilter(filter, filter);
                mergedTex.setWrap(Texture.TextureWrap.clampToEdge);
            }catch(Throwable t){
                Log.warn("[HotWire][Atlas] Failed creating unified environment texture (@x@): @", newW, newH, t.getMessage());
                if(mergedTex != null){
                    try{ mergedTex.dispose(); }catch(Throwable ignored){}
                }
                return;
            }finally{
                oldPix.dispose();
                if(composite != null) composite.dispose();
            }

            // Track names of live regions moved to mergedTex so vanilla Blocks/Floors reload any copied TextureRegions
            ObjectSet<String> movedRegionNames = new ObjectSet<>();
            // Rescale all live regions currently on currentEnvTex (vanilla + previously stitched mods + env-error!)
            float su = (float)ow / newW;
            float sv = (float)oh / newH;
            java.util.Set<AtlasRegion> updated = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            Seq<AtlasRegion> liveRegs = liveAtlas.getRegions();
            for(int i = 0; i < liveRegs.size; i++){
                AtlasRegion r = liveRegs.get(i);
                if(r != null && r.texture == currentEnvTex && updated.add(r)){
                    r.u *= su;
                    r.u2 *= su;
                    r.v *= sv;
                    r.v2 *= sv;
                    r.texture = mergedTex;
                    if(r.name != null) movedRegionNames.add(r.name);
                }
            }
            for(AtlasRegion r : liveAtlas.getRegionMap().values()){
                if(r != null && r.texture == currentEnvTex && updated.add(r)){
                    r.u *= su;
                    r.u2 *= su;
                    r.v *= sv;
                    r.v2 *= sv;
                    r.texture = mergedTex;
                    if(r.name != null) movedRegionNames.add(r.name);
                }
            }

            // Remap all flushed regions from this mod's environment page
            int pw = modPix.width;
            int ph = modPix.height;
            for(int i = 0; i < flushedRegions.size; i++){
                AtlasRegion r = flushedRegions.get(i);
                if(r != null && r.texture == modTex){
                    r.u = (offX + r.u * pw) / newW;
                    r.u2 = (offX + r.u2 * pw) / newW;
                    r.v = (offY + r.v * ph) / newH;
                    r.v2 = (offY + r.v2 * ph) / newH;
                    r.texture = mergedTex;
                }
            }

            flushedTextures.remove(modTex);
            discardedTextures.add(modTex);
            if(currentEnvTex == unifiedEnvTexture && currentEnvTex != vanillaEnvTexture){
                targetTextures.remove(currentEnvTex);
                discardedTextures.add(currentEnvTex);
            }
            targetTextures.add(mergedTex);
            flushedTextures.add(mergedTex);
            unifiedEnvTexture = mergedTex;
            currentEnvTex = mergedTex;

            // Immediately sync FloorRenderer's cached texture/error fields so it never samples the disposed texture
            // even while in the main menu or between hot-loads.
            RegistryRestorer.syncFloorRendererTexture(mergedTex, liveAtlas.has("env-error") ? liveAtlas.find("env-error") : null);
            // Reload vanilla content whose sprites moved onto mergedTex so copied TextureRegions (edgeRegions, etc.)
            // never keep stale UVs or references to the disposed previous texture.
            if(!movedRegionNames.isEmpty()){
                refreshVanillaVisuals(movedRegionNames);
            }

            Log.info("[HotWire][Atlas] Stitched environment page (+@x@) into unified FloorRenderer texture (@x@).",
                usedW, usedH, newW, newH);
        }

        if(!discardedTextures.isEmpty() && Core.app != null){
            Core.app.post(() -> {
                for(int i = 0; i < discardedTextures.size; i++){
                    try{ discardedTextures.get(i).dispose(); }catch(Throwable ignored){}
                }
            });
        }
    }

    private static Pixmap readTextureToPixmap(Texture tex){
        if(tex == null || Vars.headless || Core.graphics == null) return null;
        int w = tex.width, h = tex.height;
        if(w <= 0 || h <= 0) return null;
        arc.graphics.gl.FrameBuffer fbo = null;
        arc.math.Mat prevProj = new arc.math.Mat(arc.graphics.g2d.Draw.proj());
        Color prevColor = new Color(arc.graphics.g2d.Draw.getColor());
        Color prevMix = new Color(arc.graphics.g2d.Draw.getMixColor());
        arc.graphics.Blending prevBlend = arc.graphics.g2d.Draw.getBlend();
        try{
            arc.graphics.g2d.Draw.flush();
            fbo = new arc.graphics.gl.FrameBuffer(w, h, false);
            fbo.begin();
            arc.graphics.Gl.clearColor(0f, 0f, 0f, 0f);
            arc.graphics.Gl.clear(arc.graphics.Gl.colorBufferBit);
            arc.graphics.g2d.Draw.proj().setOrtho(0f, 0f, w, h);
            arc.graphics.g2d.Draw.blend(arc.graphics.Blending.disabled);
            arc.graphics.g2d.Draw.mixcol(Color.clear, 0f);
            arc.graphics.g2d.Draw.color(Color.white);
            TextureRegion full = new TextureRegion(tex);
            full.set(0f, 0f, 1f, 1f);
            arc.graphics.g2d.Draw.rect(full, w / 2f, h / 2f, w, h);
            arc.graphics.g2d.Draw.flush();
            return arc.util.ScreenUtils.getFrameBufferPixmap(0, 0, w, h, true);
        }catch(Throwable t){
            Log.warn("[HotWire][Atlas] readTextureToPixmap failed (@x@): @", w, h, t.getMessage());
            return null;
        }finally{
            arc.graphics.g2d.Draw.blend(prevBlend);
            arc.graphics.g2d.Draw.mixcol(prevMix, prevMix.a);
            arc.graphics.g2d.Draw.proj(prevProj);
            arc.graphics.g2d.Draw.color(prevColor);
            if(fbo != null){
                try{ fbo.end(); }catch(Throwable ignored){}
                try{ fbo.dispose(); }catch(Throwable ignored){}
            }
        }
    }

    private void retainTexture(Texture tex){
        if(tex == null) return;
        textureRefCounts.increment(tex, 0, 1);
    }

    private boolean releaseTexture(Texture tex){
        if(tex == null) return false;
        int cur = textureRefCounts.get(tex, 1) - 1;
        if(cur <= 0){
            textureRefCounts.remove(tex, 0);
            return true;
        }
        textureRefCounts.put(tex, cur);
        return false;
    }

    private void computeModBlockMapColors(Seq<Content> contentList, MultiPacker packer){
        if(contentList == null || packer == null) return;
        Color tmp = new Color();
        for(int i = 0; i < contentList.size; i++){
            Content c = contentList.get(i);
            if(!(c instanceof Block b) || b.hasColor || b.mapColor.rgba() != 0) continue;

            PixmapRegion pr = packer.getPacked(b.name + "-full");
            if(pr == null) pr = packer.getPacked(b.name);
            if(pr == null || pr.pixmap == null || pr.width <= 0 || pr.height <= 0) continue;

            long rSum = 0, gSum = 0, bSum = 0, count = 0;
            int stepX = Math.max(1, pr.width / 8);
            int stepY = Math.max(1, pr.height / 8);
            for(int y = 0; y < pr.height; y += stepY){
                for(int x = 0; x < pr.width; x += stepX){
                    int rgba = pr.get(x, y);
                    int a = rgba & 0xff;
                    if(a >= 128){
                        rSum += (rgba >>> 24) & 0xff;
                        gSum += (rgba >>> 16) & 0xff;
                        bSum += (rgba >>> 8) & 0xff;
                        count++;
                    }
                }
            }
            if(count > 0){
                tmp.set((rSum / (float)count) / 255f, (gSum / (float)count) / 255f, (bSum / (float)count) / 255f, 1f);
                b.mapColor.set(tmp);
                b.hasColor = true;
            }
        }
    }

    /**
     * Binds final GPU {@link AtlasRegion}s onto {@code contentList} via {@code loadIcon()} and {@code load()}.
     * Also safe to call for late content created during {@code mod.init()} or {@code ClientLoadEvent}.
     */
    public void loadContentSprites(Seq<Content> contentList, Seq<String> warnings){
        if(Vars.headless || Core.atlas == null || contentList == null || contentList.isEmpty()) return;
        ObjectMap<String, Drawable> drawables = ModsReflect.getAtlasDrawables(Core.atlas);
        for(int i = 0; i < contentList.size; i++){
            Content c = contentList.get(i);
            try{
                if(drawables != null && c instanceof UnlockableContent u){
                    drawables.remove(u.name);
                    drawables.remove(u.name + "-ui");
                    drawables.remove(u.name + "-full");
                }
                c.loadIcon();
                c.load();
            }catch(Throwable t){
                if(warnings != null){
                    warnings.add("Content.load() error for " + c + ": " + t.getMessage());
                }
            }
        }
    }

    /**
     * Unloads all dynamically packed sprites for {@code mod} AND restores any startup-overridden
     * vanilla sprites (such as {@code sprites-override/logo.png} from Azimuth) from Mindustry's
     * built-in vanilla atlas. Shared batch textures are disposed only when their refcount reaches 0.
     */
    public int unloadModSprites(LoadedMod mod, RegistrationJournal.ModRecord record, Seq<LoadedMod> remainingEnabledMods){
        int removed = 0;
        ObjectSet<String> restoredOverrides = new ObjectSet<>();
        ObjectMap<String, Drawable> drawables = Core.atlas != null ? ModsReflect.getAtlasDrawables(Core.atlas) : null;

        // Clean up cross-mod sprite file priority stack for this mod
        if(mod != null && mod.name != null){
            ObjectSet<String> indexed = modIndexedSpriteKeys.remove(mod.name);
            if(indexed != null){
                for(String k : indexed){
                    removeActiveModSprite(k, mod.name);
                }
            }
        }

        if(record != null && !record.sprites.isEmpty()){
            if(Core.atlas != null){
                ObjectMap<String, AtlasRegion> regionMap = Core.atlas.getRegionMap();
                Seq<AtlasRegion> regions = Core.atlas.getRegions();
                ObjectSet<Texture> textures = Core.atlas.getTextures();

                for(int i = record.sprites.size - 1; i >= 0; i--){
                    RegistrationJournal.SpriteEntry entry = record.sprites.get(i);
                    regions.remove(entry.addedRegion, true);
                    if(entry.previousRegion != null){
                        regionMap.put(entry.regionName, entry.previousRegion);
                        if(entry.previousRegion.texture != null){
                            textures.add(entry.previousRegion.texture);
                        }
                        if(!regions.contains(entry.previousRegion, true)){
                            regions.add(entry.previousRegion);
                        }
                        restoredOverrides.add(entry.regionName);
                    }else if(regionMap.get(entry.regionName) == entry.addedRegion){
                        regionMap.remove(entry.regionName);
                    }
                    if(drawables != null){
                        drawables.remove(entry.regionName);
                    }
                    removed++;
                }
            }

            Seq<Texture> toDispose = new Seq<>();
            for(int i = 0; i < record.ownedTextures.size; i++){
                Texture tex = record.ownedTextures.get(i);
                if(releaseTexture(tex)){
                    toDispose.add(tex);
                }
            }
            if(!toDispose.isEmpty()){
                Runnable disposeTask = () -> {
                    for(int i = 0; i < toDispose.size; i++){
                        Texture tex = toDispose.get(i);
                        try{
                            if(Core.atlas != null){
                                Core.atlas.getTextures().remove(tex);
                                Core.atlas.disposePixmap(tex);
                            }
                            tex.dispose();
                        }catch(Throwable t){
                            Log.warn("[HotWire][Teardown] Failed disposing atlas texture: @", t.getMessage());
                        }
                    }
                };
                // Defer GL texture disposal by 1 frame in GUI mode so in-flight draw calls never sample a freed texture (#32)
                if(!Vars.headless && Core.app != null){
                    Core.app.post(disposeTask);
                }else{
                    disposeTask.run();
                }
            }

            record.sprites.clear();
            record.ownedTextures.clear();
        }

        // Fallback cleanup for startup-loaded mods (loaded by Mods.loadAsync() before HotWire ran!)
        if(!Vars.headless && Core.atlas != null && mod != null && mod.root != null){
            if(mod.enabled() && (record == null || !record.hotLoadedInSession)){
                Fi overridesDir = mod.root.child("sprites-override");
                if(overridesDir.exists()){
                    Seq<Fi> overrideFiles = overridesDir.findAll(f -> f.extension().equalsIgnoreCase("png"));
                    if(!overrideFiles.isEmpty()){
                        TextureAtlas vanilla = getVanillaAtlas();
                        if(vanilla != null){
                            // Pre-index all remaining enabled mods' override names once — O(N) instead of O(N^2) (#31)
                            ObjectSet<String> otherOverrides = collectOtherOverrides(mod, remainingEnabledMods);
                            ObjectMap<String, AtlasRegion> regionMap = Core.atlas.getRegionMap();
                            Seq<AtlasRegion> regions = Core.atlas.getRegions();
                            for(int i = 0; i < overrideFiles.size; i++){
                                String baseName = overrideFiles.get(i).nameWithoutExtension();
                                if(baseName.isEmpty()) continue;
                                String regionName = stripDots(baseName);

                                if(!otherOverrides.contains(regionName) && vanilla.has(regionName)){
                                    AtlasRegion curLive = regionMap.get(regionName);
                                    Texture grassTex = Core.atlas.has("grass1") ? Core.atlas.find("grass1").texture : null;
                                    // Never replace a FloorRenderer environment region with a region from vanillaAtlas's
                                    // separate Texture object — FloorRenderBatch discards any texture != grass1.texture (env-error!).
                                    if(curLive != null && grassTex != null && curLive.texture == grassTex){
                                        continue;
                                    }
                                    AtlasRegion vanillaReg = vanilla.find(regionName);
                                    regionMap.put(regionName, vanillaReg);
                                    if(vanillaReg.texture != null){
                                        Core.atlas.getTextures().add(vanillaReg.texture);
                                    }
                                    if(!regions.contains(vanillaReg, true)){
                                        regions.add(vanillaReg);
                                    }
                                    if(drawables != null){
                                        drawables.remove(regionName);
                                    }
                                    restoredOverrides.add(regionName);
                                    removed++;
                                }
                            }
                        }
                    }
                }
            }

            // Also remove orphaned startup regions prefixed with `mod.name + "-"` (without colliding with other enabled mods)
            String prefix = mod.name + "-";
            Seq<String> collidingPrefixes = new Seq<>();
            if(remainingEnabledMods != null){
                for(int i = 0; i < remainingEnabledMods.size; i++){
                    LoadedMod other = remainingEnabledMods.get(i);
                    if(other != null && other != mod && other.enabled() && other.name != null && other.name.startsWith(prefix)){
                        collidingPrefixes.add(other.name + "-");
                    }
                }
            }

            ObjectMap<String, AtlasRegion> regionMap = Core.atlas.getRegionMap();
            Seq<String> orphanKeys = new Seq<>();
            for(String key : regionMap.keys()){
                if(key.startsWith(prefix)){
                    boolean belongsToOther = false;
                    for(int i = 0; i < collidingPrefixes.size; i++){
                        if(key.startsWith(collidingPrefixes.get(i))){
                            belongsToOther = true;
                            break;
                        }
                    }
                    if(!belongsToOther){
                        orphanKeys.add(key);
                    }
                }
            }
            for(int i = 0; i < orphanKeys.size; i++){
                String key = orphanKeys.get(i);
                if(drawables != null){
                    drawables.remove(key);
                }
                AtlasRegion r = regionMap.remove(key);
                if(r != null){
                    Core.atlas.getRegions().remove(r, true);
                    removed++;
                }
            }
        }

        if(!restoredOverrides.isEmpty()){
            refreshVanillaVisuals(restoredOverrides);
        }
        // Reclaim unifiedEnvTexture VRAM completely when the last hot-loaded environment mod unloads
        if(mod != null && mod.name != null && activeEnvModOwners.remove(mod.name) && activeEnvModOwners.isEmpty()){
            restoreVanillaEnvTextureIfUnused();
        }
        if(removed > 0){
            refreshWorldAndHudVisuals();
        }

        return removed;
    }

    private void restoreVanillaEnvTextureIfUnused(){
        if(unifiedEnvTexture == null || vanillaEnvTexture == null || Core.atlas == null) return;
        Texture toDispose = unifiedEnvTexture;
        Texture restoreTex = vanillaEnvTexture;
        ObjectSet<String> movedNames = new ObjectSet<>();
        try{
            for(var e : vanillaEnvUvs.entries()){
                AtlasRegion r = e.key;
                float[] uv = e.value;
                if(r == null || uv == null) continue;
                r.texture = restoreTex;
                r.u = uv[0];
                r.u2 = uv[1];
                r.v = uv[2];
                r.v2 = uv[3];
                if(r.name != null) movedNames.add(r.name);
            }
            ObjectSet<Texture> textures = Core.atlas.getTextures();
            textures.remove(toDispose);
            textures.add(restoreTex);
            unifiedEnvTexture = null;
            RegistryRestorer.syncFloorRendererTexture(restoreTex, Core.atlas.has("env-error") ? Core.atlas.find("env-error") : null);
            if(!movedNames.isEmpty()){
                refreshVanillaVisuals(movedNames);
            }
            if(!Vars.headless && Core.app != null){
                Core.app.post(() -> {
                    try{ toDispose.dispose(); }catch(Throwable ignored){}
                });
            }else{
                try{ toDispose.dispose(); }catch(Throwable ignored){}
            }
            Log.info("[HotWire][Atlas] Restored immutable vanilla FloorRenderer texture (@x@) and reclaimed unified env VRAM.",
                restoreTex.width, restoreTex.height);
        }catch(Throwable t){
            Log.warn("[HotWire][Atlas] Failed restoring vanilla env texture: @", t.getMessage());
        }
    }

    private ObjectSet<String> collectOtherOverrides(LoadedMod excluding, Seq<LoadedMod> enabledMods){
        ObjectSet<String> out = new ObjectSet<>();
        if(enabledMods == null) return out;
        for(int i = 0; i < enabledMods.size; i++){
            LoadedMod other = enabledMods.get(i);
            if(other == null || other == excluding || !other.enabled() || other.root == null) continue;
            Fi ov = other.root.child("sprites-override");
            if(!ov.exists()) continue;
            Seq<Fi> files = ov.findAll(f -> f.extension().equalsIgnoreCase("png"));
            for(int j = 0; j < files.size; j++){
                String bn = files.get(j).nameWithoutExtension();
                if(!bn.isEmpty()) out.add(stripDots(bn));
            }
        }
        return out;
    }

    private static String stripDots(String baseName){
        int dot = baseName.indexOf('.');
        return dot >= 0 ? baseName.substring(0, dot) : baseName;
    }

    public void refreshWorldAndHudVisuals(){
        if(Vars.headless || Core.app == null) return;
        Core.app.post(() -> {
            try{
                boolean resynced = RegistryRestorer.resyncFloorRendererCache();
                if(Vars.state != null && Vars.state.isGame() && Vars.renderer != null && Vars.renderer.blocks != null){
                    if(!resynced){
                        Vars.renderer.blocks.floor.reload();
                    }
                    Vars.renderer.blocks.reload();
                }
                if(Vars.renderer != null){
                    Vars.renderer.loadFluidFrames();
                }
            }catch(Throwable ignored){
            }
            try{
                if(Vars.ui != null && Vars.ui.hudfrag != null && Vars.ui.hudfrag.blockfrag != null){
                    Vars.ui.hudfrag.blockfrag.rebuild();
                }
            }catch(Throwable ignored){
            }
        });
    }

    private void refreshVanillaVisuals(ObjectSet<String> touchedNames){
        if(Vars.headless || Core.atlas == null) return;

        // Re-load vanilla content whose sprite name matches an overridden/restored region
        if(Vars.content != null){
            Seq<Content>[] map = Vars.content.getContentMap();
            if(map != null){
                for(Seq<Content> seq : map){
                    if(seq == null) continue;
                    for(int i = 0; i < seq.size; i++){
                        Content c = seq.get(i);
                        if(c instanceof UnlockableContent u && u.isVanilla()){
                            if(touchedNames.contains(u.name) || touchedNames.contains(u.name + "-full")){
                                try{
                                    u.loadIcon();
                                    u.load();
                                }catch(Throwable ignored){
                                }
                            }
                        }
                    }
                }
            }
        }

        // Refresh MenuRenderer background if we are in the main menu
        if(Vars.state != null && Vars.state.isMenu() && Vars.ui != null && Vars.ui.menufrag != null){
            Core.app.post(() -> {
                if(Vars.state != null && Vars.state.isMenu() && Vars.ui != null && Vars.ui.menufrag != null){
                    ModsReflect.regenerateMenuRenderer(Vars.ui.menufrag);
                }
            });
        }
    }
}
