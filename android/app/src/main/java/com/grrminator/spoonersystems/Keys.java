package com.grrminator.spoonersystems;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Star Citizen key names ("lalt+f5") -> keyboard scan codes (set 1; 0x100 = extended key).
 * Same table and rules as Keys.Build() / Keys.Parse() in Spooner's src/SpoonerSystems.cs, so a key
 * means exactly what it means in the Windows app. Pure Java (testable off-device).
 */
public final class Keys {
    private Keys() { }

    static final Map<String, Integer> SCAN = build();

    private static Map<String, Integer> build() {
        Map<String, Integer> d = new HashMap<>();
        String row1 = "qwertyuiop", row2 = "asdfghjkl", row3 = "zxcvbnm";
        for (int i = 0; i < row1.length(); i++) d.put(String.valueOf(row1.charAt(i)), 0x10 + i);
        for (int i = 0; i < row2.length(); i++) d.put(String.valueOf(row2.charAt(i)), 0x1E + i);
        for (int i = 0; i < row3.length(); i++) d.put(String.valueOf(row3.charAt(i)), 0x2C + i);
        for (int i = 1; i <= 9; i++) d.put(String.valueOf(i), 0x01 + i);
        d.put("0", 0x0B);
        for (int i = 1; i <= 10; i++) d.put("f" + i, 0x3A + i);
        d.put("f11", 0x57); d.put("f12", 0x58);
        d.put("escape", 0x01); d.put("minus", 0x0C); d.put("equals", 0x0D); d.put("backspace", 0x0E); d.put("tab", 0x0F);
        d.put("lbracket", 0x1A); d.put("rbracket", 0x1B); d.put("enter", 0x1C); d.put("semicolon", 0x27); d.put("apostrophe", 0x28);
        d.put("grave", 0x29); d.put("backslash", 0x2B); d.put("comma", 0x33); d.put("period", 0x34); d.put("slash", 0x35);
        d.put("space", 0x39); d.put("capslock", 0x3A);
        d.put("lctrl", 0x1D); d.put("lshift", 0x2A); d.put("rshift", 0x36); d.put("lalt", 0x38);
        d.put("rctrl", 0x11D); d.put("ralt", 0x138);
        d.put("np_0", 0x52); d.put("np_1", 0x4F); d.put("np_2", 0x50); d.put("np_3", 0x51); d.put("np_4", 0x4B); d.put("np_5", 0x4C);
        d.put("np_6", 0x4D); d.put("np_7", 0x47); d.put("np_8", 0x48); d.put("np_9", 0x49); d.put("np_period", 0x53);
        d.put("np_add", 0x4E); d.put("np_subtract", 0x4A); d.put("np_multiply", 0x37); d.put("np_divide", 0x135); d.put("np_enter", 0x11C);
        d.put("home", 0x147); d.put("up", 0x148); d.put("pgup", 0x149); d.put("left", 0x14B); d.put("right", 0x14D);
        d.put("end", 0x14F); d.put("down", 0x150); d.put("pgdn", 0x151); d.put("insert", 0x152); d.put("delete", 0x153);
        return d;
    }

    /** "lalt+f5" -> scan codes, in the order written (modifiers first). Null if any part is unknown, or not 1-3 keys. */
    public static List<Integer> parse(String keys) {
        if (keys == null || keys.isEmpty()) return null;
        List<Integer> out = new ArrayList<>();
        for (String part : keys.toLowerCase(Locale.ROOT).split("\\+")) {
            Integer sc = SCAN.get(part.trim());
            if (sc == null) return null;
            out.add(sc);
        }
        return out.size() >= 1 && out.size() <= 3 ? out : null;
    }

    /** At most one press every 120 ms, like the Windows app. */
    private static long lastPress = -10_000;

    /**
     * Press and release, with modifiers held around the key (like Keys.Press in the Windows app).
     * Sends down events in order, waits holdMs, then up events in reverse. Blocks for holdMs.
     * Returns false if it was too soon after the previous press.
     */
    public static synchronized boolean press(RelayClient relay, List<Integer> codes, int holdMs) throws InterruptedException {
        long now = System.nanoTime() / 1_000_000;
        if (now - lastPress < 120) return false;
        lastPress = now;
        for (int c : codes) relay.keyEvent(true, c);
        Thread.sleep(Math.max(20, Math.min(holdMs, 5000)));
        for (int i = codes.size() - 1; i >= 0; i--) relay.keyEvent(false, codes.get(i));
        return true;
    }
}
