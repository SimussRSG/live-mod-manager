package hotwire.core;

import arc.*;
import arc.files.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.content.TechTree.*;
import mindustry.ctype.*;
import mindustry.mod.*;
import mindustry.mod.Mods.*;
import mindustry.type.*;
import mindustry.world.*;

import java.util.*;

/**
 * Handles runtime loading, initialization, removal, TechTree cleanup, and sequential ID compaction
 * for modded {@link Content} in Mindustry's {@link mindustry.core.ContentLoader}.
 */
public final class ContentHotSwapper{

    private final Mods mods;

    public ContentHotSwapper(Mods mods){
        this.mods = mods;
    }

    public int parseModJsonContent(LoadedMod mod, Seq<String> warnings){
        if(mod == null || mod.root == null || !mod.root.child("content").exists()){
            return 0;
        }

        ContentParser parser = ModsReflect.getParser(mods);
        Fi contentRoot = mod.root.child("content");

        class LoadRun implements Comparable<LoadRun>{
            final ContentType type;
            final Fi file;

            LoadRun(ContentType type, Fi file){
                this.type = type;
                this.file = file;
            }

            @Override
            public int compareTo(LoadRun o){
                return this.file.name().compareTo(o.file.name());
            }
        }

        Seq<LoadRun> unordered = new Seq<>();
        ObjectMap<String, LoadRun> ordered = new ObjectMap<>();
        String[] contentOrder = mod.meta.contentOrder;
        ObjectSet<String> orderSet = contentOrder == null ? null : ObjectSet.with(contentOrder);

        for(ContentType type : ContentType.all){
            String lower = type.name().toLowerCase(Locale.ROOT);
            String oldName = lower + (lower.endsWith("s") ? "" : "s");
            Fi[] folders = {
                oldName.equals(type.folderName) ? null : contentRoot.child(oldName),
                contentRoot.child(type.folderName)
            };

            for(Fi folder : folders){
                if(folder != null && folder.exists()){
                    for(Fi file : folder.findAll(f -> f.extEquals("json") || f.extEquals("hjson"))){
                        if(orderSet != null && orderSet.contains(file.nameWithoutExtension())){
                            ordered.put(file.nameWithoutExtension(), new LoadRun(type, file));
                        }else{
                            unordered.add(new LoadRun(type, file));
                        }
                    }
                }
            }
        }

        Seq<LoadRun> runs = new Seq<>();
        if(contentOrder != null){
            for(String name : contentOrder){
                LoadRun r = ordered.get(name);
                if(r != null) runs.add(r);
            }
        }
        runs.addAll(unordered.sort());

        int parsed = 0;
        for(LoadRun run : runs){
            Content beforeLast = Vars.content.getLastAdded();
            try{
                parser.parse(mod, run.file.nameWithoutExtension(), run.file.readString("UTF-8"), run.file, run.type);
                parsed++;
            }catch(Throwable t){
                warnings.add("JSON parse error in " + run.file.name() + ": " + t.getMessage());
                if(beforeLast != Vars.content.getLastAdded() && Vars.content.getLastAdded() != null){
                    parser.markError(Vars.content.getLastAdded(), mod, run.file, t);
                }else{
                    parser.markError(new ErrorContent(), mod, run.file, t);
                }
            }
        }

        if(parsed > 0){
            try{
                parser.finishParsing();
            }catch(Throwable t){
                warnings.add("finishParsing warning: " + t.getMessage());
            }
        }
        return parsed;
    }

    public void initializeNewContent(Seq<Content> added, Seq<String> warnings){
        initializeNewContent(null, added, warnings);
    }

    public void initializeNewContent(LoadedMod mod, Seq<Content> added, Seq<String> warnings){
        if(added == null || added.isEmpty()) return;

        if(Vars.content != null && mod != null) Vars.content.setCurrentMod(mod);
        try{
            for(int i = 0; i < added.size; i++){
                Content c = added.get(i);
                try{
                    c.init();
                }catch(Throwable t){
                    warnings.add("Content.init() error for " + c + ": " + t.getMessage());
                }
            }
            for(int i = 0; i < added.size; i++){
                Content c = added.get(i);
                try{
                    c.postInit();
                }catch(Throwable t){
                    warnings.add("Content.postInit() error for " + c + ": " + t.getMessage());
                }
            }
        }finally{
            RegistryRestorer.clearTechTreeContext();
            if(Vars.content != null && mod != null) Vars.content.setCurrentMod(null);
        }

        // Resync fixed-size content arrays (SectorInfo.items, Block.itemFilter, ItemModule, etc.)
        ContentArrayResync.resyncAll();
    }

