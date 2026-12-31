package hotwire.core;

import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ai.*;
import mindustry.content.*;
import mindustry.ctype.*;
import mindustry.game.*;
import mindustry.game.Teams.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.campaign.*;
import mindustry.world.blocks.distribution.Router.*;
import mindustry.world.blocks.logic.LogicBlock.*;
import mindustry.world.blocks.units.*;
import mindustry.world.modules.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Resynchronizes Mindustry's fixed-length content-indexed arrays ({@code new T[content.items().size]},
 * {@code liquids().size}, {@code blocks().size}, {@code units().size}) whenever HotWire adds or
 * removes modded content at runtime — preventing {@link ArrayIndexOutOfBoundsException} in
 * {@code ItemSeq.write} ({@code SectorInfo}), {@code Block.itemFilter}, {@code ItemModule},
 * {@code LiquidModule}, {@code Teams.TeamData}, and {@code BlockIndexer}.
 */
public final class ContentArrayResync{

    private static final Field fItemSeqValues;
    private static final Field fSectorCoreDeltas;
    private static final Field fSectorProductionDeltas;
    private static final Field fItemModuleItems;
    private static final Field fItemModuleTotal;
    private static final Field fItemModuleTakeRotation;
    private static final Field fItemModuleFlow;
    private static final Field fItemModuleCacheFlow;
    private static final Field fItemModuleCacheSums;
    private static final Field fItemModuleDisplayFlow;
    private static final Field fLiquidModuleLiquids;
    private static final Field fLiquidModuleCurrent;
    private static final Field fLiquidModuleFlow;
    private static final Field fLiquidModuleCacheFlow;
    private static final Field fLiquidModuleCacheSums;
    private static final Field fLiquidModuleDisplayFlow;
    private static final Field fIndexerOres;
    private static final Field fIndexerWallOres;
    private static final Field fIndexerBlocksPresent;
    private static final Field fTeamTypeCounts;
    private static final Field fAcceleratorCapacities;
    private static final Field fRouterCycles;

    static{
        fItemSeqValues = optField(ItemSeq.class, "values");
        fSectorCoreDeltas = optField(SectorInfo.class, "coreDeltas");
        fSectorProductionDeltas = optField(SectorInfo.class, "productionDeltas");
        fItemModuleItems = optField(ItemModule.class, "items");
        fItemModuleTotal = optField(ItemModule.class, "total");
        fItemModuleTakeRotation = optField(ItemModule.class, "takeRotation");
        fItemModuleFlow = optField(ItemModule.class, "flow");
        fItemModuleCacheFlow = optField(ItemModule.class, "cacheFlow");
        fItemModuleCacheSums = optField(ItemModule.class, "cacheSums");
        fItemModuleDisplayFlow = optField(ItemModule.class, "displayFlow");
        fLiquidModuleLiquids = optField(LiquidModule.class, "liquids");
        fLiquidModuleCurrent = optField(LiquidModule.class, "current");
        fLiquidModuleFlow = optField(LiquidModule.class, "flow");
        fLiquidModuleCacheFlow = optField(LiquidModule.class, "cacheFlow");
        fLiquidModuleCacheSums = optField(LiquidModule.class, "cacheSums");
        fLiquidModuleDisplayFlow = optField(LiquidModule.class, "displayFlow");
        fIndexerOres = optField(BlockIndexer.class, "ores");
        fIndexerWallOres = optField(BlockIndexer.class, "wallOres");
        fIndexerBlocksPresent = optField(BlockIndexer.class, "blocksPresent");
        fTeamTypeCounts = optField(TeamData.class, "typeCounts");
        fAcceleratorCapacities = optField(Accelerator.class, "capacities");
        fRouterCycles = optField(RouterBuild.class, "cycles");
    }

    private ContentArrayResync(){}

    private static Field optField(Class<?> cls, String name){
        try{
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }catch(Throwable ignored){
            return null;
        }
    }

    /**
     * Resizes all known content-length arrays across Planets/Sectors, Blocks, active Buildings,
     * Teams, and BlockIndexer to match the current {@code Vars.content} sizes.
     */
    public static void resyncAll(){
        if(Vars.content == null) return;
        int itemCount = Vars.content.items().size;
        int liquidCount = Vars.content.liquids().size;
        int blockCount = Vars.content.blocks().size;
        int unitCount = Vars.content.units().size;

        resyncPlanetsAndSectors(itemCount);
        resyncBlocks(itemCount, liquidCount);
        resyncActiveWorld(itemCount, liquidCount, blockCount, unitCount);
    }

