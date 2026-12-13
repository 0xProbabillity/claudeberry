package berryssh.device;

import javax.microedition.lcdui.Canvas;
import javax.microedition.lcdui.Graphics;

/**
 * "Press the key for ...": the next key pressed is handed to the listener,
 * which decides whether it can be a shortcut. Back is a command, so it
 * cancels rather than being captured.
 *
 * Written for -source 1.3: no generics, no enhanced for, no StringBuilder.
 */
public final class KeyCaptureScreen extends Canvas {

    public interface Listener {
        void pressed(int keyCode, int gameAction);
    }

    private final String action;
    private final Listener listener;
    private String note = "";

    public KeyCaptureScreen(String action, Listener listener) {
        this.action = action;
        this.listener = listener;
        setFullScreenMode(false);
    }

    /** A line under the prompt, such as why the last key was refused. */
    public void setNote(String note) {
        this.note = note == null ? "" : note;
        repaint();
    }

    protected void paint(Graphics g) {
        int width = getWidth();
        int height = getHeight();
        g.setColor(Chrome.BACKGROUND);
        g.fillRect(0, 0, width, height);
        int y = Chrome.drawTitleBar(g, width, "Key shortcut");
        Chrome.drawFooter(g, width, height, "Back to cancel");

        int x = Chrome.PADDING * 2;
        int room = width - x * 2;
        y += Chrome.PADDING * 3;
        g.setFont(Chrome.detail());
        g.setColor(Chrome.MUTED);
        g.drawString("Press the key for", x, y, Graphics.TOP | Graphics.LEFT);
        y += Chrome.detail().getHeight() + Chrome.PADDING;
        g.setFont(Chrome.title());
        g.setColor(Chrome.ACCENT);
        g.drawString(Chrome.clip(action, Chrome.title(), room), x, y, Graphics.TOP | Graphics.LEFT);
        y += Chrome.title().getHeight() + Chrome.PADDING * 2;
        g.setFont(Chrome.detail());
        g.setColor(Chrome.MUTED);
        g.drawString(Chrome.clip("Click, Sym, the volume keys, Send...", Chrome.detail(), room), x, y,
            Graphics.TOP | Graphics.LEFT);
        if (note.length() > 0) {
            y += Chrome.detail().getHeight() + Chrome.PADDING * 2;
            g.setColor(Chrome.TEXT);
            g.drawString(Chrome.clip(note, Chrome.detail(), room), x, y, Graphics.TOP | Graphics.LEFT);
        }
    }

    protected void keyPressed(int keyCode) {
        int gameAction = 0;
        try {
            gameAction = getGameAction(keyCode);
        } catch (IllegalArgumentException e) {
            gameAction = 0;
        }
        listener.pressed(keyCode, gameAction);
    }
}
