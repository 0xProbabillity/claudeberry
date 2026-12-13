package berryssh.device;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import javax.microedition.io.Connector;
import javax.microedition.io.SocketConnection;
import javax.microedition.lcdui.Alert;
import javax.microedition.lcdui.AlertType;
import javax.microedition.lcdui.Command;
import javax.microedition.lcdui.CommandListener;
import javax.microedition.lcdui.Display;
import javax.microedition.lcdui.Displayable;
import javax.microedition.lcdui.Form;
import javax.microedition.lcdui.TextBox;
import javax.microedition.lcdui.TextField;
import javax.microedition.midlet.MIDlet;

import berryssh.crypto.EntropyPool;
import berryssh.protocol.BridgeAuth;
import berryssh.protocol.Channel;
import berryssh.protocol.Connection;
import berryssh.protocol.HostKey;
import berryssh.protocol.KnownHosts;
import berryssh.protocol.Message;
import berryssh.protocol.OpenSshKey;
import berryssh.protocol.Transport;
import berryssh.protocol.UserAuth;
import berryssh.protocol.Utf8;
import berryssh.protocol.WebSocket;
import berryssh.terminal.BitmapFont;
import berryssh.terminal.VT320;

/**
 * The application.
 *
 * Everything below this class is plain MIDP and CLDC and touches no RIM API,
 * which is the whole point: code that never reaches a protected API needs no
 * BlackBerry signature, and the authority that issued those no longer exists.
 * That also rules out BlackBerry's own UI framework — these are MIDP screens,
 * which the device draws in its own theme but which are not, and cannot be,
 * the native widgets.
 *
 * Written for -source 1.3: no generics, no enhanced for, no StringBuilder.
 */
public final class BerrysshMIDlet extends MIDlet implements CommandListener {

    private static final String NEW_CONNECTION = "New connection...";

    /**
     * Lines kept above the screen. The device measured ~357 MB of free heap and
     * a line is a few hundred bytes, so this is nothing — and a terminal that
     * cannot show what just scrolled past is barely a terminal on 24 rows.
     */
    private static final int SCROLLBACK_LINES = 500;

    /**
     * How long the goodbye packet gets. Long enough for a write into a socket
     * buffer, short enough that nobody notices it when the connection is
     * already dead.
     */
    private static final int GOODBYE_TIMEOUT_MS = 250;

    // The connection list
    private final Command connect = new Command("Connect", Command.ITEM, 1);
    private final Command newConnection = new Command("New", Command.SCREEN, 2);
    private final Command edit = new Command("Edit", Command.SCREEN, 3);
    private final Command delete = new Command("Delete", Command.SCREEN, 4);
    private final Command settingsCommand = new Command("Settings", Command.SCREEN, 5);
    private final Command about = new Command("About", Command.SCREEN, 6);
    private final Command quit = new Command("Quit", Command.EXIT, 9);

    // The editor
    private final Command save = new Command("Save", Command.OK, 1);
    private final Command accept = new Command("OK", Command.OK, 1);
    private final Command back = new Command("Back", Command.BACK, 2);

    // The password prompt
    private final Command go = new Command("Connect", Command.OK, 1);

    // The host key prompt
    private final Command acceptKey = new Command("Accept", Command.OK, 1);
    private final Command rejectKey = new Command("Reject", Command.CANCEL, 2);

    // The terminal
    private final Command control = new Command("Ctrl + next key", Command.SCREEN, 1);
    private final Command escape = new Command("Esc", Command.SCREEN, 2);
    private final Command pageUp = new Command("Page up", Command.SCREEN, 3);
    private final Command pageDown = new Command("Page down", Command.SCREEN, 4);
    private final Command keys = new Command("Key codes", Command.SCREEN, 9);
    private final Command fullScreen = new Command("Full screen", Command.SCREEN, 6);
    private final Command reconnect = new Command("Reconnect", Command.SCREEN, 7);
    private final Command disconnect = new Command("Disconnect", Command.STOP, 8);
    private final Command quickKeys = new Command("Quick actions", Command.SCREEN, 0);
    private final Command fontBigger = new Command("Font +", Command.SCREEN, 2);
    private final Command fontSmaller = new Command("Font -", Command.SCREEN, 3);

    private static final String[] FIELDS = {
        "Name", "Host", "Port", "User", "Password", "Save password",
        "Private key", "Terminal size", "WebSocket path", "Bridge key",
        "Bridge target"
    };

    private static final int FIELD_SAVE_PASSWORD = 5;
    private static final int FIELD_TERMINAL_SIZE = 7;
    private static final int FIELD_WEBSOCKET_PATH = 8;
    private static final int FIELD_BRIDGE_KEY = 9;
    private static final int FIELD_BRIDGE_TARGET = 10;

    private Display display;
    private ListScreen connections;
    private Profile[] profiles = new Profile[0];

    private ListScreen editor;
    private String editingName;
    private String editName = "";
    private String editHost = "";
    private String editPort = "22";
    private String editUser = "";
    private String editPassword = "";
    private boolean editSavePassword;
    private String editKey = "";
    private int editFontSize;
    private String editWsPath = "";
    private String editBridgeKey = "";
    private String editBridgeTarget = "";
    private int editingField = -1;

    private ListScreen targetPicker;
    private String[] offeredTargets = new String[0];

    /**
     * Which catalogue fetch is still wanted.
     *
     * The fetch runs on its own thread and cannot be interrupted out of a
     * socket read, so leaving the field does not stop it — it only stops it
     * mattering. Every fetch takes a number on the way in and checks it before
     * it touches the screen; anything older has been abandoned and finishes
     * quietly. Volatile because the two threads are the event thread and that
     * one.
     */
    private volatile int catalogueRequest;

    private TextBox entry;
    private Profile pendingProfile;

    private TerminalCanvas canvas;

    /** When Back was last pressed with nothing left to close, for "again to disconnect". */
    private long lastBack;

    /** How soon a second Back has to follow to disconnect. */
    private static final int BACK_AGAIN_MS = 3000;
    private Keyboard keyboard;
    private VT320 terminal;
    private Profile current;

    private final EntropyPool random = new EntropyPool();
    private final RecordStoreHostKeys hostKeys = new RecordStoreHostKeys();
    private final RecordStoreProfiles store = new RecordStoreProfiles();
    private final RecordStoreSettings settingsStore = new RecordStoreSettings();
    private Settings settings = Settings.defaults();

    // Settings > Key shortcuts: the list, and the screen waiting for a key
    private final RecordStoreShortcuts shortcutStore = new RecordStoreShortcuts();
    private Shortcuts shortcuts = Shortcuts.defaults();
    private ListScreen shortcutsScreen;
    private KeyCaptureScreen captureScreen;
    private final Command clearShortcut = new Command("Clear", Command.SCREEN, 1);
    private final Command resetShortcuts = new Command("Defaults", Command.SCREEN, 2);
    private String badge = "";
    private final VoiceRecorder recorder = new VoiceRecorder();
    private String[] voiceLanguages = Settings.VOICE_LANGUAGES;
    private volatile boolean transcribing;
    private ListScreen settingsScreen;

