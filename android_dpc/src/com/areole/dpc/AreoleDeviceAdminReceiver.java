package com.areole.dpc;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

/**
 * AreoleDeviceAdminReceiver — Core Ownership Lifecycle Receiver
 *
 * Android calls into this BroadcastReceiver at three critical moments:
 *   1. onProfileProvisioningComplete(): fires immediately after Setup Wizard or
 *      BYOD Managed Profile creation finishes binding Device Owner / Profile Owner.
 *   2. onEnabled(): fires when admin privileges become active.
 *   3. onReceive(BOOT_COMPLETED): fires after every phone reboot so we keep
 *      UserManager restrictions cleared and resume polling our self-hosted console.
 *
 * Notice how we offload server sync and optional APK installation to JobScheduler
 * (AreoleSyncJobService / ThinginoInstallJobService) rather than holding a
 * BroadcastReceiver goAsync() PendingResult across network I/O or multi-second
 * PackageInstaller deprovision waits, avoiding Android BroadcastQueue ANR kills.
 */
public class AreoleDeviceAdminReceiver extends DeviceAdminReceiver {

    @Override
    public void onProfileProvisioningComplete(Context context, Intent intent) {
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        PersistableBundle extras = intent != null
            ? intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
            : null;

        // Ensure QR extras are persisted even on provisioning paths where
        // GetProvisioningModeActivity did not receive them first.
        DpcConfig.saveBundle(context, extras);

        // Explicitly mark the managed profile enabled on BYOD/COPE flows so
        // Android finishes transitioning out of ManagedProvisioning.
        if (dpm != null && dpm.isProfileOwnerApp(context.getPackageName())) {
            try {
                dpm.setProfileEnabled(DpcConfig.adminComponent(context));
            } catch (Throwable ignored) {}
        }

        // Apply our zero-restriction stance (the phone stays yours!) and set label.
        DpcConfig.applyZeroRestrictionsAndLabel(context);

        if (DpcConfig.prefs(context).getBoolean(DpcConfig.KEY_STRIP_BLOAT, true)) {
            DpcConfig.stripMotoBloatware(context, null);
        }

        // Public-service enrollments (QR extra auto_retire=true) keep a light
        // periodic background check-in so the server's eventual automatic
        // DEPROVISION_KEEP_PERSONAL reaches this phone even if the app is
        // never opened again. Self-hosted enrollments skip this entirely.
        Context appCtx = context.getApplicationContext();
        if (DpcConfig.prefs(appCtx).getBoolean(DpcConfig.KEY_AUTO_RETIRE, false)) {
            AreoleSyncJobService.schedule(appCtx);
        }

        // Offload initial server check-in and optional Thingino install to
        // JobScheduler so ManagedProvisioning never hits the 10s BroadcastQueue
        // ANR ceiling or Android 16's background socket freezer.
        AreoleSyncJobService.scheduleOneShot(appCtx);
        if (DpcConfig.prefs(appCtx).getBoolean(DpcConfig.KEY_INSTALL_THINGINO, false)) {
            DpcConfig.installThinginoApk(appCtx);
        }
    }

    @Override
    public void onEnabled(Context context, Intent intent) {
        DpcConfig.clearAllRestrictionsAndLabel(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            Context appCtx = context.getApplicationContext();
            String role = DpcConfig.managementRole(appCtx);
            if ("UNPROVISIONED".equals(role) || "NONE".equals(role)) {
                AreoleSyncJobService.cancel(appCtx);
                return;
            }
            // Re-assert unrestricted flags without re-muting user-enabled notifications
            // or blocking the boot receiver main thread on package enumeration.
            DpcConfig.clearAllRestrictionsAndLabel(appCtx);
            // Re-assert the auto-retire background job after reboot (idempotent no-op
            // for self-hosted enrollments where the pref was never set).
            if (DpcConfig.prefs(appCtx).getBoolean(DpcConfig.KEY_AUTO_RETIRE, false)) {
                AreoleSyncJobService.schedule(appCtx);
            }
            // Run server check-in via JobScheduler so a queued DEPROVISION_KEEP_PERSONAL
            // (which may wait up to 15-45s for PackageInstaller) can never trigger a
            // BOOT_COMPLETED BroadcastQueue ANR kill.
            AreoleSyncJobService.scheduleOneShot(appCtx);
        }
    }
}
