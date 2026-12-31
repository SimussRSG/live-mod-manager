package hotwire.core;

import arc.*;
import arc.files.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import mindustry.mod.Mods.*;

import java.io.*;
import java.util.*;

/**
 * Dynamically loads a mod's {@code bundles/bundle*.properties} into {@code Core.bundle}
 * following Mindustry's locale parent chain, snapshots bundle properties around content
 * parsing ({@code ContentParser.readBundle}), and restores/removes every key cleanly on unload.
 */
public final class BundleHotPatcher{

    public static final class BundleSnapshot{
        final Map<I18NBundle, Map<String, String>> propsByBundle = new IdentityHashMap<>();
    }

    public BundleSnapshot captureBundleSnapshot(){
        BundleSnapshot snap = new BundleSnapshot();
        I18NBundle bundle = Core.bundle;
        while(bundle != null){
            ObjectMap<String, String> props = bundle.getProperties();
            if(props != null){
                Map<String, String> copy = new HashMap<>(props.size * 2);
                for(var entry : props.entries()){
                    copy.put(entry.key, entry.value);
                }
                snap.propsByBundle.put(bundle, copy);
            }
            bundle = bundle.getParent();
        }
        return snap;
    }

    public int commitBundleSnapshotDiff(BundleSnapshot before, RegistrationJournal.ModRecord record){
        if(before == null || record == null || Core.bundle == null){
            return 0;
        }
        int added = 0;
        I18NBundle bundle = Core.bundle;
        while(bundle != null){
            ObjectMap<String, String> props = bundle.getProperties();
            if(props != null){
                Map<String, String> prevMap = before.propsByBundle.get(bundle);
                for(var entry : props.entries()){
                    String key = entry.key;
                    String curVal = entry.value;
                    if(prevMap == null || !prevMap.containsKey(key)){
                        record.bundles.add(new RegistrationJournal.BundleEntry(bundle, key, null));
                        added++;
                    }else{
                        String prevVal = prevMap.get(key);
                        if(!Objects.equals(prevVal, curVal)){
                            record.bundles.add(new RegistrationJournal.BundleEntry(bundle, key, prevVal));
                            added++;
                        }
                    }
                }
            }
            bundle = bundle.getParent();
        }
        return added;
    }

    public int loadModBundles(LoadedMod mod, RegistrationJournal.ModRecord record, Seq<String> warnings){
        if(Core.bundle == null || mod == null || mod.root == null){
            return 0;
        }
        Fi folder = mod.root.child("bundles");
        if(!folder.exists() || !folder.isDirectory()){
            return 0;
        }

        ObjectMap<String, Seq<Fi>> byLocale = new ObjectMap<>();
        for(Fi file : folder.list()){
            if(file.name().startsWith("bundle") && file.extension().equals("properties")){
                byLocale.get(file.nameWithoutExtension(), Seq::new).add(file);
            }
        }
        if(byLocale.isEmpty()) return 0;

        int keysAdded = 0;
        I18NBundle bundle = Core.bundle;
        while(bundle != null){
            String localeStr = bundle.getLocale() == null ? "" : bundle.getLocale().toString();
            String localeKey = "bundle" + (localeStr.isEmpty() ? "" : "_" + localeStr);
            Seq<Fi> files = byLocale.get(localeKey);
            if(files != null){
                ObjectMap<String, String> targetProps = bundle.getProperties();
                for(int i = 0; i < files.size; i++){
                    Fi file = files.get(i);
                    try(Reader reader = file.reader("UTF-8")){
                        ObjectMap<String, String> parsed = new ObjectMap<>();
                        PropertiesUtils.load(parsed, reader);
                        for(var entry : parsed.entries()){
                            String prev = targetProps.get(entry.key);
                            targetProps.put(entry.key, entry.value);
                            record.bundles.add(new RegistrationJournal.BundleEntry(bundle, entry.key, prev));
                            keysAdded++;
                        }
                    }catch(Throwable t){
                        warnings.add("Bundle load error (" + file.name() + "): " + t.getMessage());
                    }
                }
            }
            bundle = bundle.getParent();
        }
        return keysAdded;
    }

    public int unloadModBundles(RegistrationJournal.ModRecord record){
        if(record == null || record.bundles.isEmpty()){
            return 0;
        }

        int restored = 0;
        for(int i = record.bundles.size - 1; i >= 0; i--){
            RegistrationJournal.BundleEntry entry = record.bundles.get(i);
            ObjectMap<String, String> props = entry.bundle.getProperties();
            if(props != null){
                if(entry.previousValue != null){
                    props.put(entry.key, entry.previousValue);
                }else{
                    props.remove(entry.key);
                }
                restored++;
            }
        }
        record.bundles.clear();
        return restored;
    }
}