    private SocketConnection socket;
    /**
     * The socket's own streams, kept to be closed with it. In MIDP a
     * connection is only really closed once it and every stream opened on it
     * are; closing just the socket left the TCP connection, and the server's
     * session behind it, open after every Disconnect and Reconnect.
     */
    private InputStream socketIn;
    private OutputStream socketOut;
    private Channel channel;

    /**
     * Kept so the session can be closed politely. Volatile because it is set on
     * the session thread and read on the event thread, when Disconnect or Quit
     * is chosen.
     */
    private volatile Connection connection;
    private volatile boolean running;
    private boolean fullScreenOn;

    /**
     * How the session thread asks the user something and waits for an answer.
     * The question is raised on one thread and answered on another, and the
     * connection cannot proceed until it is — which is what a confirmation is.
     */
    private final Object promptLock = new Object();
    private Boolean promptAnswer;

    protected void startApp() {
        if (display != null) {
            return;
        }
        display = Display.getDisplay(this);

        // Seeding costs about a tenth of a second and has to happen before any
        // key material is asked for. Doing it here spends it while the user is
        // still choosing a connection.
        new Thread(new Runnable() {
            public void run() {
                random.seed();
            }
        }).start();

        connections = new ListScreen("ClaudeBerry", new ListScreen.Listener() {
            public void selected(int index) {
                open(index);
            }
        });
        connections.setHint("Menu for New, Edit, Delete, Settings");
        // Defaults differ with and without a touch screen (the key bar)
        Settings.setTouchScreen(connections.hasPointerEvents());
        connections.addCommand(connect);
        connections.addCommand(newConnection);
        connections.addCommand(edit);
        connections.addCommand(delete);
        connections.addCommand(settingsCommand);
        connections.addCommand(about);
        connections.addCommand(quit);
        try {
            settings = settingsStore.load();
        } catch (IOException e) {
            settings = Settings.defaults();
        }
        try {
            shortcuts = shortcutStore.load();
        } catch (IOException e) {
            shortcuts = Shortcuts.defaults();
        }
        connections.setCommandListener(this);

        // A jar built with tools/make_preset.sh carries its own connection.
        // Installed before the list is read, so it is there on first launch.
        Preset preset = null;
        try {
            preset = Preset.load();
            if (preset != null) {
                preset.install(store, hostKeys);
                badge = preset.badge();
                if (preset.voiceLanguages() != null) {
                    voiceLanguages = preset.voiceLanguages();
                }
            }
        } catch (IOException e) {
            preset = null;
        }

        connections.setBanner(version() + "  \u00b7  BlackBerry 9900", badge);
        refreshConnections();
        display.setCurrent(connections);

        // Only on launch: after a disconnect the list is where you stay.
        if (preset != null && preset.autoConnect()) {
            for (int i = 0; i < profiles.length; i++) {
                if (profiles[i].name().equals(preset.profile().name())) {
                    begin(profiles[i]);
                    break;
                }
            }
        }
    }

    protected void pauseApp() {
    }

    protected void destroyApp(boolean unconditional) {
        shutdown();
    }

    private void refreshConnections() {
        try {
            profiles = store.list();
        } catch (IOException e) {
            profiles = new Profile[0];
        }
        String[] names = new String[profiles.length + 1];
        String[] details = new String[profiles.length + 1];
        for (int i = 0; i < profiles.length; i++) {
            names[i] = profiles[i].name();
            details[i] = profiles[i].where(settings.showAddress());
        }
        names[profiles.length] = NEW_CONNECTION;
        details[profiles.length] = "add a server";
        connections.setRows(names, details);
    }

    /** A row of the connection list was chosen. */
    private void open(int index) {
        if (index >= profiles.length) {
            showEditor(null);
        } else {
            begin(profiles[index]);
        }
    }

    /** The profile the list is pointing at, or null for the New entry. */
    private Profile selected() {
        int index = connections.selectedIndex();
        if (index < 0 || index >= profiles.length) {
            return null;
        }
        return profiles[index];
    }

    public void commandAction(Command command, Displayable from) {
        if (command == quit) {
            shutdown();
            notifyDestroyed();
            return;
        }

        if (from == connections) {
            if (command == connect) {
                open(connections.selectedIndex());
                return;
            }
            if (command == newConnection) {
                showEditor(null);
                return;
            }
            if (command == edit) {
                showEditor(selected());
                return;
            }
            if (command == settingsCommand) {
                showSettings();
                return;
            }
            if (command == about) {
                Profile first = profiles.length > 0 ? profiles[0] : null;
                AboutScreen aboutScreen = new AboutScreen(version(), badge,
                    first == null ? "" : first.where(settings.showAddress()),
                    new AboutScreen.Listener() {
                        public void closed() {
                            display.setCurrent(connections);
                        }
                    });
                // Without a Back command the phone's Back key falls to Quit
                aboutScreen.addCommand(back);
                aboutScreen.setCommandListener(this);
                display.setCurrent(aboutScreen);
                return;
            }
            if (command == delete) {
                Profile profile = selected();
                if (profile != null) {
                    try {
                        store.delete(profile.name());
                    } catch (IOException e) {
                        show("Could not delete: " + e.getMessage(),
                            AlertType.ERROR, connections);
                    }
                    refreshConnections();
                }
                return;
            }
        }

        if (command == accept) {
            acceptField();
            return;
        }
        if (command == save) {
            saveEditor();
            return;
        }
        if (command == back && from == canvas) {
            sessionBack();
            return;
        }
        if (from == shortcutsScreen || from == captureScreen) {
            shortcutCommand(command, from);
            return;
        }
        if (command == back && from == settingsScreen) {
            display.setCurrent(connections);
            return;
        }
        if (command == back) {
            // Out of a field goes back to the editor; out of anything else
            // goes back to the list.
            if (editingField >= 0) {
                editingField = -1;
                // Abandons a catalogue fetch that is still waiting on the
                // bridge. Leaving the field is the answer to it.
                catalogueRequest++;
                display.setCurrent(editor);
                return;
            }
            pendingProfile = null;
            refreshConnections();
            display.setCurrent(connections);
            return;
        }
        if (command == go) {
            Profile p = pendingProfile;
            pendingProfile = null;
            if (p != null) {
                // Every field, not just the ones the password prompt is about.
                // Dropping the WebSocket path here made a bridged connection
                // that had no saved password quietly try a plain socket to the
                // bridge instead, and fail as though the server were down.
                start(new Profile(p.name(), p.host(), p.port(), p.user(),
                    entry.getString(), false, p.privateKey(), p.fontSize(),
                    p.webSocketPath(), p.bridgeKey(), p.bridgeTarget()));
            }
            return;
        }

        if (command == acceptKey || command == rejectKey) {
            synchronized (promptLock) {
                promptAnswer = (command == acceptKey) ? Boolean.TRUE : Boolean.FALSE;
                promptLock.notifyAll();
            }
            display.setCurrent(canvas);
            return;
        }

        // The keyboard only exists once a session has attached one, and these
        // commands are in the menu from the moment the screen appears.
        if (command == control) {
            if (keyboard != null) {
                keyboard.armControl();
                canvas.repaint();
            }
            return;
        }
        if (command == escape) {
            if (keyboard != null) {
                keyboard.sendEscape();
            }
            return;
        }
        if (command == pageUp) {
            canvas.pageUp();
            return;
        }
        if (command == pageDown) {
            canvas.pageDown();
            return;
        }
        if (command == keys) {
            canvas.toggleKeyCodes();
            return;
        }
        if (command == fontBigger || command == fontSmaller) {
            changeFont(command == fontBigger ? 1 : -1);
            return;
        }
        if (command == fullScreen) {
            fullScreenOn = !fullScreenOn;
            canvas.setFullScreen(fullScreenOn);
            resizeTerminal();
            return;
        }
        if (command == quickKeys) {
            canvas.togglePanel();
            return;
        }
        if (command == reconnect) {
            reconnectSession();
            return;
        }
        if (command == disconnect) {
            disconnectSession();
        }
    }

