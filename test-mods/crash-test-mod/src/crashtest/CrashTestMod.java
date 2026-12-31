package crashtest;

import arc.*;
import mindustry.game.EventType.*;
import mindustry.mod.*;

public class CrashTestMod extends Mod{
    @Override
    public void init(){
        // Register a listener first, then throw to verify rollback cleans up partial state
        Events.on(ClientLoadEvent.class, e -> {});
        throw new IllegalStateException("Intentional CrashTestMod boom!");
    }
}
