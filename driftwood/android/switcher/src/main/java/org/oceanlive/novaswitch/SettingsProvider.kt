package org.oceanlive.novaswitch

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import org.oceanlive.novaswitch.logic.CallerCheck
import org.oceanlive.novaswitch.logic.Flow

/**
 * Hands the carried-over settings to public Nova, once. Only call("get") answers, and only to the app
 * org.oceanlive.nova signed with Ocean Live's release key (uid -> package -> certificate, checked here, not by
 * package name). query/insert/update/delete/openFile all refuse.
 *
 * Public Nova, on its first start: first check this provider belongs to org.oceanlive.novaswitch signed with the
 * same release key (PackageManager.resolveContentProvider), then
 *   contentResolver.call(Uri.parse("content://org.oceanlive.novaswitch.settings"), "get", null, null)
 * and read "json" (format: logic/SettingsFilter.kt) from the answer. A null answer means: nothing to take.
 */
class SettingsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_GET) return null
        val c = context ?: return null
        val uid = Binder.getCallingUid()
        val store = Store(c)
        val token = Binder.clearCallingIdentity()
        try {
            val pkgs = c.packageManager.getPackagesForUid(uid)?.toList()
            val signers = if (pkgs?.size == 1) Pm.certs(Pm.installed(c, pkgs[0])) else null
            synchronized(SettingsProvider::class.java) {
                val step = Flow.reconcile(store.step, Pm.facts(c))
                val verdict = CallerCheck.mayRead(pkgs, signers, step)
                if (verdict != CallerCheck.Read.OK) { Log.w(TAG, "settings refused: $verdict"); return null }
                val json = store.readSettings()
                // Served once, whatever happens next: if public Nova dies before it saves them, they are lost and it
                // starts with its defaults (accepted; see docs/nova-switch.md). Nothing personal stays behind here.
                store.wipeSettings()
                store.settingsDelivered = json != null
                store.step = Flow.onServed(step)
                return Bundle().apply { if (json != null) putString(KEY_JSON, json) }
            }
        } finally { Binder.restoreCallingIdentity(token) }
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "org.oceanlive.novaswitch.settings"
        const val METHOD_GET = "get"
        const val KEY_JSON = "json"
        private const val TAG = "NovaSwitch"
    }
}
