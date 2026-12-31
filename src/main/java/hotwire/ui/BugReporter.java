package hotwire.ui;

import arc.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.mod.Mods.*;

import hotwire.core.*;

import java.net.*;
import java.nio.charset.*;

/**
 * Built-in bug reporter supporting both:
 * <ul>
 *   <li>Option 1: One-click pre-filled GitHub Issue ({@code SimussRSG/live-mod-manager}).</li>
 *   <li>Option 3: Optional Cloudflare Worker Discord proxy URL (zero raw webhook URLs in JAR/repo).</li>
 * </ul>
 */
public final class BugReporter{

    public static final String GITHUB_REPO_ISSUES_URL = "https://github.com/SimussRSG/live-mod-manager/issues/new";
    public static final String PROXY_SETTINGS_KEY = "hotwire-report-proxy-url";

    /**
     * Optional default Cloudflare Worker endpoint (leave blank until deployed; NEVER put a raw
     * Discord webhook URL here). Users can also configure their own proxy in {@link #PROXY_SETTINGS_KEY}.
     */
    public static final String DEFAULT_REPORT_PROXY_URL = "https://live-mod-manager-reports.simussrozov.workers.dev";

    private static final int HTTP_TIMEOUT_MS = 12_000;

    public static final class Snapshot{
        public final String mindustryVersion;
        public final String os;
        public final String javaVersion;
        public final String lmmVersion;
        public final String gameState;
        public final String memory;
        public final String gpu;
        public final String locale;
        public final int clCount;
        public final String quarantined;
        public final int modCount;
        public final int disabledCount;
        public final String enabledMods;
        public final String recentOps;
        public final String log;

        Snapshot(
            String mindustryVersion,
            String os,
            String javaVersion,
            String lmmVersion,
            String gameState,
            String memory,
            String gpu,
            String locale,
            int clCount,
            String quarantined,
            int modCount,
            int disabledCount,
            String enabledMods,
            String recentOps,
            String log
        ){
            this.mindustryVersion = mindustryVersion;
            this.os = os;
            this.javaVersion = javaVersion;
            this.lmmVersion = lmmVersion;
            this.gameState = gameState;
            this.memory = memory;
            this.gpu = gpu;
            this.locale = locale;
            this.clCount = clCount;
            this.quarantined = quarantined;
            this.modCount = modCount;
            this.disabledCount = disabledCount;
            this.enabledMods = enabledMods;
            this.recentOps = recentOps;
            this.log = log;
        }

        public String toMarkdownReport(String userMessage){
            StringBuilder sb = new StringBuilder();
            sb.append("### Environment\n");
            sb.append("- **Mindustry:** ").append(mindustryVersion).append('\n');
            sb.append("- **Live Mod Manager:** v").append(lmmVersion).append('\n');
            sb.append("- **OS:** ").append(os).append('\n');
            sb.append("- **Java:** ").append(javaVersion).append('\n');
            sb.append("- **GPU:** ").append(gpu).append('\n');
            sb.append("- **State:** ").append(gameState).append('\n');
            sb.append("- **Memory (heap):** ").append(memory).append('\n');
            sb.append("- **Locale:** ").append(locale).append('\n');
            sb.append("- **ClassLoaders:** ").append(clCount).append(" | **Quarantined:** ").append(quarantined).append('\n');
            sb.append("- **Enabled mods (").append(modCount).append(", disabled ").append(disabledCount).append("):** ").append(enabledMods).append("\n\n");
            if(userMessage != null && !userMessage.trim().isEmpty()){
                sb.append("### What happened\n").append(userMessage.trim()).append("\n\n");
            }
            if(recentOps != null && !recentOps.isEmpty()){
                sb.append("### Recent actions\n```\n").append(recentOps).append("\n```\n\n");
            }
            if(log != null && !log.isEmpty()){
                sb.append("### Log / Stacktrace / Latest crash\n```\n").append(log).append("\n```\n");
            }
            return sb.toString();
        }
    }

    private BugReporter(){}

    public static String getProxyUrl(){
        if(Core.settings != null){
            String custom = Core.settings.getString(PROXY_SETTINGS_KEY, "").trim();
            if(!custom.isEmpty()) return custom;
        }
        return DEFAULT_REPORT_PROXY_URL;
    }

    public static boolean isValidProxyUrl(String url){
        if(url == null || url.isEmpty() || !url.startsWith("https://")) return false;
        // Explicitly refuse raw Discord webhook URLs to prevent leaking them in settings/reports
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if(lower.contains("discord.com/api/webhooks") || lower.contains("discordapp.com/api/webhooks")){
            return false;
        }
        try{
            URI uri = URI.create(url);
            return uri.getHost() != null && !uri.getHost().isEmpty();
        }catch(Throwable ignored){
            return false;
        }
    }