    /**
     * Returns {@code true} if {@code mod} owns any currently loaded {@link Content}.
     */
    public boolean hasModContent(LoadedMod mod, RegistrationJournal.ModRecord record){
        if(record != null && !record.contents.isEmpty()) return true;
        if(Vars.content == null || mod == null) return false;
        Seq<Content>[] contentMap = Vars.content.getContentMap();
        if(contentMap == null) return false;
        for(Seq<Content> seq : contentMap){
            if(seq == null) continue;
            for(int i = 0; i < seq.size; i++){
                Content c = seq.get(i);
                if(c != null && c.minfo != null && c.minfo.mod == mod){
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Removes all content and {@link TechNode}s belonging to {@code mod}, compacts sequential
     * {@code Content.id} fields, and returns {@code [removedContentCount, removedTechNodes, worldReloadFlag]}.
     */
    public int[] unloadModContent(LoadedMod mod, RegistrationJournal.ModRecord record){
        if(Vars.content == null) return new int[]{0, 0, 0};

        Set<Content> toRemove = Collections.newSetFromMap(new IdentityHashMap<>());
        if(record != null){
            for(int i = 0; i < record.contents.size; i++){
                toRemove.add(record.contents.get(i));
            }
            record.contents.clear();
        }

        Seq<Content>[] contentMap = Vars.content.getContentMap();
        if(contentMap != null && mod != null){
            for(Seq<Content> seq : contentMap){
                if(seq == null) continue;
                for(int i = 0; i < seq.size; i++){
                    Content c = seq.get(i);
                    if(c != null && c.minfo != null && c.minfo.mod == mod){
                        toRemove.add(c);
                    }
                }
            }
        }

        // Remove TechTree nodes linked to this mod or its content
        Set<TechNode> nodesToRemove = Collections.newSetFromMap(new IdentityHashMap<>());
        if(record != null){
            for(int i = 0; i < record.techNodes.size; i++){
                nodesToRemove.add(record.techNodes.get(i));
            }
            record.techNodes.clear();
        }
        if(TechTree.all != null){
            for(int i = 0; i < TechTree.all.size; i++){
                TechNode node = TechTree.all.get(i);
                if(node != null && node.content != null){
                    if(toRemove.contains(node.content) || (mod != null && node.content.minfo != null && node.content.minfo.mod == mod)){
                        nodesToRemove.add(node);
                    }
                }
            }
        }

        int techRemoved = 0;
        for(TechNode node : nodesToRemove){
            try{
                node.remove();
                if(TechTree.roots != null) TechTree.roots.remove(node, true);
                if(TechTree.all != null) TechTree.all.remove(node, true);
                techRemoved++;
            }catch(Throwable t){
                Log.err("[HotWire] Failed to remove TechNode " + node.name, t);
            }
        }

        boolean worldReload = false;
        boolean inActiveWorld = Vars.state != null && Vars.state.isGame();
        int removed = 0;

        for(Content c : toRemove){
            if(inActiveWorld && (c instanceof Block || c instanceof UnitType || c instanceof Item || c instanceof Liquid)){
                worldReload = true;
            }
            try{
                Vars.content.remove(c);
                removed++;
            }catch(Throwable t){
                Log.err("[HotWire] Failed to remove content " + c, t);
            }
        }

        if(removed > 0){
            compactIds();
            ContentArrayResync.resyncAll();
            RegistryRestorer.rebuildColorMapper();
        }

        return new int[]{removed, techRemoved, worldReload ? 1 : 0};
    }

    public void compactIds(){
        if(Vars.content == null) return;
        Seq<Content>[] contentMap = Vars.content.getContentMap();
        if(contentMap == null) return;

        for(Seq<Content> seq : contentMap){
            if(seq == null) continue;
            for(int i = 0; i < seq.size; i++){
                seq.get(i).id = (short)i;
            }
        }
    }
}
