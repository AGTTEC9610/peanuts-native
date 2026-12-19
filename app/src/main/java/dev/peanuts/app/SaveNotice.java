package dev.peanuts.app;

/**
 * The in-game notice for a save not written (app/README.md, In-game notices; pure Java: packer/tests/test_android_savenotice.py runs it on the JVM). When a save
 * commit is refused or a save mounts read-only (hle_fs.c front_save_failed; a full storage, a folder the app may not write), the host tells the launcher once a run
 * with the errno (front_android.c, nxlaunch.c) and GameActivity shows this text. The last committed save is unchanged in every case.
 */
final class SaveNotice {
    private SaveNotice() {}

    /** The notice for errno err */
    static String text(int err) {
        switch (err) {
            case 28: case 122:   // ENOSPC, EDQUOT
                return "Peanuts could not save: the phone's storage is full. Free some storage space; your last save is kept.";
            case 1: case 13:     // EPERM, EACCES
                return "Peanuts could not save: Peanuts is not allowed to write to the save folder. Your last save is kept.";
            case 30:             // EROFS
                return "Peanuts could not save: the storage is read-only. Your last save is kept.";
            default:
                return "Peanuts could not save: a storage error (errno " + err + "). Your last save is kept.";
        }
    }
}
