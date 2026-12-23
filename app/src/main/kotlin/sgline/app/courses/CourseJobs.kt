package sgline.app.courses

import android.content.Context
import android.os.BatteryManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import sgline.app.courses.model.CourseMemory
import sgline.app.library.Library
import sgline.app.settings.complete

internal fun Context.courseRepository() = CourseRepository(File(filesDir, "courses"))

internal fun Context.courseOrganizer(repository: CourseRepository) = CourseOrganizer(repository) { system, user ->
    complete(applicationContext, system, user)
}

internal suspend fun courseMemory(context: Context, query: String): String = withContext(Dispatchers.IO) {
    CourseMemory.forDialogue(context.courseRepository().list(), query).take(2_400)
}

internal suspend fun courseWays(context: Context, goal: String, known: List<String>): JSONObject =
    withContext(Dispatchers.IO) { courseWays(context.courseRepository().list(), goal, known) }

private const val JOB = "sgline.courses.organize"
private const val IDLE = "idle"
private const val CHARGING = "charging"
private const val LAST_ACTIVITY = "lastActivity"
private const val ACTIVITY_INTERVAL = 30_000L

/** One periodic job means simultaneous idle and charging triggers cannot duplicate paid requests. */
internal object CourseJobs {
    private val lastEvent = AtomicLong()
    private val lastScheduled = AtomicLong()
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var activeTriggers: Pair<Boolean, Boolean>? = null

    fun configure(context: Context, idle: Boolean, charging: Boolean) {
        activeTriggers = idle to charging
        val manager = WorkManager.getInstance(context.applicationContext)
        if (!idle && !charging) {
            manager.cancelUniqueWork(JOB)
            return
        }
        if (idle) noteActivity(context)
        val request = PeriodicWorkRequestBuilder<CourseWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(charging && !idle).build())
            .setInputData(workDataOf(IDLE to idle, CHARGING to charging))
            .build()
        manager.enqueueUniquePeriodicWork(JOB, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Touch hot path does no disk access or WorkManager scheduling. Keep a conservative restart bound. */
    fun noteActivity(context: Context) {
        if (activeTriggers?.first != true) return
        val time = System.currentTimeMillis()
        lastEvent.set(time)
        val previous = lastScheduled.get()
        if (time - previous in 0 until ACTIVITY_INTERVAL || !lastScheduled.compareAndSet(previous, time)) return
        val app = context.applicationContext
        writer.launch {
            app.getSharedPreferences(JOB, Context.MODE_PRIVATE).edit()
                .putLong(LAST_ACTIVITY, lastEvent.get() + ACTIVITY_INTERVAL).apply()
        }
    }

    fun ready(context: Context, idle: Boolean, charging: Boolean): Boolean {
        // An updated periodic request can still have a running worker with its old input.
        val active = activeTriggers
        if (active != null && (active.first != idle || active.second != charging)) return false
        val last = lastEvent.get().takeIf { it != 0L }
            ?: context.getSharedPreferences(JOB, Context.MODE_PRIVATE).getLong(LAST_ACTIVITY, 0L)
        return shouldOrganize(idle, charging, context.getSystemService(BatteryManager::class.java)?.isCharging == true,
            last, System.currentTimeMillis())
    }
}

class CourseWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val idle = inputData.getBoolean(IDLE, false)
        val charging = inputData.getBoolean(CHARGING, false)
        fun ready() = CourseJobs.ready(applicationContext, idle, charging)
        if (!ready()) return@withContext Result.success()
        val repository = applicationContext.courseRepository()
        val access = LocalCourseAccess(applicationContext)
        val library = Library(File(applicationContext.filesDir, "notes"))
        var failed = false
        for (course in repository.list()) {
            currentCoroutineContext().ensureActive()
            if (!ready()) break
            try {
                organizeLinkedPages(course, repository, library, access, ::ready) { system, user ->
                    complete(applicationContext, system, user)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        if (failed) Result.failure() else Result.success()
    }
}