    private void reconnectSession() {
        shutdown();
        if (current != null) {
            start(current);
        }
    }

    /**
     * The Back key in a session backs out one step at a time (see
     * TerminalCanvas.back); with nothing left to close, a second press within
     * a few seconds disconnects. tmux keeps the session on the server.
     */
    private void sessionBack() {
        if (canvas.back()) {
            lastBack = 0;
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBack < BACK_AGAIN_MS) {
            lastBack = 0;
            disconnectSession();
            return;
        }
        lastBack = now;
        canvas.flash("Back again to disconnect (tmux keeps running)", BACK_AGAIN_MS);
    }

    private void disconnectSession() {
        shutdown();
        refreshConnections();
        display.setCurrent(connections);
    }

    /** What the key bar and quick panel ask for that is not a key. */
    private void sessionAction(int code) {
        if (code == Keys.ACTION_FONT_UP || code == Keys.ACTION_FONT_DOWN) {
            changeFont(code == Keys.ACTION_FONT_UP ? 1 : -1);
        } else if (code == Keys.ACTION_RECONNECT) {
            reconnectSession();
        } else if (code == Keys.ACTION_DISCONNECT) {
            disconnectSession();
        } else if (code == Keys.ACTION_VOICE) {
            toggleVoice();
        }
    }

    /**
     * Voice input: the first press opens the microphone, the second sends what
     * it heard to the server and types the text at the prompt. It is not
     * entered: what Whisper heard is worth a look before it runs.
     */
    private void toggleVoice() {
        if (transcribing || current == null || canvas == null) {
            return;
        }
        if (!recorder.recording()) {
            // Off the event thread: the permission prompt the first recording
            // raises is shown by the same thread that would be waiting on it.
            new Thread(new Runnable() {
                public void run() {
                    try {
                        recorder.start();
                        canvas.setRecording(true);
                        canvas.setStatus("\u25cf recording - Mic again to send");
                    } catch (IOException e) {
                        canvas.setRecording(false);
                        canvas.setStatus("voice: " + e.getMessage());
                    }
                }
            }).start();
            return;
        }
        final String locator = recorder.locator();
        final String[] type = new String[1];
        final byte[] audio;
        try {
            audio = recorder.stop(type);
        } catch (IOException e) {
            canvas.setRecording(false);
            canvas.setStatus("voice: " + e.getMessage());
            return;
        } finally {
            canvas.setRecording(false);
        }
        transcribing = true;
        canvas.setTranscribing(true);
        canvas.setStatus("voice: connecting...");
        final Profile profile = current;
        new Thread(new Runnable() {
            public void run() {
                try {
                    String text = transcribe(profile, audio, type[0], VoiceFormats.rate(locator));
                    if (text.length() == 0) {
                        canvas.setStatus("voice: nothing heard");
                    } else if (channel != null) {
                        channel.write(Utf8.encode(text));
                        canvas.setStatus("voice: " + text.length() + " characters - check, then Enter");
                    }
                } catch (IOException e) {
                    canvas.setStatus("voice: " + shown(e.getMessage() == null ? e.toString() : e.getMessage()));
                } finally {
                    transcribing = false;
                    canvas.setTranscribing(false);
                }
            }
        }).start();
    }

    /** A size for the status line: "12 KB", or bytes under one. */
    private static String kilobytes(int bytes) {
        return bytes < 1024 ? bytes + " bytes" : (bytes / 1024) + " KB";
    }

    /**
     * Sends a recording to berryssh-transcribe over a connection of its own.
     *
     * A second connection rather than a second channel on the session's: the
     * channel code serves one channel per connection, and a short-lived
     * connection that cannot touch the terminal is the simpler thing to trust.
     * It holds the session's host key to the same standard, without asking: a
     * key that does not match is refused, and one never seen is too.
     */
    private String transcribe(Profile profile, byte[] audio, String type, int rate)
            throws IOException {
        if (profile.usesWebSocket()) {
            throw new IOException("voice needs a direct connection, not a bridge");
        }
        SocketConnection voiceSocket = openSocket(profile.host(), profile.port());
        InputStream voiceIn = null;
        OutputStream voiceOut = null;
        try {
            voiceIn = voiceSocket.openInputStream();
            voiceOut = voiceSocket.openOutputStream();
            Connection voice = new Connection(voiceIn, voiceOut, random);
            HostKey key = voice.handshake();
            if (KnownHosts.check(hostKeys, profile.hostKeyIdentity(), profile.port(), key)
                    != KnownHosts.MATCHED) {
                throw new IOException("the server's key does not match; not sending audio");
            }
            UserAuth auth = new UserAuth(voice, profile.user());
            auth.begin();
            auth.queryMethods();
            boolean in = false;
            if (profile.privateKey().length() > 0) {
                in = auth.publicKey(OpenSshKey.readEd25519Seed(profile.privateKey())).succeeded();
            }
            if (!in && profile.password().length() > 0) {
                in = auth.password(profile.password()).succeeded();
            }
            if (!in) {
                throw new IOException("could not log in for voice");
            }
            canvas.setStatus("voice: sending " + kilobytes(audio.length) + "...");
            Channel job = Channel.openSession(voice);
            job.requestExec("berryssh-transcribe " + safe(type) + " "
                + settings.voiceLanguage(voiceLanguages) + " " + rate);
            for (int at = 0; at < audio.length; at += 8192) {
                job.write(audio, at, Math.min(8192, audio.length - at));
            }
            job.sendEof();
            canvas.setStatus("voice: transcribing...");
            java.io.ByteArrayOutputStream reply = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int n;
            while ((n = job.read(buffer, 0, buffer.length)) >= 0) {
                reply.write(buffer, 0, n);
            }
            try {
                job.close();
            } catch (IOException e) {
                // Already answered; closing politely is a courtesy.
            }
            return VoiceReply.parse(Utf8.decode(reply.toByteArray()));
        } finally {
            closeAll(voiceIn, voiceOut, voiceSocket);
        }
    }

