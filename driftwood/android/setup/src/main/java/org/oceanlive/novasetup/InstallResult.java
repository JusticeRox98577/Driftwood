package org.oceanlive.novasetup;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Android's answer to the install: shows its confirm screen when asked, then the result on the Setup screen. */
public class InstallResult extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            SetupActivity.confirm = confirm;   // shown again if the owner leaves it without answering
            if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        SetupActivity s = SetupActivity.shown;
        if (s != null) s.result(i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), code, String.valueOf(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
    }
}
