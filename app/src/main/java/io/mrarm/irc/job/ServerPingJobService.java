package io.mrarm.irc.job;

import android.app.job.JobParameters;
import android.app.job.JobService;

import io.mrarm.irc.ServerConnectionManager;
import io.mrarm.irc.util.DiagnosticLog;

public class ServerPingJobService extends JobService {

    @Override
    public boolean onStartJob(JobParameters jobParameters) {
        if (!ServerConnectionManager.hasInstance()) {
            DiagnosticLog.d(this, "SERVICE", () -> "Scheduled ping skipped: no active connection manager");
            return false;
        }
        ServerPingScheduler.getInstance(this).onJobRan();
        ServerPingTask.pingServers(this, () -> jobFinished(jobParameters, false));
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters jobParameters) {
        // We'll do nothing - the pings were already sent, and we're just awaiting reply.
        return false;
    }

}
