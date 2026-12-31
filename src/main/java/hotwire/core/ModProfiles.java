package hotwire.core;

import arc.*;
import arc.struct.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.mod.Mods.*;

/**
 * Persisted mod enable/disable profiles (presets) stored in {@code Core.settings}.
 * Built-in presets: {@code Vanilla} (only HotWire), {@code MP-Safe} (client-safe hidden mods only),
 * and {@code All Enabled}. Custom user profiles persist across restarts.
 */
public final class ModProfiles{

    public static final String SETTINGS_KEY = "hotwire-profiles-json";
    public static final String PRESET_VANILLA = "Vanilla";
    public static final String PRESET_MP_SAFE = "MP-Safe";
    public static final String PRESET_ALL = "All";

    public static final class Profile{
        public final String name;
        public final boolean builtin;
        public final ObjectSet<String> enabledMods;

        public Profile(String name, boolean builtin, ObjectSet<String> enabledMods){
            this.name = name;
            this.builtin = builtin;
            this.enabledMods = enabledMods != null ? enabledMods : new ObjectSet<>();
        }
    }

    private ModProfiles(){}

    public static Seq<Profile> loadCustomProfiles(){
        Seq<Profile> list = new Seq<>();
        if(Core.settings == null) return list;
        String raw = Core.settings.getString(SETTINGS_KEY, "");
        if(raw == null || raw.isEmpty()) return list;
        try{
            Jval root = Jval.read(raw);
            if(!root.isArray()) return list;
            for(Jval item : root.asArray()){
                String name = item.getString("name", "").trim();
                if(name.isEmpty()) continue;
                ObjectSet<String> mods = new ObjectSet<>();
                Jval arr = item.get("mods");
                if(arr != null && arr.isArray()){
                    for(Jval m : arr.asArray()){
                        String mn = m.asString();
                        if(mn != null && !mn.isEmpty()) mods.add(mn);
                    }
                }
                list.add(new Profile(name, false, mods));
            }
        }catch(Throwable ignored){
        }
        return list;
    }

    public static void saveCustomProfiles(Seq<Profile> profiles){
        if(Core.settings == null) return;
        Jval arr = Jval.newArray();
        if(profiles != null){
            for(int i = 0; i < profiles.size; i++){
                Profile p = profiles.get(i);
                if(p == null || p.builtin) continue;
                Jval obj = Jval.newObject();
                obj.put("name", p.name);
                Jval mods = Jval.newArray();
                for(String mn : p.enabledMods){
                    mods.add(mn);
                }
                obj.put("mods", mods);
                arr.add(obj);
            }
        }
        Core.settings.put(SETTINGS_KEY, arr.toString());
    }

    public static Profile saveCurrentProfile(String rawName, Seq<LoadedMod> installedMods){
        String name = rawName == null ? "" : rawName.trim();
        if(name.isEmpty()) return null;
        ObjectSet<String> enabled = new ObjectSet<>();
        if(installedMods != null){
            for(int i = 0; i < installedMods.size; i++){
                LoadedMod m = installedMods.get(i);
                if(m != null && m.enabled() && !HotwireEngine.SELF_MOD_NAME.equals(m.name)){
                    enabled.add(m.name);
                }
            }
        }
        Seq<Profile> list = loadCustomProfiles();
        list.removeAll(p -> p.name.equalsIgnoreCase(name));
        Profile created = new Profile(name, false, enabled);
        list.add(created);
        saveCustomProfiles(list);
        return created;
    }

    public static boolean deleteCustomProfile(String name){
        if(name == null || name.isEmpty()) return false;
        Seq<Profile> list = loadCustomProfiles();
        int before = list.size;
        list.removeAll(p -> p.name.equalsIgnoreCase(name));
        boolean removed = list.size < before;
        if(removed) saveCustomProfiles(list);
        return removed;
    }

    public static ObjectSet<String> resolveTargetEnabled(Profile profile, HotwireEngine engine, Seq<LoadedMod> installedMods){
        ObjectSet<String> target = new ObjectSet<>();
        if(profile == null || installedMods == null) return target;
        if(profile.builtin){
            switch(profile.name){
                case PRESET_VANILLA -> {
                    // Empty target disables everything except HotWire itself
                }
                case PRESET_MP_SAFE -> {
                    for(int i = 0; i < installedMods.size; i++){
                        LoadedMod m = installedMods.get(i);
                        if(m != null && !HotwireEngine.SELF_MOD_NAME.equals(m.name) && engine.isClientOnlySafe(m)){
                            target.add(m.name);
                        }
                    }
                }
                case PRESET_ALL -> {
                    for(int i = 0; i < installedMods.size; i++){
                        LoadedMod m = installedMods.get(i);
                        if(m != null && !HotwireEngine.SELF_MOD_NAME.equals(m.name)){
                            target.add(m.name);
                        }
                    }
                }
            }
        }else{
            for(String mn : profile.enabledMods){
                target.add(mn);
            }
        }
        return target;
    }

    public static Seq<HotOperationResult> applyProfile(HotwireEngine engine, Profile profile){
        Seq<LoadedMod> all = Vars.mods != null ? Vars.mods.getMods().copy() : new Seq<>();
        ObjectSet<String> desired = resolveTargetEnabled(profile, engine, all);
        Seq<HotOperationResult> results = new Seq<>();
        Seq<String> toEnable = new Seq<>();
        // Execute directly without calling engine.clearPendingQueue() so user's Batch Queue stays intact
        for(int i = 0; i < all.size; i++){
            LoadedMod m = all.get(i);
            if(m == null || HotwireEngine.SELF_MOD_NAME.equals(m.name)) continue;
            boolean shouldEnable = desired.contains(m.name);
            if(m.enabled() && !shouldEnable){
                results.add(engine.hotDisable(m.name));
            }else if(!m.enabled() && shouldEnable){
                toEnable.add(m.name);
            }
        }
        if(toEnable.size >= 2){
            results.addAll(engine.hotEnableBatch(toEnable));
        }else if(toEnable.size == 1){
            results.add(engine.hotEnable(toEnable.first()));
        }
        return results;
    }

    public static Seq<Profile> allProfiles(){
        Seq<Profile> list = new Seq<>();
        list.add(new Profile(PRESET_VANILLA, true, null));
        list.add(new Profile(PRESET_MP_SAFE, true, null));
        list.add(new Profile(PRESET_ALL, true, null));
        list.addAll(loadCustomProfiles());
        return list;
    }
}