    public static ItemSeq resizeItemSeq(ItemSeq oldSeq, int targetItemCount){
        if(oldSeq == null) return new ItemSeq();
        if(fItemSeqValues == null) return oldSeq;
        try{
            int[] oldVals = (int[])fItemSeqValues.get(oldSeq);
            if(oldVals != null && oldVals.length == targetItemCount){
                return oldSeq;
            }
            ItemSeq fresh = new ItemSeq();
            int[] newVals = (int[])fItemSeqValues.get(fresh);
            if(oldVals != null && newVals != null){
                int len = Math.min(oldVals.length, newVals.length);
                int total = 0;
                for(int i = 0; i < len; i++){
                    int v = oldVals[i];
                    if(v > 0){
                        newVals[i] = v;
                        total += v;
                    }
                }
                fresh.total = total;
            }
            return fresh;
        }catch(Throwable t){
            Log.err("[HotWire] Failed resizing ItemSeq", t);
            return new ItemSeq();
        }
    }

    private static void resyncPlanetsAndSectors(int itemCount){
        Seq<Planet> planets = Vars.content.planets();
        if(planets == null) return;

        ObjectSet<Item> validItems = new ObjectSet<>();
        Seq<Item> allItems = Vars.content.items();
        for(int i = 0; i < allItems.size; i++) validItems.add(allItems.get(i));

        for(int p = 0; p < planets.size; p++){
            Planet planet = planets.get(p);
            if(planet == null || planet.sectors == null) continue;
            for(int s = 0; s < planet.sectors.size; s++){
                Sector sector = planet.sectors.get(s);
                if(sector == null || sector.info == null) continue;
                resyncSectorInfo(sector.info, itemCount, validItems);
            }
        }
        if(Vars.state != null && Vars.state.rules != null && Vars.state.rules.sector != null && Vars.state.rules.sector.info != null){
            resyncSectorInfo(Vars.state.rules.sector.info, itemCount, validItems);
        }
    }

    public static void resyncSectorInfo(SectorInfo info, int itemCount, ObjectSet<Item> validItems){
        if(info == null) return;
        info.items = resizeItemSeq(info.items, itemCount);
        info.lastImported = resizeItemSeq(info.lastImported, itemCount);
        info.importRateCache = null;

        try{
            if(fSectorCoreDeltas != null) fSectorCoreDeltas.set(info, null);
            if(fSectorProductionDeltas != null) fSectorProductionDeltas.set(info, null);
        }catch(Throwable ignored){
        }

        if(validItems != null){
            pruneItemMap(info.production, validItems);
            pruneItemMap(info.rawProduction, validItems);
            pruneItemMap(info.export, validItems);
            pruneItemMap(info.imports, validItems);
            if(info.importCooldownTimers != null){
                Seq<Item> stale = new Seq<>();
                for(var entry : info.importCooldownTimers.entries()){
                    if(entry.key == null || !validItems.contains(entry.key)) stale.add(entry.key);
                }
                for(int i = 0; i < stale.size; i++) info.importCooldownTimers.remove(stale.get(i), 0f);
            }
            if(info.resources != null){
                info.resources.removeAll(ContentArrayResync::isRemovedOrUnregistered);
            }
            if(isRemovedOrUnregistered(info.bestCoreType)){
                info.bestCoreType = Blocks.coreShard;
            }
            if(info.contentIcon != null && isRemovedOrUnregistered(info.contentIcon)){
                info.contentIcon = null;
            }
        }
    }

    private static boolean isRemovedOrUnregistered(Content c){
        if(c == null || c.removed) return true;
        if(c instanceof MappableContent mc && Vars.content != null){
            return Vars.content.getByName(mc.getContentType(), mc.name) != mc;
        }
        return false;
    }

    private static <V> void pruneItemMap(ObjectMap<Item, V> map, ObjectSet<Item> validItems){
        if(map == null || map.isEmpty()) return;
        Seq<Item> stale = new Seq<>();
        for(Item k : map.keys()){
            if(k == null || !validItems.contains(k)) stale.add(k);
        }
        for(int i = 0; i < stale.size; i++) map.remove(stale.get(i));
    }