    public static Snapshot captureSnapshot(HotwireEngine engine, String inspectedModName){
        String minVer = Version.combined();
        String os = System.getProperty("os.name", "unknown") + " (" + System.getProperty("os.arch", "unknown") + ")";
        String javaVer = System.getProperty("java.version", "unknown");
        String lmmVer = "1.0.0";
        if(Vars.mods != null){
            LoadedMod self = Vars.mods.getMod(HotwireEngine.SELF_MOD_NAME);
            if(self != null && self.meta != null && self.meta.version != null){
                lmmVer = self.meta.version;
            }
        }

        // Game state + map name
        StringBuilder stateBuf = new StringBuilder();
        if(Vars.state != null){
            stateBuf.append(Vars.state.getState().name());
            if(Vars.state.isGame() && Vars.state.map != null){
                stateBuf.append(" (").append(Strings.stripColors(Vars.state.map.name())).append(')');
            }
        }else{
            stateBuf.append("unknown");
        }
        if(Vars.net != null){
            if(Vars.net.client()) stateBuf.append(" · MP-Client");
            else if(Vars.net.server()) stateBuf.append(" · Hosting");
        }

        // Heap memory usage
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
        long maxMb = rt.maxMemory() / (1024L * 1024L);
        String memory = usedMb + " / " + maxMb + " MB";

        // GPU renderer string (no personal info)
        String gpu = "unknown";
        try{
            if(Core.gl != null){
                String rend = arc.graphics.Gl.getString(arc.graphics.GL20.GL_RENDERER);
                if(rend != null && !rend.isEmpty()) gpu = rend;
            }
        }catch(Throwable ignored){
        }

        // Locale
        String locale = "unknown";
        try{
            if(Core.bundle != null && Core.bundle.getLocale() != null){
                locale = Core.bundle.getLocale().toString();
            }
        }catch(Throwable ignored){
        }

        int clCount = engine != null ? engine.classLoaderRegistry().childCount() : 0;

        StringBuilder modsList = new StringBuilder();
        StringBuilder quarantinedBuf = new StringBuilder();
        int count = 0;
        int disabledCount = 0;
        if(Vars.mods != null){
            Seq<LoadedMod> all = Vars.mods.getMods();
            for(int i = 0; i < all.size; i++){
                LoadedMod m = all.get(i);
                if(m == null) continue;
                if(engine != null && engine.crashGuard().isQuarantined(m.name)){
                    if(quarantinedBuf.length() > 0) quarantinedBuf.append(", ");
                    quarantinedBuf.append(m.name);
                }
                if(!m.enabled()){
                    disabledCount++;
                    continue;
                }
                if(count > 0) modsList.append(", ");
                modsList.append(m.name);
                if(m.meta != null && m.meta.version != null && !m.meta.version.isEmpty()){
                    modsList.append(':').append(m.meta.version);
                }
                count++;
            }
        }
        if(count == 0) modsList.append("(none)");
        String quarantined = quarantinedBuf.length() > 0 ? quarantinedBuf.toString() : "none";

        // Recent session actions (up to 8, newest first)
        StringBuilder opsBuf = new StringBuilder();
        if(engine != null){
            Seq<HotOperationResult> hist = engine.history();
            int added = 0;
            for(int i = hist.size - 1; i >= 0 && added < 8; i--){
                if(opsBuf.length() > 0) opsBuf.append('\n');
                opsBuf.append(hist.get(i).summary());
                added++;
            }
        }

        // Stacktrace from inspected mod, or latest error, or tail of newest crash report (sanitized)
        StringBuilder logBuf = new StringBuilder();
        if(engine != null){
            if(inspectedModName != null){
                String trace = engine.crashGuard().getLastStackTrace(inspectedModName);
                if(trace != null && !trace.isEmpty()){
                    logBuf.append(trace);
                }
            }
            if(logBuf.length() == 0){
                Seq<HotOperationResult> hist = engine.history();
                int added = 0;
                for(int i = hist.size - 1; i >= 0 && added < 6; i--){
                    HotOperationResult r = hist.get(i);
                    if(!r.success || (r.warnings != null && !r.warnings.isEmpty())){
                        if(logBuf.length() > 0) logBuf.append('\n');
                        logBuf.append(r.summary());
                        added++;
                    }
                }
            }
        }
        if(logBuf.length() == 0){
            String latestCrash = readLatestCrashSnippet();
            if(latestCrash != null && !latestCrash.isEmpty()){
                logBuf.append(latestCrash);
            }
        }

        String recentOps = sanitizePaths(opsBuf.toString());
        if(recentOps.length() > 900) recentOps = recentOps.substring(0, 897) + "...";
        String logStr = sanitizePaths(logBuf.toString());
        if(logStr.length() > 950) logStr = logStr.substring(0, 947) + "...";

        return new Snapshot(
            minVer, os, javaVer, lmmVer, stateBuf.toString(),
            memory, gpu, locale, clCount, quarantined,
            count, disabledCount, modsList.toString(), recentOps, logStr
        );
    }

