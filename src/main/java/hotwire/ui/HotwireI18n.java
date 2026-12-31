package hotwire.ui;

import arc.*;

/**
 * Lightweight null-safe Core.bundle lookup helper for HotWire UI.
 * Falls back cleanly to English defaults in headless tests or when a key is absent.
 */
public final class HotwireI18n{

    private HotwireI18n(){}

    public static String tr(String key, String fallback){
        if(Core.bundle != null && Core.bundle.has(key)){
            return Core.bundle.get(key);
        }
        return fallback;
    }

    public static String trf(String key, String fallback, Object... args){
        if(Core.bundle != null && Core.bundle.has(key)){
            return Core.bundle.format(key, args);
        }
        return formatFallback(fallback, args);
    }

    public static String escapeMarkup(String text){
        return text == null ? "" : text.replace("[", "[[");
    }

    static String formatFallback(String pattern, Object... args){
        if(pattern == null) return "";
        String out = pattern.replace("''", "'");
        if(args != null){
            for(int i = 0; i < args.length; i++){
                out = out.replace("{" + i + "}", String.valueOf(args[i]));
            }
        }
        return out;
    }
}
