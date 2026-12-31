package dummyhot;

import arc.*;
import arc.graphics.*;
import arc.util.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;
import mindustry.type.*;

import java.util.concurrent.atomic.*;

/**
 * Sample Java mod used to verify HotWire's live load, journal tracking, and clean unload.
 */
public class DummyHotMod extends Mod{

    public static final AtomicInteger triggerHits = new AtomicInteger(0);
    public Item hotItem;

    @Override
    public void loadContent(){
        hotItem = new Item("hot-alloy", Color.valueOf("10b981")){{
            cost = 2f;
            hardness = 3;
        }};
    }

    @Override
    public void init(){
        // Register both Trigger (Events.run) and Class (Events.on) listeners plus a Timer
        Events.run(Trigger.update, () -> triggerHits.incrementAndGet());
        Events.on(ClientLoadEvent.class, e -> triggerHits.incrementAndGet());
        Timer.schedule(() -> {}, 60f, 60f);
        Log.info("[DummyHotMod] Initialized live!");
    }
}
