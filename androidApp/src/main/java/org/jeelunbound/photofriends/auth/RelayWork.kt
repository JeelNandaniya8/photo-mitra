package org.jeelunbound.photofriends.auth

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/** Opaque routing metadata. The encrypted vault owns packets and receipts. */
internal data class RelayWork(
    val account: String,
    val epoch: Long,
    val peer: String,
    val scope: String,
    val message: String,
    val inbound: Boolean,
) {
    companion object {
        // Bundle getters otherwise coerce missing or mistyped fields to false/zero.
        @Suppress("DEPRECATION")
        fun read(extras: PersistableBundle): RelayWork? = runCatching {
            require(extras["inbound"] is Boolean && extras["attempt"] is Int)
            require(extras.getInt("attempt") >= 0 && extras.getLong("until") > 0)
            val generation = requireNotNull(extras.getString("session"))
            require(UUID.fromString(generation).toString() == generation)
            RelayWork(
                requireNotNull(extras.getString("account")), extras.getLong("epoch"),
                requireNotNull(extras.getString("peer")), requireNotNull(extras.getString("scope")),
                requireNotNull(extras.getString("message")), extras.getBoolean("inbound"),
            ).also {
                require(it.epoch > 0 && it.account != it.peer)
                require(it.account.matches(id) && it.peer.matches(id) && it.scope.matches(digest))
                require(UUID.fromString(it.message).toString() == it.message)
            }
        }.getOrNull()

        private val id = Regex("[A-Za-z0-9_-]{1,128}")
        private val digest = Regex("[a-f0-9]{64}")
    }

    fun extras(session: String, until: Long, attempt: Int) = PersistableBundle().apply {
        putString("account", account); putLong("epoch", epoch); putString("peer", peer)
        putString("scope", scope); putString("message", message); putBoolean("inbound", inbound)
        putString("session", session); putLong("until", until); putInt("attempt", attempt)
    }
}

internal object RelayJobs {
    private const val FIRST_ID = 6200
    private const val MAX_JOBS = 16
    private const val MAX_AGE_MS = 15 * 60_000L
    private const val PREFS = "relay-job-session"
    private const val SESSION = "generation"
    private val delays = longArrayOf(30_000, 90_000, 270_000)

    private fun component(context: Context) = ComponentName(context, RelayJobService::class.java)
    private fun scheduler(context: Context) = context.getSystemService(JobScheduler::class.java)
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun jobs(context: Context) = scheduler(context).allPendingJobs.filter { it.service == component(context) }

    @Synchronized fun enqueue(context: Context, work: RelayWork) {
        if (!ConnectedTransferGate.allows(context)) return
        val store = prefs(context)
        val session = store.getString(SESSION, null) ?: UUID.randomUUID().toString().also {
            if (!store.edit().putString(SESSION, it).commit()) return
        }
        val existing = jobs(context)
        if (existing.any { RelayWork.read(it.extras) == work && valid(context, it.extras) }) return
        cancel(context, work.account, work.epoch, work.peer, work.inbound)
        val occupied = jobs(context).map { it.id }.toSet()
        val id = (FIRST_ID until FIRST_ID + MAX_JOBS).firstOrNull { it !in occupied } ?: return
        schedule(context, id, work.extras(session, SystemClock.elapsedRealtime() + MAX_AGE_MS, 0))
    }

    @Synchronized fun cancel(context: Context, account: String, epoch: Long? = null, peer: String? = null,
                           inbound: Boolean? = null, exact: RelayWork? = null) {
        if (!ConnectedTransferGate.allows(context)) return
        for (job in jobs(context)) {
            val work = RelayWork.read(job.extras) ?: continue
            if (work.account == account && (epoch == null || work.epoch == epoch) &&
                (peer == null || work.peer == peer) && (inbound == null || work.inbound == inbound) &&
                (exact == null || work == exact)) scheduler(context).cancel(job.id)
        }
    }

    // Invalidate the generation synchronously before a different account can schedule work.
    @android.annotation.SuppressLint("ApplySharedPref")
    @Synchronized fun endSession(context: Context) {
        if (!ConnectedTransferGate.allows(context)) return
        jobs(context).forEach { scheduler(context).cancel(it.id) }
        prefs(context).edit().remove(SESSION).commit()
    }

