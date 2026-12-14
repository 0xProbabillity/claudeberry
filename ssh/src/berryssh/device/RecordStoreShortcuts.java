package berryssh.device;

import java.io.IOException;

import javax.microedition.rms.RecordEnumeration;
import javax.microedition.rms.RecordStore;
import javax.microedition.rms.RecordStoreException;

import berryssh.protocol.SshException;

/**
 * Key shortcuts in RMS: one record, replaced on every save. Kept apart from
 * the settings record so neither format has to change for the other.
 * An unreadable record gives the defaults, as with the settings.
 *
 * Written for -source 1.3: no generics, no enhanced for, no StringBuilder.
 */
public final class RecordStoreShortcuts {

    private static final String STORE_NAME = "claudeberry_shortcuts";

    public Shortcuts load() throws IOException {
        RecordStore store = open();
        try {
            RecordEnumeration records = store.enumerateRecords(null, null, false);
            if (records.hasNextElement()) {
                try {
                    return Shortcuts.decode(records.nextRecord());
                } catch (IOException e) {
                    return Shortcuts.defaults();
                }
            }
            return Shortcuts.defaults();
        } catch (RecordStoreException e) {
            throw new SshException("could not read shortcuts: " + e.getMessage());
        } finally {
            close(store);
        }
    }

    public void save(Shortcuts shortcuts) throws IOException {
        RecordStore store = open();
        try {
            RecordEnumeration records = store.enumerateRecords(null, null, false);
            while (records.hasNextElement()) {
                store.deleteRecord(records.nextRecordId());
            }
            byte[] record = shortcuts.encode();
            store.addRecord(record, 0, record.length);
        } catch (RecordStoreException e) {
            throw new SshException("could not save shortcuts: " + e.getMessage());
        } finally {
            close(store);
        }
    }

    private static RecordStore open() throws IOException {
        try {
            return RecordStore.openRecordStore(STORE_NAME, true);
        } catch (RecordStoreException e) {
            throw new SshException("could not open shortcuts: " + e.getMessage());
        }
    }

    private static void close(RecordStore store) {
        try {
            store.closeRecordStore();
        } catch (RecordStoreException e) {
            // Already written
        }
    }
}
