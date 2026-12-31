package hotwire.ui;

import arc.*;
import arc.input.*;

/**
 * Rebindable hotkey configuration for opening Live Mod Manager.
 * Defaults to {@code Shift + \}. Persists in {@code Core.settings}.
 */
public final class HotkeyConfig{

    public static final String KEY_ENABLED = "hotwire-hotkey-f8";
    public static final String KEY_CODE = "hotwire-hotkey-key";
    public static final String KEY_SHIFT = "hotwire-hotkey-shift";
    public static final String KEY_CTRL = "hotwire-hotkey-ctrl";
    public static final String KEY_ALT = "hotwire-hotkey-alt";

    public static final KeyCode DEFAULT_KEY = KeyCode.backslash;
    public static final boolean DEFAULT_SHIFT = true;
    public static final boolean DEFAULT_CTRL = false;
    public static final boolean DEFAULT_ALT = false;

    private static volatile boolean capturing;

    private HotkeyConfig(){}

    public static boolean isCapturing(){
        return capturing;
    }

    public static void setCapturing(boolean value){
        capturing = value;
    }

    public static KeyCode getKey(){
        if(Core.settings == null) return DEFAULT_KEY;
        String raw = Core.settings.getString(KEY_CODE, DEFAULT_KEY.name());
        if(raw == null || raw.isEmpty()) return DEFAULT_KEY;
        try{
            return KeyCode.valueOf(raw);
        }catch(IllegalArgumentException ignored){
            return DEFAULT_KEY;
        }
    }

    public static boolean needShift(){
        return Core.settings == null ? DEFAULT_SHIFT : Core.settings.getBool(KEY_SHIFT, DEFAULT_SHIFT);
    }

    public static boolean needCtrl(){
        return Core.settings == null ? DEFAULT_CTRL : Core.settings.getBool(KEY_CTRL, DEFAULT_CTRL);
    }

    public static boolean needAlt(){
        return Core.settings == null ? DEFAULT_ALT : Core.settings.getBool(KEY_ALT, DEFAULT_ALT);
    }

    public static void save(KeyCode key, boolean shift, boolean ctrl, boolean alt){
        if(Core.settings == null || key == null) return;
        Core.settings.put(KEY_CODE, key.name());
        Core.settings.put(KEY_SHIFT, shift);
        Core.settings.put(KEY_CTRL, ctrl);
        Core.settings.put(KEY_ALT, alt);
    }

    public static void reset(){
        save(DEFAULT_KEY, DEFAULT_SHIFT, DEFAULT_CTRL, DEFAULT_ALT);
    }

    public static boolean isModifier(KeyCode key){
        return key == KeyCode.shiftLeft || key == KeyCode.shiftRight
            || key == KeyCode.controlLeft || key == KeyCode.controlRight
            || key == KeyCode.altLeft || key == KeyCode.altRight;
    }

    public static String formatBinding(){
        StringBuilder sb = new StringBuilder();
        if(needCtrl()) sb.append("Ctrl + ");
        if(needAlt()) sb.append("Alt + ");
        if(needShift()) sb.append("Shift + ");
        KeyCode k = getKey();
        sb.append(k == KeyCode.backslash ? "\\" : k.value);
        return sb.toString();
    }

    public static boolean isTriggered(){
        if(capturing || Core.input == null) return false;
        if(Core.settings != null && !Core.settings.getBool(KEY_ENABLED, true)) return false;
        KeyCode target = getKey();
        if(!Core.input.keyTap(target)) return false;
        if(needShift() && !Core.input.shift()) return false;
        if(needCtrl() && !Core.input.ctrl()) return false;
        if(needAlt() && !Core.input.alt()) return false;
        // Also ensure extra modifiers aren't accidentally held when not required
        if(!needShift() && Core.input.shift()) return false;
        if(!needCtrl() && Core.input.ctrl()) return false;
        if(!needAlt() && Core.input.alt()) return false;
        return true;
    }
}