    fun valid(context: Context, extras: PersistableBundle): Boolean =
        ConnectedTransferGate.allows(context) && RelayWork.read(extras) != null && extras.getInt("attempt") in delays.indices &&
            extras.getString("session")?.let { it == prefs(context).getString(SESSION, null) } == true &&
            extras.getLong("until") - SystemClock.elapsedRealtime() in 1..MAX_AGE_MS

    @Synchronized fun retry(context: Context, params: JobParameters): Boolean {
        val extras = params.extras
        val attempt = extras.getInt("attempt") + 1
        if (!valid(context, extras) || attempt !in delays.indices) return false
        // Never replace a new delivery that reused the same OS job ID.
        val current = scheduler(context).getPendingJob(params.jobId)?.extras ?: return false
        if (!current.kindOfEquals(extras)) return false
        return schedule(context, params.jobId, PersistableBundle(extras).apply { putInt("attempt", attempt) })
    }

    private fun PersistableBundle.kindOfEquals(other: PersistableBundle) =
        RelayWork.read(this) == RelayWork.read(other) && getString("session") == other.getString("session") &&
            getLong("until") == other.getLong("until") && getInt("attempt") == other.getInt("attempt")

    private fun schedule(context: Context, id: Int, extras: PersistableBundle): Boolean {
        val delay = delays[extras.getInt("attempt")]
        if (extras.getLong("until") - SystemClock.elapsedRealtime() <= delay) return false
        return scheduler(context).schedule(JobInfo.Builder(id, component(context))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(delay)
            .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setExtras(extras).build()) == JobScheduler.RESULT_SUCCESS
    }
}

/** Repairs only already-staged transfers. It cannot fetch, issue a lease, or scan photos. */
class RelayJobService : JobService() {
    private class Run(val cancelled: AtomicBoolean = AtomicBoolean(), var task: Future<*>? = null)
    private val worker = Executors.newSingleThreadExecutor()
    private val running = mutableMapOf<Int, Run>()

    override fun onStartJob(params: JobParameters): Boolean {
        val work = RelayWork.read(params.extras) ?: return false
        if (!RelayJobs.valid(this, params.extras)) return false
        val gateway = FirebaseSignupGateway.get(applicationContext)
        val access = gateway.verifiedAccess(work.account) ?: return false
        val run = Run()
        running[params.jobId] = run
        fun eligible() = !run.cancelled.get() && RelayJobs.valid(this, params.extras) && gateway.isVerifiedAccount(access)
        gateway.getFriendEndpoint(access) { endpoint ->
            if (running[params.jobId] !== run) return@getFriendEndpoint
            if (endpoint == null || !eligible()) {
                finish(params, run, retry = eligible())
                return@getFriendEndpoint
            }
            val session = object : ConnectedSession {
                override val uid = work.account
                override fun active() = eligible()
                override fun <T : Any> withCurrent(action: () -> T) =
                    gateway.withVerifiedAccount(access) { if (active()) action() else null }
                override fun watch(onChange: () -> Unit) = gateway.watchSession(onChange)
                override fun endpoint(callback: (FriendEndpoint?) -> Unit) = callback(null)
            }
            run.task = worker.submit {
                val retry = try {
                    ReferenceRelay(applicationContext, session, endpoint, work.epoch, null).repair(work)
                    false
                } catch (failure: FriendRequestFailure) {
                    failure.status in setOf("UNAVAILABLE", "RESOURCE_EXHAUSTED", "DEADLINE_EXCEEDED")
                } catch (_: Exception) { false }
                mainExecutor.execute { finish(params, run, retry && eligible()) }
            }
        }
        return true
    }

    private fun finish(params: JobParameters, run: Run, retry: Boolean) {
        if (running[params.jobId] !== run) return
        running.remove(params.jobId)
        if (!retry || !RelayJobs.retry(this, params)) jobFinished(params, false)
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.let { it.cancelled.set(true); it.task?.cancel(true) }
        return RelayJobs.valid(this, params.extras)
    }

    override fun onDestroy() {
        running.values.forEach { it.cancelled.set(true) }
        running.clear()
        worker.shutdownNow()
        super.onDestroy()
    }
}