    /** A content type as one shell word, whatever the device reported. */
    private static String safe(String type) {
        if (type == null || type.length() == 0) {
            return "audio/amr";
        }
        char[] out = new char[type.length()];
        for (int i = 0; i < out.length; i++) {
            char c = type.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '/' || c == '-' || c == '.' || c == '+';
            out[i] = ok ? c : '_';
        }
        return new String(out);
    }

    private void showEditor(Profile profile) {
        // A fetch left over from the connection edited before this one is
        // answering a question about a bridge that is no longer on screen.
        catalogueRequest++;
        editingName = profile == null ? null : profile.name();
        editName = profile == null ? "" : profile.name();
        editHost = profile == null ? "" : profile.host();
        editPort = profile == null ? "22" : "" + profile.port();
        editUser = profile == null ? "" : profile.user();
        editPassword = profile == null ? "" : profile.password();
        editSavePassword = profile != null && profile.savePassword();
        editKey = profile == null ? "" : profile.privateKey();
        editFontSize = profile == null ? 0 : profile.fontSize();
        editWsPath = profile == null ? "" : profile.webSocketPath();
        editBridgeKey = profile == null ? "" : profile.bridgeKey();
        editBridgeTarget = profile == null ? "" : profile.bridgeTarget();

        if (editor == null) {
            editor = new ListScreen("Connection", new ListScreen.Listener() {
                public void selected(int index) {
                    editField(index);
                }
            });
            editor.setHint("Menu to save or go back");
            editor.addCommand(save);
            editor.addCommand(back);
            editor.addCommand(quit);
            editor.setCommandListener(this);
        }
        refreshEditor();
        display.setCurrent(editor);
    }

    private void refreshEditor() {
        String[] values = {
            editName,
            editHost,
            editPort,
            editUser,
            // Never the password itself, even hidden behind asterisks whose
            // count would give away its length.
            editPassword.length() > 0 ? "set" : "not set",
            editSavePassword ? "yes  (stored unencrypted)" : "no",
            editKey.length() > 0 ? "set" : "not set  (paste id_ed25519)",
            Profile.SIZE_LABELS[editFontSize],
            editWsPath.length() > 0 ? editWsPath : "not used  (plain socket)",
            // Shown as a state rather than a value, like the password: this one
            // is not secret from the server, but it is what stops a stranger
            // using the bridge, and a screen is a public place.
            editBridgeKey.length() > 0 ? "set" : "not set  (bridge asks for none)",
            editBridgeTarget.length() > 0 ? editBridgeTarget : "ask the bridge"
        };
        String[] names = new String[FIELDS.length];
        for (int i = 0; i < FIELDS.length; i++) {
            names[i] = FIELDS[i];
        }
        editor.setRows(names, values);
    }

    /**
     * Opens a field.
     *
     * Two are a choice rather than a value and just change. One asks the bridge
     * what it will reach, when there is enough to ask with. The rest are typed.
     */
    private void editField(int index) {
        if (index == FIELD_SAVE_PASSWORD) {
            editSavePassword = !editSavePassword;
            refreshEditor();
            return;
        }
        if (index == FIELD_TERMINAL_SIZE) {
            editFontSize = (editFontSize + 1) % Profile.SIZE_LABELS.length;
            refreshEditor();
            return;
        }
        if (index == FIELD_BRIDGE_TARGET && canAskBridge()) {
            askBridgeForTargets();
            return;
        }
        openTextBox(index);
    }

    /**
     * Hands a field to TextBox, which is the platform's own full-screen editor.
     * It knows this keyboard, its input modes and its capitalisation rules, and
     * reimplementing that on a canvas would be worse in every way that matters.
     */
    private void openTextBox(int index) {
        editingField = index;
        String value;
        int size;
        int constraints;
        switch (index) {
            case 0: value = editName; size = 32; constraints = TextField.ANY; break;
            // URL and EMAILADDR put the device into an input mode that does not
            // capitalise the first letter. ANY does, which made every host and
            // user name need correcting by hand.
            case 1: value = editHost; size = 64;
                    constraints = TextField.URL | TextField.NON_PREDICTIVE; break;
            case 2: value = editPort; size = 5; constraints = TextField.NUMERIC; break;
            case 3: value = editUser; size = 32;
                    constraints = TextField.EMAILADDR | TextField.NON_PREDICTIVE; break;
            case 4: value = editPassword; size = 64; constraints = TextField.PASSWORD; break;
            case FIELD_WEBSOCKET_PATH: value = editWsPath; size = 128;
                    constraints = TextField.URL | TextField.NON_PREDICTIVE; break;
            // Visible while it is typed, unlike the password. It is a long
            // passphrase going into a phone keyboard, and one typed blind is
            // one that gets a character wrong and cannot be found by looking.
            // NON_PREDICTIVE still matters: without it the device's dictionary
            // would learn the secret and offer it back in other applications.
            case FIELD_BRIDGE_KEY: value = editBridgeKey; size = 128;
                    constraints = TextField.ANY | TextField.NON_PREDICTIVE; break;
            case FIELD_BRIDGE_TARGET: value = editBridgeTarget; size = 64;
                    constraints = TextField.ANY | TextField.NON_PREDICTIVE; break;
            default: value = editKey; size = 2048; constraints = TextField.ANY; break;
        }

        entry = new TextBox(FIELDS[index], value, size, constraints);
        entry.addCommand(accept);
        entry.addCommand(back);
        entry.setCommandListener(this);
        display.setCurrent(entry);
    }

    private boolean canAskBridge() {
        return editHost.length() > 0 && editWsPath.length() > 0
            && editBridgeKey.length() > 0;
    }

    /**
     * Fetches the bridge's catalogue and offers it as a list.
     *
     * The point of the catalogue is that nobody has to know an address: the
     * bridge names what it will reach and this shows the names. When it cannot
     * be reached the field still has to be usable, so the failure lands on a
     * text box rather than on a dead end — someone who already knows the name
     * should not be stopped by a bridge that is briefly down.
     */
    private void askBridgeForTargets() {
        final String host = editHost;
        final int port = parsePort(editPort);
        final String path = editWsPath;
        final String key = editBridgeKey;

        // Both this and the list it becomes are ways of filling in one field,
        // so Back out of either belongs in the editor rather than at the
        // connection list, which would throw away everything typed so far.
        editingField = FIELD_BRIDGE_TARGET;
        final int generation = ++catalogueRequest;

        Form waiting = new Form("Bridge");
        waiting.append("Asking " + host + " what it will reach...");
        waiting.addCommand(back);
        waiting.setCommandListener(this);
        display.setCurrent(waiting);

        // Off the event thread: opening a socket on this device can block for
        // seconds while the radio comes up, and a blocked event thread is a
        // frozen screen.
        new Thread(new Runnable() {
            public void run() {
                try {
                    String[] names = fetchTargets(host, port, path, key);
                    // Checked after the network, not before it: the seconds
                    // spent waiting are exactly when someone gives up and
                    // presses Back, and answering then would drag them to a
                    // screen they had already left.
                    if (generation != catalogueRequest) {
                        return;
                    }
                    if (names.length == 0) {
                        show("The bridge authenticated but offers no targets."
                            + " Its config has none.", AlertType.WARNING, editor);
                        return;
                    }
                    offerTargets(names);
                } catch (IOException e) {
                    if (generation != catalogueRequest) {
                        return;
                    }
                    show("Could not ask the bridge: " + e.getMessage(),
                        AlertType.WARNING, textBoxFor(FIELD_BRIDGE_TARGET));
                }
            }
        }).start();
    }

