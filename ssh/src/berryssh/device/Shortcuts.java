package berryssh.device;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import berryssh.terminal.VT320;

/**
 * Hardware keys bound to actions, set in Settings > Key shortcuts.
 *
 * Keys the phone has but a terminal does not use (Sym, the volume keys,
 * convenience keys...) each do one action in a session. Which code a key
 * sends is found by pressing it, so nothing here depends on a phone model;
 * the defaults are the codes a Bold 9780 sends.
 *
 * Written for -source 1.3: no generics, no enhanced for, no StringBuilder.
 */
public final class Shortcuts {

    /** Codes read off a Bold 9780 with Menu > Key codes. */
    public static final int SYM = 128;
    public static final int VOLUME_UP = -150;
    public static final int VOLUME_DOWN = -151;

    /**
     * The trackpad click, which arrives as several codes (a fire action, -8),
     * stored as this one; no real key sends it.
     */
    public static final int CLICK = 0x7fff0001;

    /**
     * What a shortcut can do, as the same entries the key bar and panel use.
     * Saved by position: add new ones at the end only.
     */
    public static final Keys.Entry[] ACTIONS = {
        new Keys.Entry("Quick panel", (char) 0, Keys.ACTION, Keys.ACTION_PANEL, null),
        new Keys.Entry("Next tmux session", (char) 0, Keys.SEQUENCE, 0, "\u0002)"),
        new Keys.Entry("Previous tmux session", (char) 0, Keys.SEQUENCE, 0, "\u0002("),
        new Keys.Entry("Next tmux window", (char) 0, Keys.SEQUENCE, 0, "\u0002n"),
        new Keys.Entry("Previous tmux window", (char) 0, Keys.SEQUENCE, 0, "\u0002p"),
        new Keys.Entry("New tmux window", (char) 0, Keys.SEQUENCE, 0, "\u0002c"),
        new Keys.Entry("Detach tmux", (char) 0, Keys.SEQUENCE, 0, "\u0002d"),
        new Keys.Entry("Esc", (char) 0, Keys.SEQUENCE, 0, "\u001b"),
        new Keys.Entry("Tab", (char) 0, Keys.SEQUENCE, 0, "\t"),
        new Keys.Entry("Shift+Tab", (char) 0, Keys.SEQUENCE, 0, "\u001b[Z"),
        new Keys.Entry("Ctrl + next key", (char) 0, Keys.CONTROL, 0, null),
        new Keys.Entry("Symbols page", (char) 0, Keys.ACTION, Keys.ACTION_SYMBOLS, null),
        new Keys.Entry("Page up", (char) 0, Keys.KEY, VT320.VK_PAGE_UP, null),
        new Keys.Entry("Page down", (char) 0, Keys.KEY, VT320.VK_PAGE_DOWN, null),
        new Keys.Entry("Voice", (char) 0, Keys.ACTION, Keys.ACTION_VOICE, null),
        new Keys.Entry("Reconnect", (char) 0, Keys.ACTION, Keys.ACTION_RECONNECT, null),
        new Keys.Entry("Font +", (char) 0, Keys.ACTION, Keys.ACTION_FONT_UP, null),
        new Keys.Entry("Font -", (char) 0, Keys.ACTION, Keys.ACTION_FONT_DOWN, null),
        new Keys.Entry("tmux actions page", (char) 0, Keys.ACTION, Keys.ACTION_TMUX, null),
        new Keys.Entry("tmux session list", (char) 0, Keys.SEQUENCE, 0, "\u0002s"),
        new Keys.Entry("tmux window list", (char) 0, Keys.SEQUENCE, 0, "\u0002w")
    };

    private static final int ACTION_CONTROL = 10; // "Ctrl + next key" in ACTIONS

    private static final int FORMAT = 1;

    /** The key bound to each action, by position in ACTIONS; 0 for none. */
    private final int[] keys = new int[ACTIONS.length];

    /**
     * The click opens the quick panel, Sym is Ctrl + next key, and the volume
     * keys switch tmux sessions.
     */
    public static Shortcuts defaults() {
        Shortcuts s = new Shortcuts();
        s.reset();
        return s;
    }

    /** Back to the defaults, in place, so a screen holding this sees it. */
    public void reset() {
        for (int i = 0; i < keys.length; i++) {
            keys[i] = 0;
        }
        keys[0] = CLICK;
        keys[ACTION_CONTROL] = SYM;
        keys[1] = VOLUME_UP;
        keys[2] = VOLUME_DOWN;
    }

    /** The key bound to an action, or 0. */
    public int keyFor(int action) {
        return keys[action];
    }

    /** The action a key is bound to, or null. */
    public Keys.Entry entryFor(int keyCode) {
        if (keyCode == 0) {
            return null;
        }
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] == keyCode) {
                return ACTIONS[i];
            }
        }
        return null;
    }

    /** Binds a key to an action, taking it off any other action first. */
    public void bind(int action, int keyCode) {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] == keyCode) {
                keys[i] = 0;
            }
        }
        keys[action] = keyCode;
    }

    public void clear(int action) {
        keys[action] = 0;
    }

    /**
     * Whether a key can be a shortcut: not one that types, moves the cursor,
     * or has a fixed job like Enter and Backspace. The click can.
     */
    public static boolean bindable(int keyCode, int gameAction) {
        return codeFor(keyCode, gameAction) != 0;
    }

    /** The code a key is bound under: CLICK for the click, 0 for keys that cannot be shortcuts. */
    public static int codeFor(int keyCode, int gameAction) {
        if (Keyboard.isClick(keyCode, gameAction)) {
            return CLICK;
        }
        if (keyCode == 0 || gameAction != 0 || Keyboard.hasOwnMeaning(keyCode)) {
            return 0;
        }
        return keyCode;
    }

    /** What Settings calls a key. */
    public static String keyName(int keyCode) {
        switch (keyCode) {
            case 0:           return "none";
            case SYM:         return "Sym";
            case CLICK:       return "Trackpad click";
            case VOLUME_UP:   return "Volume +";
            case VOLUME_DOWN: return "Volume -";
            case 17:          return "Send";
            case 18:          return "End";
            default:          return "key " + keyCode;
        }
    }

    /** How many actions have a key. */
    public int count() {
        int n = 0;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != 0) {
                n++;
            }
        }
        return n;
    }

    // Format, then (action, key) pairs for the bound actions
    public byte[] encode() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(FORMAT);
            out.writeInt(count());
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] != 0) {
                    out.writeInt(i);
                    out.writeInt(keys[i]);
                }
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            // Writing to memory does not fail
            return new byte[0];
        }
    }

    /** The shortcuts in a record; actions this version does not know are skipped. */
    public static Shortcuts decode(byte[] record) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(record));
        if (in.readInt() != FORMAT) {
            throw new IOException("shortcuts in an unknown format");
        }
        Shortcuts s = new Shortcuts();
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            int action = in.readInt();
            int key = in.readInt();
            if (action >= 0 && action < ACTIONS.length) {
                s.keys[action] = key;
            }
        }
        return s;
    }
}