    private static void resyncBlocks(int itemCount, int liquidCount){
        Seq<Block> blocks = Vars.content.blocks();
        if(blocks == null) return;

        for(int i = 0; i < blocks.size; i++){
            Block b = blocks.get(i);
            if(b == null) continue;
            if(b.itemFilter != null && b.itemFilter.length != itemCount){
                b.itemFilter = Arrays.copyOf(b.itemFilter, itemCount);
            }
            if(b.liquidFilter != null && b.liquidFilter.length != liquidCount){
                b.liquidFilter = Arrays.copyOf(b.liquidFilter, liquidCount);
            }
            if(b instanceof UnitFactory uf && uf.capacities != null && uf.capacities.length != itemCount){
                uf.capacities = Arrays.copyOf(uf.capacities, itemCount);
            }else if(b instanceof Reconstructor rc && rc.capacities != null && rc.capacities.length != itemCount){
                rc.capacities = Arrays.copyOf(rc.capacities, itemCount);
            }else if(b instanceof UnitAssembler ua && ua.capacities != null && ua.capacities.length != itemCount){
                ua.capacities = Arrays.copyOf(ua.capacities, itemCount);
            }else if(b instanceof Accelerator && fAcceleratorCapacities != null){
                try{
                    int[] cap = (int[])fAcceleratorCapacities.get(b);
                    if(cap != null && cap.length != itemCount){
                        fAcceleratorCapacities.set(b, Arrays.copyOf(cap, itemCount));
                    }
                }catch(Throwable ignored){
                }
            }
        }
    }

    public static void resyncItemModule(ItemModule mod, int itemCount){
        if(mod == null || fItemModuleItems == null) return;
        try{
            int[] arr = (int[])fItemModuleItems.get(mod);
            if(arr != null && arr.length != itemCount){
                int[] resized = Arrays.copyOf(arr, itemCount);
                fItemModuleItems.set(mod, resized);
                int total = 0;
                for(int i = 0; i < resized.length; i++){
                    if(resized[i] > 0) total += resized[i];
                }
                if(fItemModuleTotal != null) fItemModuleTotal.setInt(mod, total);
                if(fItemModuleFlow != null) fItemModuleFlow.set(mod, null);
            }
            // Always clamp takeRotation so ItemModule.take() can never compute index >= items.length
            if(fItemModuleTakeRotation != null){
                int rot = fItemModuleTakeRotation.getInt(mod);
                if(itemCount <= 0 || rot < 0 || rot >= itemCount){
                    fItemModuleTakeRotation.setInt(mod, 0);
                }
            }
        }catch(Throwable ignored){
        }
    }

    public static void resyncLiquidModule(LiquidModule mod, int liquidCount){
        if(mod == null || fLiquidModuleLiquids == null) return;
        try{
            float[] arr = (float[])fLiquidModuleLiquids.get(mod);
            if(arr != null && arr.length != liquidCount){
                fLiquidModuleLiquids.set(mod, Arrays.copyOf(arr, liquidCount));
                if(fLiquidModuleFlow != null) fLiquidModuleFlow.set(mod, null);
            }
            if(fLiquidModuleCurrent != null){
                Liquid cur = (Liquid)fLiquidModuleCurrent.get(mod);
                if(cur == null || cur.id < 0 || cur.id >= liquidCount || isRemovedOrUnregistered(cur)){
                    Liquid fallback = (Vars.content != null && liquidCount > 0) ? Vars.content.liquid(0) : Liquids.water;
                    fLiquidModuleCurrent.set(mod, fallback);
                }
            }
        }catch(Throwable ignored){
        }
    }

    private static void resetStaticModuleFlowCaches(){
        try{
            if(fItemModuleCacheFlow != null) fItemModuleCacheFlow.set(null, null);
            if(fItemModuleCacheSums != null) fItemModuleCacheSums.set(null, null);
            if(fItemModuleDisplayFlow != null) fItemModuleDisplayFlow.set(null, null);
            if(fLiquidModuleCacheFlow != null) fLiquidModuleCacheFlow.set(null, null);
            if(fLiquidModuleCacheSums != null) fLiquidModuleCacheSums.set(null, null);
            if(fLiquidModuleDisplayFlow != null) fLiquidModuleDisplayFlow.set(null, null);
        }catch(Throwable ignored){
        }
    }

