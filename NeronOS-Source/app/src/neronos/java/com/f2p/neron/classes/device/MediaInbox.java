package com.f2p.neron.classes.device;

import android.content.Context;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.IOException;

/** Reserve the receiving inode as the app UID. Files created by adb shell can be unreadable. */
final class MediaInbox {
    static File path(Context app) throws IOException {
        File dir = app.getExternalFilesDir(null);
        if (dir == null) throw new IOException();
        return new File(dir, MediaPack.SLOT + ".usb");
    }

    static File reserve(Context app) throws Exception {
        File slot = path(app);
        slot.createNewFile(); // O_EXCL: never truncate or replace an in-progress transfer.
        var stat = Os.lstat(slot.getPath());
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1 || stat.st_uid != android.os.Process.myUid()) {
            throw new IOException("invalid receiving slot");
        }
        return slot;
    }
}
