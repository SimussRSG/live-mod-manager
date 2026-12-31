package hotwire.core;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.struct.*;
import arc.util.*;
import arc.util.io.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.mod.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

/**
 * Downloads mods from GitHub (using Mindustry's official {@link ModListing} / GitHub Releases API)
 * and immediately hot-installs them via {@link HotwireEngine#hotInstall(Fi)} without restarting.
 */
public final class ModDownloader{

    private static final Pattern REPO_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]+/[a-zA-Z0-9._-]+$");
    private static final int HTTP_TIMEOUT_MS = 15_000;
    private static final long MAX_DOWNLOAD_BYTES = 128L * 1024L * 1024L;
    private static final java.util.concurrent.atomic.AtomicLong DL_SEQ = new java.util.concurrent.atomic.AtomicLong();

    private final HotwireEngine engine;
    private final ObjectSet<String> inFlightRepos = new ObjectSet<>();
    private final ObjectSet<String> cancelledRepos = new ObjectSet<>();

    public void cancelDownload(String repo){
        String clean = normalizeRepo(repo);
        if(clean == null) return;
        synchronized(inFlightRepos){
            if(inFlightRepos.contains(clean)){
                cancelledRepos.add(clean);
            }
        }
    }

    private boolean isCancelled(String cleanRepo){
        synchronized(inFlightRepos){
            return cancelledRepos.contains(cleanRepo);
        }
    }

    public ModDownloader(HotwireEngine engine){
        this.engine = engine;
    }

    /**
     * Fetches a mod from GitHub {@code owner/repo} (preferring latest release .jar/.zip asset,
     * falling back to default branch zipball) and runs {@link HotwireEngine#hotInstall(Fi)} on the main thread.
     */
    public void downloadAndHotInstall(
        String repo,
        Cons<String> onStatus,
        Cons<HotOperationResult> onComplete
    ){
        String cleanRepo = normalizeRepo(repo);
        if(cleanRepo == null){
            finish(onComplete, HotOperationResult.fail("BROWSE_INSTALL", String.valueOf(repo), "Invalid GitHub repo format (expected owner/repo).", null).build());
            return;
        }

        synchronized(inFlightRepos){
            if(!inFlightRepos.add(cleanRepo)){
                finish(onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download already in progress for " + cleanRepo + ".", null).build());
                return;
            }
        }

        notifyStatus(onStatus, "Querying GitHub API for " + cleanRepo + "...");

        Http.get(Vars.ghApi + "/repos/" + cleanRepo + "/releases/latest")
            .timeout(HTTP_TIMEOUT_MS)
            .header("User-Agent", "HotWire-Mindustry/1.0")
            .error(err -> fallbackRepoArchive(cleanRepo, onStatus, onComplete))
            .submit(resp -> {
                if(isCancelled(cleanRepo)){
                    finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
                    return;
                }
                try{
                    Jval json = Jval.read(resp.getResultAsString());
                    Jval assets = json.get("assets");
                    String downloadUrl = null;
                    String fileName = cleanRepo.replace('/', '-') + ".zip";

                    if(assets != null && assets.isArray()){
                        for(Jval asset : assets.asArray()){
                            String name = asset.getString("name", "");
                            if(name.endsWith(".jar") || name.endsWith(".zip")){
                                // Prefer Desktop/universal JAR or ZIP over Android-only dex if multiple exist
                                String lower = name.toLowerCase(Locale.ROOT);
                                if(!lower.contains("android") && !lower.contains("dex")){
                                    downloadUrl = asset.getString("browser_download_url", null);
                                    fileName = name;
                                    break;
                                }else if(downloadUrl == null){
                                    downloadUrl = asset.getString("browser_download_url", null);
                                    fileName = name;
                                }
                            }
                        }
                    }

                    if(downloadUrl == null){
                        downloadUrl = json.getString("zipball_url", null);
                    }
                    if(downloadUrl != null && isValidGitHubDownloadUrl(downloadUrl)){
                        downloadArchive(cleanRepo, downloadUrl, fileName, onStatus, onComplete);
                    }else{
                        fallbackRepoArchive(cleanRepo, onStatus, onComplete);
                    }
                }catch(Throwable t){
                    fallbackRepoArchive(cleanRepo, onStatus, onComplete);
                }
            });
    }

    static String normalizeRepo(String repo){
        if(repo == null) return null;
        String clean = repo.trim();
        if(clean.startsWith("https://github.com/")){
            clean = clean.substring("https://github.com/".length());
        }else if(clean.startsWith("http://github.com/")){
            clean = clean.substring("http://github.com/".length());
        }
        if(clean.endsWith(".git")){
            clean = clean.substring(0, clean.length() - 4);
        }
        clean = clean.replaceAll("^/+|/+$", "");
        if(!REPO_PATTERN.matcher(clean).matches()){
            return null;
        }
        String[] parts = clean.split("/");
        if(".".equals(parts[0]) || "..".equals(parts[0]) || ".".equals(parts[1]) || "..".equals(parts[1])){
            return null;
        }
        return clean;
    }

    static boolean isValidGitHubDownloadUrl(String url){
        if(url == null || !url.startsWith("https://")) return false;
        try{
            URI uri = URI.create(url);
            if(uri.getRawUserInfo() != null || uri.getUserInfo() != null) return false;
            String host = uri.getHost();
            if(host == null) return false;
            String lower = host.toLowerCase(Locale.ROOT);
            return lower.equals("github.com")
                || lower.equals("api.github.com")
                || lower.endsWith(".githubusercontent.com");
        }catch(Throwable t){
            return false;
        }
    }

    private void fallbackRepoArchive(String cleanRepo, Cons<String> onStatus, Cons<HotOperationResult> onComplete){
        if(isCancelled(cleanRepo)){
            finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
            return;
        }
        notifyStatus(onStatus, "No release asset found; querying default branch for " + cleanRepo + "...");
        Http.get(Vars.ghApi + "/repos/" + cleanRepo)
            .timeout(HTTP_TIMEOUT_MS)
            .header("User-Agent", "HotWire-Mindustry/1.0")
            .error(err -> finishDownload(cleanRepo, onComplete,
                HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "GitHub query failed: " + err.getMessage(), err).build()))
            .submit(resp -> {
                if(isCancelled(cleanRepo)){
                    finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
                    return;
                }
                try{
                    Jval json = Jval.read(resp.getResultAsString());
                    String branch = json.getString("default_branch", "master");
                    String url = Vars.ghApi + "/repos/" + cleanRepo + "/zipball/" + branch;
                    String fileName = cleanRepo.replace('/', '-') + ".zip";
                    downloadArchive(cleanRepo, url, fileName, onStatus, onComplete);
                }catch(Throwable t){
                    finishDownload(cleanRepo, onComplete,
                        HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Failed to parse repo metadata: " + t.getMessage(), t).build());
                }
            });
    }

    private void downloadArchive(
        String cleanRepo,
        String url,
        String fileName,
        Cons<String> onStatus,
        Cons<HotOperationResult> onComplete
    ){
        if(!isValidGitHubDownloadUrl(url)){
            finishDownload(cleanRepo, onComplete,
                HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Blocked untrusted download URL: " + url, null).build());
            return;
        }

        if(isCancelled(cleanRepo)){
            finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
            return;
        }
        notifyStatus(onStatus, "Downloading " + fileName + "...");
        Http.get(url)
            .timeout(HTTP_TIMEOUT_MS)
            .header("User-Agent", "HotWire-Mindustry/1.0")
            .error(err -> finishDownload(cleanRepo, onComplete,
                HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download failed: " + err.getMessage(), err).build()))
            .submit(resp -> {
                if(isCancelled(cleanRepo)){
                    finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
                    return;
                }
                Fi tmpDir = Vars.tmpDirectory != null ? Vars.tmpDirectory : Vars.modDirectory.child(".hotwire-tmp");
                Fi reqDir = tmpDir.child("hw-dl-" + System.currentTimeMillis() + "-" + DL_SEQ.incrementAndGet());
                reqDir.mkdirs();
                Fi tmpFile = reqDir.child(fileName.replaceAll("[^a-zA-Z0-9._-]", "_"));
                try(InputStream in = resp.getResultAsStream(); OutputStream out = tmpFile.write(false)){
                    byte[] buf = new byte[16384];
                    long total = 0L;
                    int read;
                    while((read = in.read(buf)) != -1){
                        if(isCancelled(cleanRepo)){
                            cleanupReqDir(reqDir, tmpFile);
                            finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download cancelled.", null).build());
                            return;
                        }
                        total += read;
                        if(total > MAX_DOWNLOAD_BYTES){
                            cleanupReqDir(reqDir, tmpFile);
                            finishDownload(cleanRepo, onComplete, HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Download exceeded 128 MB safety limit.", null).build());
                            return;
                        }
                        out.write(buf, 0, read);
                    }
                }catch(Throwable t){
                    cleanupReqDir(reqDir, tmpFile);
                    finishDownload(cleanRepo, onComplete,
                        HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Failed writing download: " + t.getMessage(), t).build());
                    return;
                }

                notifyStatus(onStatus, "Hot-installing " + fileName + "...");
                Runnable installTask = () -> {
                    try{
                        HotOperationResult res = engine.hotInstall(tmpFile);
                        if(res.success){
                            Mods.LoadedMod loaded = engine.findMod(res.modName);
                            if(loaded != null){
                                loaded.setRepo(cleanRepo);
                            }
                        }
                        finishDownload(cleanRepo, onComplete, res);
                    }catch(Throwable t){
                        finishDownload(cleanRepo, onComplete,
                            HotOperationResult.fail("BROWSE_INSTALL", cleanRepo, "Hot-install failed: " + t.getMessage(), t).build());
                    }finally{
                        cleanupReqDir(reqDir, tmpFile);
                    }
                };
                if(Core.app != null && !Vars.headless){
                    Core.app.post(installTask);
                }else{
                    installTask.run();
                }
            });
    }

    private static void cleanupReqDir(Fi reqDir, Fi tmpFile){
        try{ if(tmpFile != null) tmpFile.delete(); }catch(Throwable ignored){}
        try{ if(reqDir != null && reqDir.exists() && reqDir.name().startsWith("hw-dl-")) reqDir.deleteDirectory(); }catch(Throwable ignored){}
    }

    private void finishDownload(String cleanRepo, Cons<HotOperationResult> cb, HotOperationResult res){
        synchronized(inFlightRepos){
            inFlightRepos.remove(cleanRepo);
            cancelledRepos.remove(cleanRepo);
        }
        finish(cb, res);
    }

    private static void notifyStatus(Cons<String> cb, String msg){
        if(cb == null) return;
        if(Core.app != null){
            Core.app.post(() -> cb.get(msg));
        }else{
            cb.get(msg);
        }
    }

    private static void finish(Cons<HotOperationResult> cb, HotOperationResult res){
        if(cb == null) return;
        if(Core.app != null){
            Core.app.post(() -> cb.get(res));
        }else{
            cb.get(res);
        }
    }
}
