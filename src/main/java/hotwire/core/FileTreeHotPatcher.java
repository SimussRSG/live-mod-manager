package hotwire.core;

import arc.*;
import arc.audio.*;
import arc.files.*;
import arc.struct.*;
import mindustry.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;

import java.util.zip.*;

/**
 * Mirrors {@code Mods.buildFiles()} for a single hot-loaded mod: registers its non-special
 * folders (shaders, sounds, music, maps, schematics, textures) in {@code Vars.tree} and
 * cleanly detaches them (plus disposes cached audio) on hot-unload.
 */
public final class FileTreeHotPatcher{

    private final Mods mods;

    public FileTreeHotPatcher(Mods mods){
        this.mods = mods;
    }

    public int loadModFiles(LoadedMod mod, RegistrationJournal.ModRecord record){
        if(Vars.tree == null || mod == null || mod.root == null){
            return 0;
        }

        ObjectMap<String, Fi> filesMap = ModsReflect.getFileTreeFiles(Vars.tree);
        ObjectSet<String> specialFolders = ModsReflect.getSpecialFolders(mods);

        String rootPrefix = mod.root.path().replace('\\', '/');
        if(!rootPrefix.isEmpty() && !rootPrefix.endsWith("/")) rootPrefix += "/";
        String finalRootPrefix = rootPrefix;

        int[] count = {0};
        for(Fi child : mod.root.list()){
            if(child.isDirectory() && !specialFolders.contains(child.name())){
                child.walk(f -> {
                    String fullPath = f.path().replace('\\', '/');
                    String relPath = (!finalRootPrefix.isEmpty() && fullPath.startsWith(finalRootPrefix))
                        ? fullPath.substring(finalRootPrefix.length())
                        : fullPath;
                    String normalized = relPath;
                    if(normalized.startsWith("/")) normalized = normalized.substring(1);

                    Fi prev = filesMap.get(normalized);
                    Vars.tree.addFile(normalized, f);
                    record.treeFiles.add(new RegistrationJournal.TreeFileEntry(normalized, f, prev));
                    count[0]++;
                });
            }
        }
        return count[0];
    }

    public int unloadModFiles(RegistrationJournal.ModRecord record){
        return unloadModFiles(null, record);
    }

    public int unloadModFiles(LoadedMod mod, RegistrationJournal.ModRecord record){
        if(Vars.tree == null){
            return 0;
        }

        ObjectMap<String, Fi> filesMap = ModsReflect.getFileTreeFiles(Vars.tree);
        ObjectMap<String, Sound> loadedSounds = ModsReflect.getLoadedSounds(Vars.tree);
        ObjectMap<String, Music> loadedMusic = ModsReflect.getLoadedMusic(Vars.tree);

        int removed = 0;
        if(record != null && !record.treeFiles.isEmpty()){
            for(int i = record.treeFiles.size - 1; i >= 0; i--){
                RegistrationJournal.TreeFileEntry entry = record.treeFiles.get(i);
                // Only restore/remove when this mod's file is still the active mapping (avoid clobbering newer mods)
                if(filesMap.get(entry.path) == entry.addedFile){
                    if(entry.previousFile != null){
                        filesMap.put(entry.path, entry.previousFile);
                    }else{
                        filesMap.remove(entry.path);
                    }
                }
                unloadAudioEntry(entry.path, loadedSounds, loadedMusic);
                removed++;
            }
            record.treeFiles.clear();
        }else if(mod != null && mod.root != null){
            // Startup-loaded mod fallback: sweep entries belonging to mod.root before closeZipHandle() runs
            ZipFile modZip = ModsReflect.getZipFiFile(mod.root);
            String modDirPrefix = null;
            if(modZip == null && mod.file != null && mod.file.isDirectory()){
                String p = mod.root.path().replace('\\', '/');
                modDirPrefix = p.endsWith("/") ? p : p + "/";
            }

            if(modZip != null || modDirPrefix != null){
                Seq<String> toRemove = new Seq<>();
                for(var entry : filesMap.entries()){
                    Fi fi = entry.value;
                    if(fi == null) continue;
                    boolean belongs = false;
                    if(modZip != null){
                        belongs = ModsReflect.getZipFiFile(fi) == modZip;
                    }else{
                        String fp = fi.path().replace('\\', '/');
                        belongs = fp.startsWith(modDirPrefix);
                    }
                    if(belongs){
                        toRemove.add(entry.key);
                    }
                }
                for(int i = 0; i < toRemove.size; i++){
                    String path = toRemove.get(i);
                    filesMap.remove(path);
                    unloadAudioEntry(path, loadedSounds, loadedMusic);
                    removed++;
                }
            }
        }

        return removed;
    }

    private static void unloadAudioEntry(
        String path,
        ObjectMap<String, Sound> loadedSounds,
        ObjectMap<String, Music> loadedMusic
    ){
        if(path == null) return;
        if(path.startsWith("sounds/")){
            String soundName = stripExt(path.substring("sounds/".length()));
            Sound s = loadedSounds.remove(soundName);
            if(s != null){
                try{ s.stop(); }catch(Throwable ignored){}
                try{ s.dispose(); }catch(Throwable ignored){}
            }
        }else if(path.startsWith("music/")){
            String musicName = stripExt(path.substring("music/".length()));
            Music m = loadedMusic.remove(musicName);
            if(m != null){
                try{ m.stop(); }catch(Throwable ignored){}
                try{ m.dispose(); }catch(Throwable ignored){}
            }
        }
        if(Core.assets != null && Core.assets.isLoaded(path)){
            try{
                Core.assets.unload(path);
            }catch(Throwable ignored){
            }
        }
    }

    private static String stripExt(String path){
        int dot = path.lastIndexOf('.');
        return dot > 0 ? path.substring(0, dot) : path;
    }
}
