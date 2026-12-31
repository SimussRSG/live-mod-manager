package hotwire.core;

import arc.struct.*;
import mindustry.mod.Mods.*;

import java.util.*;

/**
 * Cross-mod conflict detector built on {@link ModRiskScanner}.
 * Identifies overlapping {@code sprites-override/*} PNGs and shared single-slot global hooks
 * (e.g. two enabled mods replacing {@code Time.deltaimpl}, {@code Vars.control.input},
 * {@code Vars.ui.schematics}, {@code maxSchematicSize}, or {@code Groups.*}).
 */
public final class ModConflictDetector{

    public static final class Conflict{
        public final String resource;
        public final String category; // "sprite-override" or "hook"
        public final Seq<String> modNames;

        public Conflict(String category, String resource, Seq<String> modNames){
            this.category = category;
            this.resource = resource;
            this.modNames = modNames;
        }

        @Override
        public String toString(){
            return "[" + category + "] " + resource + " -> " + modNames.toString(", ");
        }
    }

    private ModConflictDetector(){}

    public static Seq<Conflict> detect(Seq<LoadedMod> mods, boolean enabledOnly){
        Seq<Conflict> conflicts = new Seq<>();
        if(mods == null || mods.isEmpty()) return conflicts;

        Map<String, Seq<String>> spriteOwners = new TreeMap<>();
        Map<String, Seq<String>> hookOwners = new TreeMap<>();
        Map<String, Seq<String>> bundleKeyOwners = new TreeMap<>();

        for(int i = 0; i < mods.size; i++){
            LoadedMod m = mods.get(i);
            if(m == null || HotwireEngine.SELF_MOD_NAME.equals(m.name)) continue;
            if(enabledOnly && !m.enabled()) continue;

            ModRiskScanner.RiskReport rep = ModRiskScanner.scan(m);
            for(int j = 0; j < rep.spriteOverrides.size; j++){
                String sp = rep.spriteOverrides.get(j);
                spriteOwners.computeIfAbsent(sp, k -> new Seq<>()).add(m.name);
            }
            for(int j = 0; j < rep.singleSlotHooks.size; j++){
                String hk = rep.singleSlotHooks.get(j);
                hookOwners.computeIfAbsent(hk, k -> new Seq<>()).add(m.name);
            }
            // Check base bundle.properties keys for cross-mod key overrides (#63)
            if(m.root != null){
                try{
                    arc.files.Fi bDir = m.root.child("bundles");
                    arc.files.Fi b = bDir.exists() ? bDir.child("bundle.properties") : null;
                    if(b != null && b.exists()){
                        for(String line : b.readString("UTF-8").split("\\r?\\n")){
                            String t = line.trim();
                            if(t.isEmpty() || t.startsWith("#") || t.startsWith("!")) continue;
                            int eq = t.indexOf('=');
                            if(eq > 0){
                                String key = t.substring(0, eq).trim();
                                // Skip generic mod-prefixed keys that match only this mod
                                if(!key.startsWith(m.name + ".") && !key.startsWith("block." + m.name + "-")){
                                    Seq<String> owners = bundleKeyOwners.computeIfAbsent(key, k -> new Seq<>());
                                    if(!owners.contains(m.name, false)) owners.add(m.name);
                                }
                            }
                        }
                    }
                }catch(Throwable ignored){
                }
            }
        }

        for(var entry : hookOwners.entrySet()){
            if(entry.getValue().size >= 2){
                conflicts.add(new Conflict("hook", entry.getKey(), entry.getValue()));
            }
        }
        for(var entry : spriteOwners.entrySet()){
            if(entry.getValue().size >= 2){
                conflicts.add(new Conflict("sprite-override", entry.getKey(), entry.getValue()));
            }
        }
        for(var entry : bundleKeyOwners.entrySet()){
            if(entry.getValue().size >= 2){
                conflicts.add(new Conflict("bundle-key", entry.getKey(), entry.getValue()));
            }
        }
        return conflicts;
    }

    public static Seq<Conflict> conflictsForMod(Seq<Conflict> allConflicts, String modName){
        Seq<Conflict> out = new Seq<>();
        if(allConflicts == null || modName == null) return out;
        for(int i = 0; i < allConflicts.size; i++){
            Conflict c = allConflicts.get(i);
            if(c.modNames.contains(modName, false)){
                out.add(c);
            }
        }
        return out;
    }
}