    private String[] fetchTargets(String host, int port, String path, String key)
            throws IOException {
        random.seed();
        SocketConnection probe = openSocket(host, port);
        try {
            WebSocket ws = WebSocket.connect(probe.openInputStream(),
                probe.openOutputStream(), host + ":" + port, path, random);
            return BridgeAuth.authenticate(ws.inputStream(), ws.outputStream(), key);
        } finally {
            // Asked and answered; the session opens its own connection. Leaving
            // this one attached would hold a thread on the bridge for nothing.
            try {
                probe.close();
            } catch (IOException e) {
                // Closing a probe that already failed is not worth reporting.
            }
        }
    }

    private void offerTargets(String[] names) {
        offeredTargets = names;
        if (targetPicker == null) {
            targetPicker = new ListScreen("Bridge target", new ListScreen.Listener() {
                public void selected(int index) {
                    if (index >= 0 && index < offeredTargets.length) {
                        editBridgeTarget = offeredTargets[index];
                        editingField = -1;
                        refreshEditor();
                        display.setCurrent(editor);
                    }
                }
            });
            targetPicker.setHint("Menu to go back");
            targetPicker.addCommand(back);
            targetPicker.addCommand(quit);
            targetPicker.setCommandListener(this);
        }
        String[] details = new String[names.length];
        for (int i = 0; i < names.length; i++) {
            // The bridge deliberately does not say where a name goes, so there
            // is nothing truthful to put here but the fact that it will go.
            details[i] = "reachable through the bridge";
        }
        targetPicker.setRows(names, details);
        display.setCurrent(targetPicker);
    }

    /** The text box a field would open, without showing it. */
    private TextBox textBoxFor(int index) {
        editingField = index;
        entry = new TextBox(FIELDS[index], index == FIELD_BRIDGE_TARGET
            ? editBridgeTarget : "", 64,
            TextField.ANY | TextField.NON_PREDICTIVE);
        entry.addCommand(accept);
        entry.addCommand(back);
        entry.setCommandListener(this);
        return entry;
    }

    private void acceptField() {
        String value = entry.getString();
        switch (editingField) {
            case 0: editName = value.trim(); break;
            case 1: editHost = value.trim(); break;
            case 2: editPort = value.trim(); break;
            case 3: editUser = value.trim(); break;
            case 4: editPassword = value; break;
            case FIELD_WEBSOCKET_PATH: editWsPath = value.trim(); break;
            case FIELD_BRIDGE_KEY: editBridgeKey = value.trim(); break;
            case FIELD_BRIDGE_TARGET: editBridgeTarget = value.trim(); break;
            default: editKey = value.trim(); break;
        }
        editingField = -1;
        refreshEditor();
        display.setCurrent(editor);
    }

    private void saveEditor() {
        if (editHost.length() == 0 || editUser.length() == 0) {
            show("A host and a user are needed.", AlertType.WARNING, editor);
            return;
        }
        String name = editName.length() == 0 ? editHost : editName;

        // Checked here rather than at connect time: a key that will not parse
        // should be rejected while the person who pasted it is still looking at
        // it, not three screens later against a server.
        if (editKey.length() > 0) {
            try {
                OpenSshKey.readEd25519Seed(editKey);
            } catch (IOException e) {
                show("That key cannot be read: " + e.getMessage(),
                    AlertType.WARNING, editor);
                return;
            }
        }

        // Caught here rather than at connect time, for the same reason the key
        // is: a setting that cannot work should be refused while the person who
        // typed it is still looking at it.
        if (editBridgeKey.length() > 0 && editWsPath.length() == 0) {
            show("A bridge key needs a WebSocket path — that is how the bridge"
                + " is reached.", AlertType.WARNING, editor);
            return;
        }
        if (editBridgeKey.length() > 0 && editBridgeTarget.length() == 0) {
            show("Choose a bridge target. Open that field and it will ask the"
                + " bridge which ones it has.", AlertType.WARNING, editor);
            return;
        }
        if (editBridgeTarget.length() > 0 && !BridgeAuth.isName(editBridgeTarget)) {
            show("\"" + editBridgeTarget + "\" is not a target name: letters,"
                + " digits, dot, dash and underscore only.", AlertType.WARNING, editor);
            return;
        }

        Profile profile = new Profile(name, editHost, parsePort(editPort), editUser,
            editPassword, editSavePassword, editKey, editFontSize, editWsPath,
            editBridgeKey, editBridgeTarget);
        try {
            // Renaming replaces rather than duplicating.
            if (editingName != null && !editingName.equals(name)) {
                store.delete(editingName);
            }
            store.save(profile);
        } catch (IOException e) {
            show("Could not save: " + e.getMessage(), AlertType.ERROR, editor);
            return;
        }
        refreshConnections();
        display.setCurrent(connections);
    }

    /** Connects, asking for the password first when none was saved. */
    private void begin(Profile profile) {
        if (profile.privateKey().length() > 0
                || (profile.savePassword() && profile.password().length() > 0)) {
            start(profile);
            return;
        }
        pendingProfile = profile;
        entry = new TextBox(profile.where(settings.showAddress()), "", 64,
            TextField.PASSWORD);
        entry.addCommand(go);
        entry.addCommand(back);
        entry.setCommandListener(this);
        display.setCurrent(entry);
    }

    private void start(final Profile profile) {
        current = profile;

        BitmapFont font;
        try {
            font = loadFont(settings.fontFor(profile));
        } catch (IOException e) {
            show("The font atlas is missing: " + e.getMessage(),
                AlertType.ERROR, connections);
            return;
        }

        canvas = new TerminalCanvas(font, settings.theme());
        canvas.setSmoothScroll(settings.smoothScroll());
        canvas.setKeyBar(settings.keyBar());
        canvas.setBadge(badge);
        canvas.setShortcuts(shortcuts);
        canvas.setListener(new TerminalCanvas.Listener() {
            public void action(int code) {
                sessionAction(code);
            }
        });
        // A lean menu: Esc, Ctrl, paging, fonts, tmux and reconnect are all in
        // the quick actions panel, so not repeated here; Disconnect stays
        canvas.addCommand(quickKeys);
        canvas.addCommand(fullScreen);
        canvas.addCommand(keys);
        canvas.addCommand(disconnect);
        // Back steps out of the panel, Ctrl, scrollback and the bar highlight,
        // then disconnects. Quit is left to the list: given an EXIT command
        // here, the phone's Back key quit the whole app.
        canvas.addCommand(back);
        canvas.setCommandListener(this);
        canvas.setStatus("connecting to " + profile.shownHost(settings.showAddress()) + "...");
        display.setCurrent(canvas);

        // Networking must not run on the event thread: on this platform the
        // first socket open can block for seconds while the radio comes up, and
        // a blocked event thread is a frozen screen.
        running = true;
        new Thread(new Runnable() {
            public void run() {
                runSession(profile);
            }
        }).start();
    }

