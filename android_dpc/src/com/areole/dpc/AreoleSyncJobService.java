package com.areole.dpc;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AreoleSyncJobService — Android 8–16 Safe Background Check-In Channel
 *
 * Serves two JobScheduler IDs:
 *   1. JOB_ID (4201, periodic 15m): scheduled ONLY when the provisioning QR carried
 *      auto_retire=true (public multi-user service), so the server's eventual
 *      session-expiry DEPROVISION_KEEP_PERSONAL reaches the device even if the app
 *      is never reopened. Self-hosted enrollments never schedule this periodic job.
 *   2. JOB_ID_ONESHOT (4203, one-shot): scheduled on provisioning and BOOT_COMPLETED
 *      instead of holding a BroadcastReceiver goAsync() PendingResult across HTTP
 *      syncs or 15–45s PackageInstaller deprovision settle windows (avoiding ANR
 *      kills and Android 16 background socket freezes).
 *
 * Self-interruption safety: when DEPROVISION_KEEP_PERSONAL runs on one of this
 * service's worker threads, deprovisionKeepPersonal() skips calling cancel() directly;
 * onStartJob()'s finally block calls jobFinished(params, false) FIRST and then cancels
 * all scheduled jobs once managementRole() is UNPROVISIONED.
 */
public final class AreoleSyncJobService extends JobService {

    private static final int JOB_ID = 4201;
    private static final int JOB_ID_ONESHOT = 4203;
    private static final long PERIOD_MS = 15L * 60L * 1000L; // JobScheduler minimum period

    private static final Set<Thread> ACTIVE_JOB_THREADS =
        Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final ConcurrentHashMap<Integer, Thread> workers = new ConcurrentHashMap<>();

    public static boolean isRunningOnSyncJobThread() {
        return ACTIVE_JOB_THREADS.contains(Thread.currentThread());
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final int jobId = params.getJobId();
        // Return true: work continues on our own thread, finished via jobFinished().
        Thread t = new Thread(() -> {
            ACTIVE_JOB_THREADS.add(Thread.currentThread());
            try {
                DpcConfig.syncWithServer(getApplicationContext());
            } catch (Throwable ignored) {
            } finally {
                ACTIVE_JOB_THREADS.remove(Thread.currentThread());
                workers.remove(jobId, Thread.currentThread());
                jobFinished(params, false);
                String role = DpcConfig.managementRole(getApplicationContext());
                if ((DpcConfig.isWipeRequested()
                        || "UNPROVISIONED".equals(role) || "NONE".equals(role))
                        && ACTIVE_JOB_THREADS.isEmpty()) {
                    cancel(getApplicationContext());
                }
            }
        }, "areole-sync-job-" + jobId);
        workers.put(jobId, t);
        t.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Thread t = workers.remove(params.getJobId());
        // Never interrupt a worker that is already inside local PackageInstaller
        // deprovisioning: interrupting settled.await() aborts uninstall commits
        // right before clearDeviceOwnerApp() even though no network is needed.
        if (t != null && !DpcConfig.isDeprovisioningInProgress()) {
            t.interrupt();
        }
        // Do not ask JobScheduler to reschedule after deliberate unenrollment
        // (or while unenrollment / work-profile wipe is already completing locally).
        if (DpcConfig.isDeprovisioningInProgress() || DpcConfig.isWipeRequested()) {
            return false;
        }
        String role = DpcConfig.managementRole(getApplicationContext());
        return !"UNPROVISIONED".equals(role) && !"NONE".equals(role);
    }

    /**
     * Idempotently (re)schedule the periodic check-in job (auto_retire public mode).
     */
    public static void schedule(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (js.getPendingJob(JOB_ID) != null) return; // already scheduled
            JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, AreoleSyncJobService.class))
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)              // survives reboots
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build();
            js.schedule(info);
        } catch (Throwable ignored) {
            // Never let optional background scheduling break device provisioning.
        }
    }

    /**
     * Schedule an immediate one-shot check-in (used on provisioning and BOOT_COMPLETED
     * so BroadcastReceivers never hold goAsync() across HTTP or deprovision waits).
     */
    public static void scheduleOneShot(Context ctx) {
        try {
            String serverUrl = DpcConfig.prefs(ctx).getString(DpcConfig.KEY_SERVER_URL, "");
            if (serverUrl == null || serverUrl.isEmpty()) return;
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            if (js.getPendingJob(JOB_ID_ONESHOT) != null) return;
            ComponentName cn = new ComponentName(ctx, AreoleSyncJobService.class);
            int rc = JobScheduler.RESULT_FAILURE;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    JobInfo expedited = new JobInfo.Builder(JOB_ID_ONESHOT, cn)
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                            .setExpedited(true)
                            .build();
                    rc = js.schedule(expedited);
                } catch (Throwable ignored) {}
            }
            if (rc != JobScheduler.RESULT_SUCCESS) {
                JobInfo fallback = new JobInfo.Builder(JOB_ID_ONESHOT, cn)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .build();
                js.schedule(fallback);
            }
        } catch (Throwable ignored) {
            // Never let optional background scheduling break device provisioning or boot.
        }
    }

    /** Stop all background check-in jobs (called when management ends on purpose). */
    public static void cancel(Context ctx) {
        try {
            JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) {
                js.cancel(JOB_ID);
                js.cancel(JOB_ID_ONESHOT);
            }
        } catch (Throwable ignored) {
        }
    }
}
