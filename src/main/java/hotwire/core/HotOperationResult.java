package hotwire.core;

import arc.struct.*;

/**
 * Structured outcome of a HotWire live operation (load, unload, reload, install, remove).
 */
public final class HotOperationResult{
    public final boolean success;
    public final String action;
    public final String modName;
    public final long durationMs;
    public final int eventsAffected;
    public final int timersAffected;
    public final int contentAffected;
    public final int techNodesAffected;
    public final int spritesAffected;
    public final int bundlesAffected;
    public final int treeFilesAffected;
    public final int uiAffected;
    public final boolean classLoaderClosed;
    public final boolean worldReloadRecommended;
    public final Seq<String> warnings;
    public final String errorMessage;
    public final Throwable cause;

    private HotOperationResult(Builder b){
        this.success = b.success;
        this.action = b.action;
        this.modName = b.modName;
        this.durationMs = b.durationMs;
        this.eventsAffected = b.eventsAffected;
        this.timersAffected = b.timersAffected;
        this.contentAffected = b.contentAffected;
        this.techNodesAffected = b.techNodesAffected;
        this.spritesAffected = b.spritesAffected;
        this.bundlesAffected = b.bundlesAffected;
        this.treeFilesAffected = b.treeFilesAffected;
        this.uiAffected = b.uiAffected;
        this.classLoaderClosed = b.classLoaderClosed;
        this.worldReloadRecommended = b.worldReloadRecommended;
        this.warnings = b.warnings;
        this.errorMessage = b.errorMessage;
        this.cause = b.cause;
    }

    public String summary(){
        if(!success){
            return "[" + action + "] FAILED '" + modName + "': " + errorMessage;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(action).append("] OK '").append(modName).append("' (")
          .append(durationMs).append("ms)");
        sb.append(" | ev=").append(eventsAffected)
          .append(" ui=").append(uiAffected)
          .append(" tmr=").append(timersAffected)
          .append(" cnt=").append(contentAffected)
          .append(" tech=").append(techNodesAffected)
          .append(" spr=").append(spritesAffected)
          .append(" bnd=").append(bundlesAffected)
          .append(" tree=").append(treeFilesAffected);
        if(classLoaderClosed) sb.append(" cl=closed");
        if(worldReloadRecommended) sb.append(" [WORLD RELOAD]");
        if(warnings != null && !warnings.isEmpty()) sb.append(" [WARN:").append(warnings.size).append("]");
        return sb.toString();
    }

    public static Builder ok(String action, String modName){
        return new Builder(true, action, modName);
    }

    public static Builder fail(String action, String modName, String errorMessage, Throwable cause){
        return new Builder(false, action, modName).error(errorMessage, cause);
    }

    public static final class Builder{
        private final boolean success;
        private final String action;
        private final String modName;
        private long durationMs;
        private int eventsAffected;
        private int timersAffected;
        private int contentAffected;
        private int techNodesAffected;
        private int spritesAffected;
        private int bundlesAffected;
        private int treeFilesAffected;
        private int uiAffected;
        private boolean classLoaderClosed;
        private boolean worldReloadRecommended;
        private final Seq<String> warnings = new Seq<>();
        private String errorMessage;
        private Throwable cause;

        private Builder(boolean success, String action, String modName){
            this.success = success;
            this.action = action;
            this.modName = modName;
        }

        public Builder durationMs(long ms){ this.durationMs = ms; return this; }
        public Builder events(int n){ this.eventsAffected = n; return this; }
        public Builder timers(int n){ this.timersAffected = n; return this; }
        public Builder content(int n){ this.contentAffected = n; return this; }
        public Builder techNodes(int n){ this.techNodesAffected = n; return this; }
        public Builder sprites(int n){ this.spritesAffected = n; return this; }
        public Builder bundles(int n){ this.bundlesAffected = n; return this; }
        public Builder treeFiles(int n){ this.treeFilesAffected = n; return this; }
        public Builder ui(int n){ this.uiAffected = n; return this; }
        public Builder classLoaderClosed(boolean v){ this.classLoaderClosed = v; return this; }
        public Builder worldReloadRecommended(boolean v){ this.worldReloadRecommended = v; return this; }
        public Builder warn(String msg){ if(msg != null && !msg.isEmpty()) this.warnings.add(msg); return this; }
        public Builder error(String msg, Throwable t){ this.errorMessage = msg; this.cause = t; return this; }

        public HotOperationResult build(){
            return new HotOperationResult(this);
        }
    }
}
