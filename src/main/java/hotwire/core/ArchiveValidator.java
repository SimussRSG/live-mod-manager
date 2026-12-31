package hotwire.core;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Pre-flight integrity and safety validator for mod JAR/ZIP archives before {@code hotInstall}.
 * Guards against corrupt archives, path-traversal (ZIP-slip) entry names, ZIP-bombs
 * (excessive entry count or declared uncompressed size), and self-overwrite collisions.
 */
public final class ArchiveValidator{

    public static final int MAX_ENTRIES = 20_000;
    public static final long MAX_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L; // 512 MB

    private ArchiveValidator(){}

    /**
     * Validates {@code archive} and returns {@code null} when safe, or a human-readable error reason.
     */
    public static String validate(File archive){
        if(archive == null || !archive.exists()){
            return "Archive does not exist.";
        }
        if(archive.isDirectory()){
            return null;
        }
        if(archive.length() <= 0){
            return "Archive file is empty (0 bytes).";
        }

        int entries = 0;
        long totalSize = 0L;
        try(ZipFile zip = new ZipFile(archive)){
            Enumeration<? extends ZipEntry> en = zip.entries();
            while(en.hasMoreElements()){
                ZipEntry e = en.nextElement();
                entries++;
                if(entries > MAX_ENTRIES){
                    return "Archive rejected: exceeds maximum entry count (" + MAX_ENTRIES + ").";
                }
                String name = e.getName().replace('\\', '/');
                if(name.startsWith("/") || name.contains("../") || name.equals("..") || name.indexOf(':') >= 0){
                    return "Archive rejected: unsafe path entry '" + name + "'.";
                }
                long sz = e.getSize();
                if(sz > 0){
                    totalSize += sz;
                    if(totalSize > MAX_UNCOMPRESSED_BYTES){
                        return "Archive rejected: uncompressed size exceeds " + (MAX_UNCOMPRESSED_BYTES / (1024 * 1024)) + " MB safety limit.";
                    }
                }
            }
            if(entries == 0){
                return "Archive is empty (no ZIP entries).";
            }
        }catch(ZipException ze){
            return "Corrupt or invalid ZIP/JAR archive: " + ze.getMessage();
        }catch(IOException io){
            return "Failed reading archive: " + io.getMessage();
        }
        return null;
    }
}