    private static void resyncBuilding(Building build, int itemCount, int liquidCount, int unitCount){
        if(build == null) return;
        if(build.items != null){
            resyncItemModule(build.items, itemCount);
        }
        if(build.liquids != null){
            resyncLiquidModule(build.liquids, liquidCount);
        }
        if(build instanceof RouterBuild && fRouterCycles != null){
            try{
                byte[] cyc = (byte[])fRouterCycles.get(build);
                if(cyc != null && cyc.length != itemCount){
                    fRouterCycles.set(build, Arrays.copyOf(cyc, itemCount));
                }
            }catch(Throwable ignored){
            }
        }
        if(build instanceof LogicBuild lb && lb.executor != null && lb.executor.binds != null && lb.executor.binds.length != unitCount){
            lb.executor.binds = Arrays.copyOf(lb.executor.binds, unitCount);
        }
    }

    @SuppressWarnings("unchecked")
    private static void resyncActiveWorld(int itemCount, int liquidCount, int blockCount, int unitCount){
        // 0. Static ItemModule/LiquidModule flow caches + ItemModule.empty singleton
        resetStaticModuleFlowCaches();
        resyncItemModule(ItemModule.empty, itemCount);

        // 1. Active buildings' ItemModule, LiquidModule, RouterBuild, LogicBuild arrays
        Set<Building> seenBuildings = Collections.newSetFromMap(new IdentityHashMap<>());
        if(Groups.build != null){
            Groups.build.each(build -> {
                if(build != null && seenBuildings.add(build)){
                    resyncBuilding(build, itemCount, liquidCount, unitCount);
                }
            });
        }
        if(Vars.world != null && Vars.world.tiles != null){
            for(Tile tile : Vars.world.tiles){
                if(tile != null && tile.build != null && seenBuildings.add(tile.build)){
                    resyncBuilding(tile.build, itemCount, liquidCount, unitCount);
                }
            }
        }

        // 1b. Units carrying removed mod items
        if(Groups.unit != null){
            Groups.unit.each(unit -> {
                if(unit == null || unit.stack == null || unit.stack.item == null) return;
                Item carried = unit.stack.item;
                if(carried.id < 0 || carried.id >= itemCount || isRemovedOrUnregistered(carried)){
                    unit.clearItem();
                }
            });
        }

        // 2. Active Teams unit-type arrays
        if(Vars.state != null && Vars.state.teams != null && Vars.state.teams.present != null){
            for(int i = 0; i < Vars.state.teams.present.size; i++){
                TeamData data = Vars.state.teams.present.get(i);
                if(data == null) continue;
                if(data.unitsByType != null && data.unitsByType.length != unitCount){
                    data.unitsByType = Arrays.copyOf(data.unitsByType, unitCount);
                }
                if(fTeamTypeCounts != null){
                    try{
                        int[] tc = (int[])fTeamTypeCounts.get(data);
                        if(tc != null && tc.length != unitCount){
                            fTeamTypeCounts.set(data, Arrays.copyOf(tc, unitCount));
                        }
                    }catch(Throwable ignored){
                    }
                }
            }
        }

        // 3. BlockIndexer arrays
        if(Vars.indexer != null){
            try{
                if(fIndexerOres != null){
                    IntSeq[][][] ores = (IntSeq[][][])fIndexerOres.get(Vars.indexer);
                    if(ores != null && ores.length != itemCount){
                        fIndexerOres.set(Vars.indexer, Arrays.copyOf(ores, itemCount));
                    }
                }
                if(fIndexerWallOres != null){
                    IntSeq[][][] wallOres = (IntSeq[][][])fIndexerWallOres.get(Vars.indexer);
                    if(wallOres != null && wallOres.length != itemCount){
                        fIndexerWallOres.set(Vars.indexer, Arrays.copyOf(wallOres, itemCount));
                    }
                }
                if(fIndexerBlocksPresent != null){
                    boolean[] present = (boolean[])fIndexerBlocksPresent.get(Vars.indexer);
                    if(present != null && present.length != blockCount){
                        fIndexerBlocksPresent.set(Vars.indexer, Arrays.copyOf(present, blockCount));
                    }
                }
            }catch(Throwable ignored){
            }
        }
    }
}