    private void runSession(Profile profile) {
        String host = profile.host();
        int port = profile.port();
        try {
            random.seed();

            socket = openSocket(host, port);
            InputStream in = socket.openInputStream();
            OutputStream out = socket.openOutputStream();
            socketIn = in;
            socketOut = out;

            // When a path is set the socket is only carrying HTTP, and what
            // SSH actually runs on is the WebSocket inside it. Connection
            // cannot tell the difference, which is the point of it taking
            // streams rather than a socket.
            if (profile.usesWebSocket()) {
                canvas.setStatus("upgrading to a WebSocket...");
                WebSocket ws = WebSocket.connect(in, out, host + ":" + port,
                    profile.webSocketPath(), random);
                in = ws.inputStream();
                out = ws.outputStream();

                // The bridge decides whether this connection goes anywhere at
                // all, and to which of its machines. Only then is there a
                // stream for SSH — which still cannot tell any of this happened.
                if (profile.authenticatesToBridge()) {
                    canvas.setStatus("authenticating to the bridge...");
                    BridgeAuth.authenticate(in, out, profile.bridgeKey());
                    canvas.setStatus("opening " + profile.bridgeTarget() + "...");
                    BridgeAuth.open(in, out, profile.bridgeTarget());
                }
            }

            Connection open = new Connection(in, out, random);
            connection = open;
            HostKey key = open.handshake();

            // Not the host: through a bridge that is the relay, and every
            // machine behind one would share a record. See Profile.
            String identity = profile.hostKeyIdentity();

            int trust = KnownHosts.check(hostKeys, identity, port, key);
            if (trust == KnownHosts.CHANGED) {
                // Not a question. See KnownHosts for why there is no way past
                // this short of forgetting the host deliberately.
                fail(KnownHosts.mismatchWarning(identity, port, key));
                return;
            }
            if (trust == KnownHosts.UNKNOWN) {
                // Trust on first use means the user does the trusting. Showing
                // the fingerprint and carrying on regardless is trust without
                // use: a machine in the path on this first connection would be
                // accepted silently, and its key stored — so every later
                // connection to the real server would raise a mismatch and the
                // impostor would be the one that looked legitimate.
                if (!ask("Unknown host",
                        KnownHosts.firstContactPrompt(identity, port, key))) {
                    fail("Host key rejected. Nothing was stored.");
                    return;
                }
                KnownHosts.accept(hostKeys, identity, port, key);
            }

            UserAuth auth = new UserAuth(open, profile.user());
            auth.begin();
            auth.queryMethods();

            // The key first when there is one, and the password as a fallback:
            // a key that the server has not been given is a failed attempt, not
            // a reason to give up on a connection the user can still make.
            boolean authenticated = false;
            if (profile.privateKey().length() > 0) {
                canvas.setStatus("authenticating with the key...");
                authenticated = auth.publicKey(
                    OpenSshKey.readEd25519Seed(profile.privateKey())).succeeded();
            }
            if (!authenticated && profile.password().length() > 0) {
                canvas.setStatus("authenticating with the password...");
                authenticated = auth.password(profile.password()).succeeded();
            }
            if (!authenticated) {
                fail("Authentication failed.");
                return;
            }

            // A banner is where a server says the password expires next week,
            // which environment you have landed on, or whatever notice it is
            // obliged to show before a session opens. It was already being
            // read and then dropped. Shown after authentication rather than as
            // it arrives, so it does not interrupt a password prompt, and with
            // the canvas as what follows so the session continues behind it.
            String banner = auth.banner();
            if (banner != null && banner.trim().length() > 0) {
                show(banner.trim(), AlertType.INFO, canvas);
            }

            final Channel session = Channel.openSession(open);
            channel = session;

            // The canvas has to be on screen before its size means anything:
            // setCurrent is asynchronous and full-screen mode only applies once
            // it is shown. Asking too early returns a zero height, and the
            // terminal is then told it has no rows.
            canvas.awaitShown(5000);
            int columns = canvas.columns();
            int rows = canvas.rows();
            terminal = new VT320(columns, rows) {
                public void sendData(byte[] b, int offset, int length) throws IOException {
                    session.write(b, offset, length);
                }

                public void beep() {
                }

                public void resize() {
                }
            };
            // The constructor sizes the buffer to the screen, so without this
            // there is no scrollback at all and paging up would show the screen
            // that is already there.
            terminal.setScrollbackBufferSize(SCROLLBACK_LINES);
            keyboard = new Keyboard(terminal);
            canvas.attach(terminal, keyboard);
            canvas.setStatus(profile.where(settings.showAddress()) + "  " + columns + "x" + rows);

            session.requestPty(settings.terminalType(), columns, rows);
            if (settings.tmux()) {
                session.requestExec(Settings.TMUX_COMMAND);
            } else {
                session.requestShell();
            }
            keepAlive(open);

            byte[] buffer = new byte[4096];
            int carried = 0;
            while (running) {
                int n = session.read(buffer, carried, buffer.length - carried);
                if (n < 0) {
                    break;
                }
                // A character split across two reads waits for its other half.
                int total = carried + n;
                int complete = Utf8.completeLength(buffer, 0, total);
                // The painter reads this buffer from the event thread while
                // this thread writes it. VT320 publishes a mutex for exactly
                // that, and using it is the difference between a redraw during
                // a scroll and an index off the end of an array being resized.
                synchronized (terminal.getTermBufferMutex()) {
                    terminal.putString(Utf8.decode(buffer, 0, complete));
                }
                carried = total - complete;
                System.arraycopy(buffer, complete, buffer, 0, carried);
                canvas.repaint();
            }
            canvas.setStatus("disconnected");
        } catch (IOException e) {
            fail(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            closeQuietly();
        }
    }

    /**
     * Opens a socket, trying each transport this device might mean by one.
     *
     * A plain `socket://host:port` is ambiguous on BlackBerry: the OS chooses a
     * transport, and the default is the carrier's. On a handset in this decade
     * that route is gone — BIS was switched off, and MDS needs an enterprise
     * server — so the connection has to say Wi-Fi explicitly. The suffixes are
     * URL parameters rather than an API, so they cost nothing in signing terms.
     */
    private SocketConnection openSocket(String host, int port) throws IOException {
        String address = "socket://" + host + ":" + port;
        String[] transports = {
            ";deviceside=true;interface=wifi",   // direct TCP over Wi-Fi
            ";deviceside=true",                  // direct TCP, whatever interface
            ""                                   // whatever the OS defaults to
        };

        IOException last = null;
        for (int i = 0; i < transports.length; i++) {
            try {
                status("connecting" + transports[i]);
                SocketConnection open = (SocketConnection)
                    Connector.open(address + transports[i], Connector.READ_WRITE);
                status("connected" + transports[i]);
                return open;
            } catch (IOException e) {
                last = e;
            }
        }
        throw new IOException("no transport reached " + host + ":" + port
            + " (last error: " + (last == null ? "none" : last.getMessage()) + ")");
    }

    /**
     * Says what is happening, when there is somewhere to say it.
     *
     * {@link #openSocket} is used from the editor as well as from a session,
     * and there is no terminal to write on while a connection is only being
     * asked what it will reach.
     */
    private void status(String message) {
        if (canvas != null) {
            canvas.setStatus(message);
        }
    }

    /**
     * Puts a question to the user and blocks until it is answered.
     *
     * Called from the session thread, never the event thread — waiting on the
     * event thread would deadlock against the very screen being waited for.
     */
    private boolean ask(String title, String text) {
        Form prompt = new Form(title);
        prompt.append(text);
        prompt.addCommand(acceptKey);
        prompt.addCommand(rejectKey);
        prompt.setCommandListener(this);

        synchronized (promptLock) {
            promptAnswer = null;
            display.setCurrent(prompt);
            while (promptAnswer == null) {
                try {
                    promptLock.wait();
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return promptAnswer.booleanValue();
        }
    }

    /**
     * Reports a fault, unless we caused it.
     *
     * Disconnecting closes the socket under a reader that is blocked on it, so
     * the read fails by design. Showing that as an error would put a warning in
     * front of a user who just chose to leave.
     */
    private void fail(final String message) {
        if (!running) {
            return;
        }
        canvas.setStatus("");
        show(shown(message), AlertType.ERROR, connections);
    }

    /**
     * Errors quote the address ("no transport reached ..."); with the address
     * hidden, the connection's name stands in for it there too.
     */
    private String shown(String message) {
        Profile profile = current;
        return profile == null || settings.showAddress() ? message : profile.conceal(message);
    }

    private void show(String message, AlertType type, Displayable next) {
        Alert alert = new Alert("ClaudeBerry", message, null, type);
        alert.setTimeout(Alert.FOREVER);
        display.setCurrent(alert, next);
    }

    /**
     * Re-agrees the terminal size after the screen changes shape.
     *
     * Both halves are needed: the emulator has to rewrap its buffer, and the
     * server has to be told, or a full-screen program keeps drawing to the old
     * dimensions and the display tears.
     */
    /**
     * Something on the wire every half minute, so a carrier's NAT does not
     * forget an idle session. Mobile networks drop quiet TCP connections after
     * a few minutes, and the first anyone hears of it is a key that goes
     * nowhere. IGNORE is the message SSH has for exactly this.
     */
    private void keepAlive(final Connection open) {
        new Thread(new Runnable() {
            public void run() {
                byte[] ping = { (byte) Message.IGNORE, 0, 0, 0, 0 };
                while (running && connection == open) {
                    try {
                        Thread.sleep(30000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!running || connection != open) {
                        return;
                    }
                    try {
                        open.transport().writePacket(ping);
                    } catch (IOException e) {
                        // The session loop sees the same failure and says so.
                        return;
                    }
                }
            }
        }).start();
    }

    private String version() {
        String v = getAppProperty("MIDlet-Version");
        return v == null ? "" : "v" + v;
    }

    private static BitmapFont loadFont(int index) throws IOException {
        return BitmapFont.load("/fonts/mono" + Profile.CELL_WIDTHS[index] + "x"
            + Profile.CELL_HEIGHTS[index] + ".png",
            Profile.CELL_WIDTHS[index], Profile.CELL_HEIGHTS[index]);
    }

    /**
     * One size up or down, in the running session, and remembered: in the
     * settings when they fix the size for every connection, otherwise in this
     * connection.
     */
    private void changeFont(int direction) {
        if (current == null || canvas == null) {
            return;
        }
        int from = settings.fontFor(current);
        int to = Settings.stepFont(from, direction);
        if (to == from) {
            canvas.setStatus(direction > 0 ? "largest size" : "smallest size");
            return;
        }
        try {
            canvas.setFont(loadFont(to));
        } catch (IOException e) {
            canvas.setStatus("no font: " + e.getMessage());
            return;
        }
        Profile p = current;
        current = new Profile(p.name(), p.host(), p.port(), p.user(), p.password(),
            p.savePassword(), p.privateKey(), to, p.webSocketPath(), p.bridgeKey(),
            p.bridgeTarget());
        try {
            if (settings.fontSize() >= 0) {
                settings = settings.withFontSize(to);
                settingsStore.save(settings);
            } else {
                store.save(current);
            }
        } catch (IOException e) {
            // The session has the new size either way; only the next one
            // would not.
        }
        resizeTerminal();
    }

    private static final String[] SETTING_ROWS = {
        "Theme", "Text colour", "Background", "Font size", "Terminal type",
        "Smooth scroll", "Key bar", "Session", "Voice language", "Server address", "Key shortcuts" };

    private void showSettings() {
        if (settingsScreen == null) {
            settingsScreen = new ListScreen("Settings", new ListScreen.Listener() {
                public void selected(int index) {
                    cycleSetting(index);
                }
            });
            settingsScreen.setHint("Click a row to change it");
            settingsScreen.addCommand(back);
            settingsScreen.setCommandListener(this);
        }
        refreshSettings();
        display.setCurrent(settingsScreen);
    }

    private void refreshSettings() {
        String size = settings.fontSize() < 0
            ? "Per connection"
            : Profile.CELL_WIDTHS[settings.fontSize()] + "x"
                + Profile.CELL_HEIGHTS[settings.fontSize()];
        String[] details = {
            Theme.ALL[settings.themeIndex()].name(),
            Settings.TEXT_NAMES[settings.textIndex()],
            Settings.BACKGROUND_NAMES[settings.backgroundIndex()],
            size,
            settings.terminalType(),
            settings.smoothScroll() ? "On" : "Off",
            settings.keyBar() ? "On" : "Off",
            settings.tmux() ? "tmux (reconnects to the same one)" : "Plain shell",
            Settings.voiceName(settings.voiceLanguage(voiceLanguages)),
            settings.showAddress() ? "Shown" : "Hidden, name only",
            shortcuts.count() + " set: click to change"
        };
        settingsScreen.setRows(SETTING_ROWS, details);
    }

    /** Steps a row to its next value, wrapping, and saves at once. */
    private void cycleSetting(int index) {
        if (index == 10) {
            showShortcuts();
            return;
        }
        if (index == 0) {
            settings = settings.withTheme((settings.themeIndex() + 1) % Theme.ALL.length);
        } else if (index == 1) {
            settings = settings.withText((settings.textIndex() + 1) % Settings.TEXT_COLOURS.length);
        } else if (index == 2) {
            settings = settings.withBackground(
                (settings.backgroundIndex() + 1) % Settings.BACKGROUND_COLOURS.length);
        } else if (index == 3) {
            // Per connection, then each size from smallest to largest.
            int at = -1;
            for (int i = 0; i < Settings.SIZE_ORDER.length; i++) {
                if (Settings.SIZE_ORDER[i] == settings.fontSize()) {
                    at = i;
                }
            }
            int next = at + 1;
            settings = settings.withFontSize(
                next >= Settings.SIZE_ORDER.length ? -1 : Settings.SIZE_ORDER[next]);
        } else if (index == 4) {
            settings = settings.withTerminalType(
                (settings.terminalTypeIndex() + 1) % Settings.TERMINAL_TYPES.length);
        } else if (index == 5) {
            settings = settings.withSmoothScroll(!settings.smoothScroll());
        } else if (index == 6) {
            settings = settings.withKeyBar(!settings.keyBar());
        } else if (index == 7) {
            settings = settings.withTmux(!settings.tmux());
        } else if (index == 8) {
            settings = settings.withVoice((settings.voiceIndex() + 1) % voiceLanguages.length);
        } else if (index == 9) {
            settings = settings.withShowAddress(!settings.showAddress());
            refreshConnections();
        }
        try {
            settingsStore.save(settings);
        } catch (IOException e) {
            show("Could not save settings: " + e.getMessage(), AlertType.ERROR, settingsScreen);
        }
        refreshSettings();
    }

    /** Settings > Key shortcuts: every action, and the key bound to it. */
    private void showShortcuts() {
        if (shortcutsScreen == null) {
            shortcutsScreen = new ListScreen("Key shortcuts", new ListScreen.Listener() {
                public void selected(int index) {
                    captureShortcut(index);
                }
            });
            shortcutsScreen.setHint("Click to set a key; Menu to clear");
            shortcutsScreen.addCommand(clearShortcut);
            shortcutsScreen.addCommand(resetShortcuts);
            shortcutsScreen.addCommand(back);
            shortcutsScreen.setCommandListener(this);
        }
        refreshShortcuts();
        display.setCurrent(shortcutsScreen);
    }

    private void refreshShortcuts() {
        String[] names = new String[Shortcuts.ACTIONS.length];
        String[] keysNamed = new String[Shortcuts.ACTIONS.length];
        for (int i = 0; i < names.length; i++) {
            names[i] = Shortcuts.ACTIONS[i].label;
            keysNamed[i] = Shortcuts.keyName(shortcuts.keyFor(i));
        }
        shortcutsScreen.setRows(names, keysNamed);
    }

    // Waits for the key to bind to an action; keys that type or move are refused
    private void captureShortcut(final int action) {
        captureScreen = new KeyCaptureScreen(Shortcuts.ACTIONS[action].label,
            new KeyCaptureScreen.Listener() {
                public void pressed(int keyCode, int gameAction) {
                    int code = Shortcuts.codeFor(keyCode, gameAction);
                    if (code == 0) {
                        captureScreen.setNote("That key types or moves (" + keyCode + "); try another");
                        return;
                    }
                    shortcuts.bind(action, code);
                    saveShortcuts();
                    showShortcuts();
                }
            });
        captureScreen.addCommand(back);
        captureScreen.setCommandListener(this);
        display.setCurrent(captureScreen);
    }

    // Back, Clear and Defaults on the shortcut screens
    private void shortcutCommand(Command command, Displayable from) {
        if (command == back) {
            if (from == captureScreen) {
                showShortcuts();
            }
            else {
                showSettings();
            }
            return;
        }
        if (command == clearShortcut) {
            shortcuts.clear(shortcutsScreen.selectedIndex());
        }
        else if (command == resetShortcuts) {
            shortcuts.reset();
        }
        else {
            return;
        }
        saveShortcuts();
        refreshShortcuts();
    }

    private void saveShortcuts() {
        try {
            shortcutStore.save(shortcuts);
        } catch (IOException e) {
            show("Could not save shortcuts: " + e.getMessage(), AlertType.ERROR, shortcutsScreen);
        }
    }

    private void resizeTerminal() {
        if (terminal == null || channel == null) {
            return;
        }
        int columns = canvas.columns();
        int rows = canvas.rows();
        synchronized (terminal.getTermBufferMutex()) {
            terminal.setScreenSize(columns, rows, true);
        }
        try {
            channel.windowChange(columns, rows);
        } catch (IOException e) {
            // The session is already in trouble if this fails; the read loop
            // will surface it with a better message than this could.
        }
        canvas.setStatus(columns + "x" + rows);
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text.trim());
            return port > 0 && port < 65536 ? port : 22;
        } catch (NumberFormatException e) {
            return 22;
        }
    }

    private void shutdown() {
        running = false;
        sayGoodbye();
        closeQuietly();
    }

    /**
     * Sends SSH_MSG_DISCONNECT before dropping the socket, RFC 4253 section
     * 11.1. Without it the server cannot tell a user who chose to leave from a
     * handset that fell off the network, and logs the second.
     *
     * On its own thread, with a bounded wait, because this runs on the event
     * thread and neither half of the write is guaranteed to return. writePacket
     * takes the send lock, which a rekey can be holding while blocked on a
     * read, and the write itself goes to a socket that may already be gone.
     * Waiting forever on a courtesy would trade a tidy server log for an
     * application that cannot be closed.
     *
     * CLDC's Thread has join() but not join(long), so the bound comes from
     * Object.wait — with a flag, because a thread that finishes before the wait
     * begins would otherwise notify nobody and cost the full timeout.
     */
    private void sayGoodbye() {
        final Connection open = connection;
        connection = null;
        if (open == null) {
            return;
        }

        final boolean[] finished = new boolean[1];
        new Thread(new Runnable() {
            public void run() {
                try {
                    open.transport().writeDisconnect(
                        Transport.DISCONNECT_BY_APPLICATION, "disconnected by the user");
                } catch (Exception e) {
                    // Going anyway. A failure here means the connection was
                    // already gone, which is the case this is trying to be
                    // polite about — reporting it would be absurd.
                }
                synchronized (finished) {
                    finished[0] = true;
                    finished.notifyAll();
                }
            }
        }).start();

        synchronized (finished) {
            if (!finished[0]) {
                try {
                    finished.wait(GOODBYE_TIMEOUT_MS);
                } catch (InterruptedException e) {
                    // Then we leave without it.
                }
            }
        }
    }

    private void closeQuietly() {
        try {
            if (channel != null) {
                channel.close();
            }
        } catch (IOException e) {
            // Going anyway.
        }
        closeAll(socketIn, socketOut, socket);
        channel = null;
        socket = null;
        socketIn = null;
        socketOut = null;
    }

    /** Streams first, then the connection: all three, whatever fails. */
    private static void closeAll(InputStream in, OutputStream out, SocketConnection connection) {
        try {
            if (in != null) {
                in.close();
            }
        } catch (IOException e) {
            // Going anyway.
        }
        try {
            if (out != null) {
                out.close();
            }
        } catch (IOException e) {
            // Going anyway.
        }
        try {
            if (connection != null) {
                connection.close();
            }
        } catch (IOException e) {
            // Going anyway.
        }
    }
}
