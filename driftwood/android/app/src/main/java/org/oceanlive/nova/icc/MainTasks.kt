package org.oceanlive.nova.icc

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import java.lang.ref.WeakReference

/**
 * One Driftwood main screen, never a pile of them (both builds; MainTasksTest).
 *
 * Seen on the owner's car: the driving lock sent HOME again and again, and each HOME made a NEW MainActivity task
 * (100+ stacked). Android 8.1 only reuses a singleTask activity's task for a start of the same kind: Driftwood's own
 * raises (the launcher intent, an app start) put it in an app task, while the car's HOME (a home start from the system)
 * looks only among home tasks, finds none, and makes another; Driftwood raising itself again then alternates the two.
 *
 * - [onCreate]: a MainActivity that has just been made closes every OTHER Driftwood main-screen task (live, or left in
 *   Recents) whose top is the main screen itself, so there is only ever one. A task with something opened over the
 *   main screen (a Park-only screen: Prime Video, Dog Mode, Cast) is left alone: it goes to the background, it is not
 *   killed. The new one stays: it is the kind the latest start asked for, so the next HOME (or the next raise of the
 *   same kind) finds and reuses it.
 * - [frontExisting]: Driftwood's own raises (NovaLaunch, BackButtonService) bring the existing main-screen task to the
 *   front instead of starting the launcher intent again, which would make an app task beside a home one. Only when its
 *   top is the main screen itself (never something opened over it) and the start carries no extras; otherwise the
 *   caller starts as before, also when Android didn't really bring it to the front (8.1 ignores a move to the front
 *   for about 5 s after a HOME press; a start is queued instead).
 */
object MainTasks {
    private const val MAIN = "org.oceanlive.nova.ui.MainActivity"
    private val live = ArrayList<WeakReference<Activity>>()

    /** One task as Recents lists it: its id, whether its root and its top are the main screen. */
    data class TaskRow(val id: Int, val baseIsMain: Boolean, val topIsMain: Boolean)

    /**
     * Pure: the tasks to close when the main screen in task [thisTask] was just made: every other main-screen task whose
     * top is the main screen. A live one Recents doesn't list is closed too; one it lists with something over the main
     * screen is not.
     */
    fun extraTasks(thisTask: Int, tasks: List<TaskRow>, liveOtherTasks: Collection<Int> = emptyList()): List<Int> {
        val covered = tasks.filter { !it.topIsMain }.map { it.id }.toSet()
        return (tasks.filter { it.baseIsMain && it.topIsMain && it.id != thisTask }.map { it.id } +
            liveOtherTasks.filter { it != thisTask && it !in covered }).distinct()
    }

    /**
     * Pure: whether a start of [componentClass] in [componentPackage] (null: none named) with [hasExtras] is a plain
     * "Driftwood to the front" that an existing main screen of THIS build ([ownPackage]) can answer. The other Driftwood
     * build has the same class name in another package: its start is not ours.
     */
    fun plainMainStart(componentClass: String?, hasExtras: Boolean, componentPackage: String? = null, ownPackage: String? = null): Boolean =
        componentClass == MAIN && !hasExtras && componentPackage == ownPackage

    /** Pure: the task to bring to the front for a plain start: a main-screen task whose top is the main screen (null: none). */
    fun frontTask(tasks: List<TaskRow>): Int? = tasks.firstOrNull { it.baseIsMain && it.topIsMain }?.id

    /** Call from MainActivity.onCreate (main thread). */
    fun onCreate(a: Activity) {
        synchronized(live) {
            live.removeAll { it.get() == null || it.get() === a }
            live += WeakReference(a)
        }
        val me = a.taskId
        val others = synchronized(live) { live.mapNotNull { it.get() }.filter { it !== a && !it.isFinishing && it.taskId != me } }
        val rows = rows(a)
        val close = extraTasks(me, rows.map { it.first }, others.map { it.taskId })
        if (close.isEmpty()) return
        var n = 0
        for (o in others) if (o.taskId in close) { runCatching { o.finishAndRemoveTask(); n++ } }
        val closedLive = others.map { it.taskId }.toSet()
        for ((row, task) in rows) if (row.id in close && row.id !in closedLive) runCatching { task.finishAndRemoveTask(); n++ }
        if (n > 0) runCatching { DriveLog.add("   (closed $n extra Driftwood screen task(s): one main screen only)") }
    }

    /** Call from MainActivity.onDestroy. */
    fun onDestroy(a: Activity) = synchronized(live) { live.removeAll { it.get() == null || it.get() === a } }

    /**
     * Brings the existing main screen to the front for [intent] (one of Driftwood's own raises) instead of starting
     * it again. True when it did; false: the caller starts [intent] as before.
     */
    fun frontExisting(context: Context, intent: Intent): Boolean {
        val comp = intent.component
        val cls = comp?.className
            ?: intent.takeIf { it.action == Intent.ACTION_MAIN && it.`package` == context.packageName }?.let { MAIN }
        val pkg = comp?.packageName ?: context.packageName
        if (!plainMainStart(cls, intent.extras?.isEmpty == false, pkg, context.packageName)) return false
        val rows = rows(context)
        val id = frontTask(rows.map { it.first }) ?: return false
        val task = rows.firstOrNull { it.first.id == id }?.second ?: return false
        if (runCatching { task.moveToFront() }.isFailure) return false
        // moveToFront returns nothing and quietly does nothing while app switches are held back (after HOME): only
        // true when our task really is in front now, else the caller starts as before (Android queues that start)
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            @Suppress("DEPRECATION") am.getRunningTasks(1).firstOrNull()?.id == id
        }.getOrDefault(false)
    }

    /** This app's tasks as Recents lists them (empty when Android won't say). */
    private fun rows(context: Context): List<Pair<TaskRow, ActivityManager.AppTask>> = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.appTasks.mapNotNull { t ->
            runCatching {
                val info = t.taskInfo
                // TaskInfo.taskId is API 29; on Android 8.1 (the head unit) the same number is persistentId
                @Suppress("DEPRECATION") val id = if (android.os.Build.VERSION.SDK_INT >= 29) info.taskId else info.persistentId
                val base = (info.baseActivity ?: info.baseIntent?.component)?.className
                val top = info.topActivity?.className
                TaskRow(id, base == MAIN, top == MAIN) to t
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
