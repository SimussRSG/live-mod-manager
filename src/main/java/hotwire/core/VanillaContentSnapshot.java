package hotwire.core;

import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.ctype.*;
import mindustry.type.*;
import mindustry.world.*;

import java.util.*;

/**
 * Captures a compact baseline snapshot of vanilla {@link Block}, {@link UnitType}, and {@link Item}
 * primitive stats before hot-loaded content mods mutate them directly.
 * Restores mutated vanilla fields when content mods are unloaded cleanly.
 */
public final class VanillaContentSnapshot{

    private static final class BlockSnap{
        final int health;
        final float buildCostMultiplier;
        final int size;
        final boolean solid;
        final boolean destructible;
        final boolean update;
        final boolean targetable;
        final Object buildVisibility;

        BlockSnap(Block b){
            this.health = b.health;
            this.buildCostMultiplier = b.buildCostMultiplier;
            this.size = b.size;
            this.solid = b.solid;
            this.destructible = b.destructible;
            this.update = b.update;
            this.targetable = b.targetable;
            this.buildVisibility = b.buildVisibility;
        }

        int restore(Block b){
            int changed = 0;
            if(b.health != health){ b.health = health; changed++; }
            if(b.buildCostMultiplier != buildCostMultiplier){ b.buildCostMultiplier = buildCostMultiplier; changed++; }
            if(b.size != size){ b.size = size; changed++; }
            if(b.solid != solid){ b.solid = solid; changed++; }
            if(b.destructible != destructible){ b.destructible = destructible; changed++; }
            if(b.update != update){ b.update = update; changed++; }
            if(b.targetable != targetable){ b.targetable = targetable; changed++; }
            if(buildVisibility != null && b.buildVisibility != buildVisibility){
                try{
                    b.buildVisibility = (mindustry.world.meta.BuildVisibility)buildVisibility;
                    changed++;
                }catch(Throwable ignored){}
            }
            return changed;
        }
    }

    private static final class UnitSnap{
        final float health;
        final float speed;
        final float armor;
        final float hitSize;
        final float range;

        UnitSnap(UnitType u){
            this.health = u.health;
            this.speed = u.speed;
            this.armor = u.armor;
            this.hitSize = u.hitSize;
            this.range = u.range;
        }

        int restore(UnitType u){
            int changed = 0;
            if(u.health != health){ u.health = health; changed++; }
            if(u.speed != speed){ u.speed = speed; changed++; }
            if(u.armor != armor){ u.armor = armor; changed++; }
            if(u.hitSize != hitSize){ u.hitSize = hitSize; changed++; }
            if(u.range != range){ u.range = range; changed++; }
            return changed;
        }
    }

    private static final class ItemSnap{
        final int hardness;
        final float cost;
        final float flammability;
        final float explosiveness;
        final float radioactivity;
        final float charge;

        ItemSnap(Item it){
            this.hardness = it.hardness;
            this.cost = it.cost;
            this.flammability = it.flammability;
            this.explosiveness = it.explosiveness;
            this.radioactivity = it.radioactivity;
            this.charge = it.charge;
        }

        int restore(Item it){
            int changed = 0;
            if(it.hardness != hardness){ it.hardness = hardness; changed++; }
            if(it.cost != cost){ it.cost = cost; changed++; }
            if(it.flammability != flammability){ it.flammability = flammability; changed++; }
            if(it.explosiveness != explosiveness){ it.explosiveness = explosiveness; changed++; }
            if(it.radioactivity != radioactivity){ it.radioactivity = radioactivity; changed++; }
            if(it.charge != charge){ it.charge = charge; changed++; }
            return changed;
        }
    }

    private final Map<Block, BlockSnap> blockSnaps = new IdentityHashMap<>();
    private final Map<UnitType, UnitSnap> unitSnaps = new IdentityHashMap<>();
    private final Map<Item, ItemSnap> itemSnaps = new IdentityHashMap<>();
    private boolean captured;

    public boolean isCaptured(){
        return captured;
    }

    public int capturedCount(){
        return blockSnaps.size() + unitSnaps.size() + itemSnaps.size();
    }

    public void captureBaseline(){
        if(captured || Vars.content == null) return;
        captured = true;
        Seq<Block> blocks = Vars.content.blocks();
        if(blocks != null){
            for(int i = 0; i < blocks.size; i++){
                Block b = blocks.get(i);
                if(b != null && b.isVanilla()){
                    blockSnaps.put(b, new BlockSnap(b));
                }
            }
        }
        Seq<UnitType> units = Vars.content.units();
        if(units != null){
            for(int i = 0; i < units.size; i++){
                UnitType u = units.get(i);
                if(u != null && u.isVanilla()){
                    unitSnaps.put(u, new UnitSnap(u));
                }
            }
        }
        Seq<Item> items = Vars.content.items();
        if(items != null){
            for(int i = 0; i < items.size; i++){
                Item it = items.get(i);
                if(it != null && it.isVanilla()){
                    itemSnaps.put(it, new ItemSnap(it));
                }
            }
        }
    }

    /**
     * Restores all captured vanilla {@link Block}, {@link UnitType}, and {@link Item}
     * fields that drifted from baseline. Returns the number of individual field mutations restored.
     */
    public int restoreMutations(){
        if(!captured) return 0;
        int restored = 0;
        for(var e : blockSnaps.entrySet()){
            restored += e.getValue().restore(e.getKey());
        }
        for(var e : unitSnaps.entrySet()){
            restored += e.getValue().restore(e.getKey());
        }
        for(var e : itemSnaps.entrySet()){
            restored += e.getValue().restore(e.getKey());
        }
        if(restored > 0){
            Log.info("[HotWire] Restored @ mutated vanilla content field(s) to baseline.", restored);
        }
        return restored;
    }
}
