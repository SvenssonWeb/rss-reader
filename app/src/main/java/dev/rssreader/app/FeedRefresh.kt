package dev.rssreader.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.TimeUnit

internal enum class RefreshInterval(val label: String, val minutes: Long) {
    OFF("Off", 0), QUARTER("15 minutes", 15), HALF("30 minutes", 30),
    HOURLY("1 hour", 60), SIX("6 hours", 360), DAILY("24 hours", 1440)
}

internal const val REFRESH_JOB = 13

internal data class RefreshOptions(
    val onOpen: Boolean = true,
    val interval: RefreshInterval = RefreshInterval.OFF,
    val unmetered: Boolean = true,
) {
    fun schedule(context: Context): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
        return try {
            val existing = scheduler.getPendingJob(REFRESH_JOB)
            if (interval == RefreshInterval.OFF) {
                if (existing != null) scheduler.cancel(REFRESH_JOB)
                return true
            }
            val request = JobInfo.Builder(REFRESH_JOB, ComponentName(context, FeedRefreshService::class.java))
                .setRequiredNetworkType(if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.MINUTES.toMillis(interval.minutes))
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(5), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build()
            // Opening the reader must not restart the periodic timer.
            if (existing != null && existing.intervalMillis == request.intervalMillis &&
                existing.requiredNetwork == request.requiredNetwork && existing.isPersisted) return true
            scheduler.schedule(request) == JobScheduler.RESULT_SUCCESS
        } catch (_: RuntimeException) {
            false
        }
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit().remove("refresh_retry").putBoolean("refresh_open", onOpen).putString("refresh_interval", interval.name)
            .putBoolean("refresh_unmetered", unmetered).apply()
    }

    companion object {
        fun load(prefs: SharedPreferences): RefreshOptions {
            val values = prefs.all
            return RefreshOptions(
                values["refresh_open"] as? Boolean ?: true,
                RefreshInterval.entries.find { it.name == values["refresh_interval"] } ?: RefreshInterval.OFF,
                values["refresh_unmetered"] as? Boolean ?: true,
            )
        }
    }
}

private val refreshLock = Mutex()

// Serialize foreground and scheduled passes. A failed download never replaces cached rows.
internal suspend fun refreshFeeds(
    dao: ReaderDao,
    fetch: suspend (FeedSource) -> List<Article>,
): Set<String> = refreshLock.withLock {
    val feeds = withContext(Dispatchers.IO) { dao.subscriptions().map { it.feed } }
    val downloads = Semaphore(4)
    coroutineScope {
        feeds.map { feed ->
            async {
                try {
                    downloads.withPermit {
                        val updated = fetch(feed)
                        val prepared = withContext(Dispatchers.Default) { prepareArticles(updated) }
                        withContext(Dispatchers.IO) { dao.refreshPrepared(feed.id, prepared) }
                    }
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    feed.id
                }
            }
        }.awaitAll().filterNotNull().toSet()
    }
}

// Request one delayed retry per failed pass, even if the process restarts between attempts.
internal fun requestRefreshRetry(prefs: SharedPreferences, failed: Boolean): Boolean {
    val retry = failed && !prefs.getBoolean("refresh_retry", false)
    prefs.edit().putBoolean("refresh_retry", retry).apply()
    return retry
}

class FeedRefreshService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val network = params.network ?: return false
        val prefs = getSharedPreferences("reading", MODE_PRIVATE)
        if (RefreshOptions.load(prefs).interval == RefreshInterval.OFF) return false
        running?.cancel()
        running = scope.launch {
            val failed = try {
                withContext(Dispatchers.IO) {
                    val dao = ReaderDatabase.get(applicationContext).reader()
                    val repository = FeedRepository(File(filesDir, "feeds"))
                    val errors = refreshFeeds(dao) { repository.refresh(it, network) }
                    dao.applyRetention(prefs)
                    errors.isNotEmpty()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                true
            }
            jobFinished(params, requestRefreshRetry(prefs, failed))
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