    private static String readLatestCrashSnippet(){
        try{
            if(Vars.dataDirectory == null) return null;
            arc.files.Fi crashes = Vars.dataDirectory.child("crashes");
            if(!crashes.exists() || !crashes.isDirectory()) return null;
            arc.files.Fi newest = null;
            long best = -1L;
            for(arc.files.Fi f : crashes.list()){
                if(f.extension().equalsIgnoreCase("txt") && f.lastModified() > best){
                    best = f.lastModified();
                    newest = f;
                }
            }
            if(newest == null) return null;
            String text = newest.readString("UTF-8");
            if(text == null || text.isEmpty()) return null;
            return "Latest crash: " + newest.name() + "\n" + text;
        }catch(Throwable ignored){
            return null;
        }
    }

    private static String sanitizePaths(String s){
        if(s == null || s.isEmpty()) return "";
        String home = System.getProperty("user.home", "");
        if(!home.isEmpty()){
            s = s.replace(home, "~");
            s = s.replace(home.replace('\\', '/'), "~");
        }
        return s;
    }

    public static void openGitHubIssue(Snapshot snap, String userMessage){
        if(Core.app == null) return;
        String title = "[Bug]: " + (userMessage != null && !userMessage.trim().isEmpty()
            ? clampLine(userMessage.trim(), 60)
            : "Issue report");
        String body = snap.toMarkdownReport(userMessage);
        if(body.length() > 1800) body = body.substring(0, 1797) + "...";

        String url = GITHUB_REPO_ISSUES_URL
            + "?title=" + encode(title)
            + "&body=" + encode(body);
        Core.app.openURI(url);
    }

    public static void sendToProxy(Snapshot snap, String userMessage, Cons<String> onDone){
        String proxyUrl = getProxyUrl();
        if(!isValidProxyUrl(proxyUrl)){
            if(onDone != null) onDone.get("[#f59e0b]Report proxy URL not configured (must be an https:// Worker URL, not a raw Discord webhook).[]");
            return;
        }
        String msg = userMessage == null ? "" : userMessage.trim();
        if(msg.isEmpty()){
            if(onDone != null) onDone.get("[#f59e0b]Please describe what happened before sending.[]");
            return;
        }

        Jval payload = Jval.newObject();
        payload.put("title", "Live Mod Manager — Bug Report");
        payload.put("message", msg);
        payload.put("mindustryVersion", snap.mindustryVersion);
        payload.put("lmmVersion", snap.lmmVersion);
        payload.put("os", snap.os);
        payload.put("javaVersion", snap.javaVersion);
        payload.put("gameState", snap.gameState);
        payload.put("memory", snap.memory);
        payload.put("gpu", snap.gpu);
        payload.put("locale", snap.locale);
        payload.put("clCount", snap.clCount);
        payload.put("quarantined", snap.quarantined);
        payload.put("modCount", snap.modCount);
        payload.put("disabledCount", snap.disabledCount);
        payload.put("enabledMods", snap.enabledMods);
        payload.put("recentOps", snap.recentOps);
        payload.put("log", snap.log);

        Http.post(proxyUrl, payload.toString())
            .timeout(HTTP_TIMEOUT_MS)
            .header("Content-Type", "application/json")
            .header("User-Agent", "LiveModManager/1.0")
            .error(err -> {
                String m = "[#ef4444]Failed sending report: " + HotwireI18n.escapeMarkup(err.getMessage()) + "[]";
                if(Core.app != null && onDone != null) Core.app.post(() -> onDone.get(m));
            })
            .submit(resp -> {
                String m = "[#10b981]Bug report sent to Discord! Thank you.[]";
                if(Core.app != null && onDone != null) Core.app.post(() -> onDone.get(m));
            });
    }

    private static String clampLine(String s, int max){
        String line = s.replace('\n', ' ').replace('\r', ' ').trim();
        return line.length() > max ? line.substring(0, max - 3) + "..." : line;
    }

    private static String encode(String s){
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
