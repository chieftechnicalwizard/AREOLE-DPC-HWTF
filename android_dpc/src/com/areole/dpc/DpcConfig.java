package com.areole.dpc;

import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * DpcConfig — Android DevicePolicyManager Engine & Self-Hosted Sync Client
 *
 * This class contains every policy operation performed on your enrolled phone.
 * Unlike commercial corporate MDMs that lock settings down, AreoleDPC uses
 * Device Owner / Profile Owner privileges purely to put YOU back in charge:
 *
 *   1. Clears all common UserManager restrictions (USB debugging, app sideloading,
 *      accounts, Wi-Fi, Bluetooth, location, factory reset remain unrestricted).
 *   2. Hides carrier/OEM adware and telemetry installers cleanly via
 *      DevicePolicyManager.setApplicationHidden() while leaving core apps and
 *      selected Google Workspace tools (Drive, YouTube Music, YouTube, Photos) alone.
 *   3. Optionally denies POST_NOTIFICATIONS across non-core apps on Android 13+
 *      so new/preinstalled apps stay quiet until you opt them back in.
 *   4. Optionally installs companion APKs (such as Thingino camera viewer) via
 *      PackageInstaller directly from your self-hosted server.
 *   5. Supports instant, non-destructive unenrollment (clearDeviceOwnerApp())
 *      so you keep every personal setting, photo, and account intact.
 */
public final class DpcConfig {
    public static final String PREFS = "areole_dpc_prefs";
    public static final String KEY_SERVER_URL = "server_url";
    public static final String KEY_TOKEN = "token";
    public static final String KEY_USERNAME = "username";
    public static final String KEY_NIGHT_LIGHT = "night_light_default";
    public static final String KEY_SCREEN_TIMEOUT_5M = "screen_timeout_5m";
    public static final String KEY_DEVICE_ID = "device_id";
    public static final String KEY_STRIP_BLOAT = "strip_bloatware";
    public static final String KEY_NOTIF_OFF = "notifications_off_default";
    public static final String KEY_INSTALL_THINGINO = "install_thingino";
    public static final String KEY_AUTO_RETIRE = "auto_retire";
    public static final String KEY_HIDDEN_COUNT = "hidden_count";
    public static final String KEY_LAST_SYNC = "last_sync";

    /**
     * Curated bloatware / adware list derived from retail Motorola & carrier builds
     * (plus generic Meta/AppSelector/Digital Turbine packages). Notice what is
     * deliberately EXCLUDED: Dialer, Contacts, Messages, Camera, Settings, Play
     * Store, Google Drive, YouTube Music, YouTube, and Google Photos.
     */
    public static final List<String> MOTO_BLOAT_PACKAGES = Arrays.asList(
        // Facebook / Meta stub installers & background updaters
        "com.facebook.katana",
        "com.facebook.system",
        "com.facebook.appmanager",
        "com.facebook.services",
        // Motorola promos, widgets, shopping hubs & telemetry
        "com.motorola.demo",
        "com.motorola.genie",
        "com.motorola.help",
        "com.motorola.moto",
        "com.motorola.ccc.notification",
        "com.motorola.brapps",
        "com.motorola.spaces",
        "com.motorola.livewallpaper3",
        // Note: com.motorola.setup (/system_ext/priv-app/SetupWizardExt) is deliberately
        // excluded because Google SetupWizard loads wizard_script_post_dpm_user_flow_*.xml
        // from it after PolicyComplianceActivity finishes; hiding it mid-OOBE causes
        // WizardManagerActivity to crash-loop with a null WizardScript NPE.
        "com.motorola.motoedge",
        "com.motorola.gamemode",
        "com.motorola.motocare",
        "com.motorola.paks",
        "com.motorola.android.nativedropboxagent",
        "com.motorola.telemetry",
        "com.motorola.entitlement",
        "com.motorola.motosignature.app",
        "com.motorola.motodisplay",
        // Carrier app-recommendation / silent-install frameworks (AppSelector, Mobile Services)
        "com.aura.oobe.motorola",
        "com.dti.motorola",
        "com.dti.tracfone",
        "com.dti.folderlauncher",
        "com.ironsource.appcloud.oobe",
        "com.LogiaGroup.LogiaDeck",
        "com.motorola.infolife.mobile.services",
        "com.tracfone.generic.mysiteaccount",
        "com.tracfone.generic.mysites",
        "com.tracfone.preload.accountservices",
        "com.swishme.tracfone",
        "com.motorola.tracfone.rsu",
        "com.motorola.tracfone.setup",
        "com.vzw.hss.myverizon",
        "com.verizon.mips.services",
        "com.securityandprivacy.android.verizon.vms",
        "com.aura.jet.att",
        "com.amazon.mShop.android.shopping",
        "com.amazon.appmanager",
        "com.booking",
        "com.linkedin.android",
        // OEM / retail junk apps & duplicated Google media clutter
        "com.glance.lockscreenM",
        "com.motorola.securityhub",
        "com.motorola.mototour",
        "com.motorola.timeweatherwidget",
        "com.taboola.mip",
        "com.google.android.apps.subscriptions.red",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.youtube.kids",
        "com.google.android.apps.magazines",
        "com.google.android.videos",
        "com.google.android.apps.podcasts",
        "com.spotify.music",
        "com.netflix.mediaclient",
        "com.microsoft.appmanager",
        // Additional OEM/carrier silent installers, trackers & stubs observed on Android 16 (vegas26)
        "com.motorola.installer",
        "com.motorola.smartfeed",
        "com.motorola.motosignature2.app",
        "com.meta.attribution",
        "com.handmark.expressweather",
        "com.inmobi.weather",
        "com.vcast.mediamanager",
        "com.vzw.ecid",
        "com.att.dh",
        "com.att.iqi",
        "com.att.personalcloud",
        "com.att.csoiam.mobilekey",
        "com.cricketwireless.minus",
        "com.cricketwireless.thescoop",
        "com.mizmowireless.acctmgt"
    );

    /**
     * Packages that ALWAYS retain notification permission even when
     * "Notifications off by default" is enabled (phone, SMS, clocks, core OS, and this DPC).
     */
    public static final Set<String> CORE_NOTIFICATION_EXEMPT = new HashSet<>(Arrays.asList(
        "com.areole.dpc",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.messaging",
        "com.google.android.apps.messaging",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.android.settings",
        "com.android.systemui",
        "com.android.phone",
        "com.android.server.telecom",
        "com.google.android.gms",
        "com.android.vending"
    ));

    /** Pinned SHA-256 digest of the official Thingino v0.6.0 APK (verified on-device before commit). */
    public static final String THINGINO_APK_SHA256 =
        "bf4e9181d282f595dd40caf0a8d8b26d16f34135ab96e8acc87f89fde96a81af";
    private static final long THINGINO_MAX_BYTES = 64L * 1024L * 1024L;
    private static final long THINGINO_COMMIT_COOLDOWN_MS = 90_000L;
    private static volatile long lastThinginoCommitMs = 0L;
    private static final String TAG = "AreoleDPC";
    // Dedicated locks — separate from DpcConfig.class (used by ensureDeviceId)
    // so downloads, syncs, and deprovisioning never block MainActivity UI or race.
    // Strict lock ordering: SYNC_LOCK -> DEPROVISION_LOCK (THINGINO_LOCK independent).
    private static final Object THINGINO_LOCK = new Object();
    private static final Object SYNC_LOCK = new Object();
    private static final Object DEPROVISION_LOCK = new Object();
    private static final AtomicBoolean DEPROVISIONING = new AtomicBoolean(false);
    private static final AtomicBoolean WIPE_REQUESTED = new AtomicBoolean(false);

    public static boolean isDeprovisioningInProgress() {
        return DEPROVISIONING.get();
    }

    public static boolean isWipeRequested() {
        return WIPE_REQUESTED.get();
    }

    /** Critical OS packages that must never be hidden via setPackagesHidden(..., true). */
    public static final Set<String> CORE_HIDE_EXEMPT = new HashSet<>(Arrays.asList(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.providers.settings"
    ));

    private DpcConfig() {}

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static ComponentName adminComponent(Context ctx) {
        return new ComponentName(ctx, AreoleDeviceAdminReceiver.class);
    }

    public static synchronized String ensureDeviceId(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String id = p.getString(KEY_DEVICE_ID, "");
        if (id == null || id.isEmpty()) {
            id = Build.MODEL.replaceAll("[^A-Za-z0-9]", "") + "-" + UUID.randomUUID().toString().substring(0, 8);
            p.edit().putString(KEY_DEVICE_ID, id).commit();
        }
        return id;
    }

    /**
     * Reads QR provisioning extras handed over by Setup Wizard and persists them locally.
     */
    public static void saveBundle(Context ctx, PersistableBundle extras) {
        if (extras == null) return;
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (extras.containsKey("server_url")) {
            ed.putString(KEY_SERVER_URL, extras.getString("server_url", ""));
        }
        if (extras.containsKey("enrollment_token")) {
            ed.putString(KEY_TOKEN, extras.getString("enrollment_token", ""));
        } else if (extras.containsKey("token")) {
            ed.putString(KEY_TOKEN, extras.getString("token", ""));
        }
        if (extras.containsKey("username")) {
            ed.putString(KEY_USERNAME, extras.getString("username", "Owner"));
        }
        if (extras.containsKey("night_light_default")) {
            ed.putBoolean(KEY_NIGHT_LIGHT, extras.getBoolean("night_light_default", true));
        }
        if (extras.containsKey("screen_timeout_5m")) {
            ed.putBoolean(KEY_SCREEN_TIMEOUT_5M, extras.getBoolean("screen_timeout_5m", true));
        }
        if (extras.containsKey("strip_bloatware")) {
            ed.putBoolean(KEY_STRIP_BLOAT, extras.getBoolean("strip_bloatware", true));
        }
        if (extras.containsKey("notifications_off_default")) {
            ed.putBoolean(KEY_NOTIF_OFF, extras.getBoolean("notifications_off_default", false));
        } else if (extras.containsKey("notifications_off")) {
            ed.putBoolean(KEY_NOTIF_OFF, extras.getBoolean("notifications_off", false));
        }
        if (extras.containsKey("install_thingino")) {
            ed.putBoolean(KEY_INSTALL_THINGINO, extras.getBoolean("install_thingino", false));
        }
        if (extras.containsKey("auto_retire")) {
            // Public-service enrollments set this so the phone keeps a light
            // background check-in going (AreoleSyncJobService) and can receive
            // the server's automatic DEPROVISION_KEEP_PERSONAL after session
            // expiry. Self-hosted QRs never set it — their traffic pattern is
            // unchanged (sync only at provisioning, boot, or open app).
            ed.putBoolean(KEY_AUTO_RETIRE, extras.getBoolean("auto_retire", false));
        }
        ed.apply();
    }

    static boolean isThinginoCommitPending() {
        long ts = lastThinginoCommitMs;
        return ts > 0L && (SystemClock.elapsedRealtime() - ts) < THINGINO_COMMIT_COOLDOWN_MS;
    }

    /**
     * Schedules the optional Thingino companion APK install via single-flight JobScheduler
     * so BroadcastReceiver and Activity provisioning paths never race or abort downloads.
     */
    public static String installThinginoApk(Context ctx) {
        if (ctx.getPackageManager().getLaunchIntentForPackage("com.thingino.app") != null) {
            return "Thingino already installed";
        }
        if (isThinginoCommitPending()) {
            return "Thingino install session already committed";
        }
        ThinginoInstallJobService.schedule(ctx.getApplicationContext());
        return "Scheduled Thingino v0.6.0 install job";
    }

    /**
     * Downloads the optional companion APK (Thingino v0.6.0 hosted by your own server)
     * and commits it silently via Android's PackageInstaller session API.
     * Invoked exclusively by ThinginoInstallJobService; synchronized with a post-commit
     * cooldown so asynchronous PackageInstaller commits never trigger duplicate downloads.
     */
    static String runThinginoInstallNow(Context ctx) {
        synchronized (THINGINO_LOCK) {
            return runThinginoInstallLocked(ctx);
        }
    }

    private static String runThinginoInstallLocked(Context ctx) {
        if (ctx.getPackageManager().getLaunchIntentForPackage("com.thingino.app") != null) {
            return "Thingino already installed";
        }
        if (isThinginoCommitPending()) {
            return "Thingino install session already committed";
        }
        String serverUrl = prefs(ctx).getString(KEY_SERVER_URL, "");
        if (serverUrl == null || serverUrl.isEmpty()) {
            return "Cannot install Thingino: Server URL not set";
        }
        String base = serverUrl.endsWith("/") ? serverUrl.substring(0, serverUrl.length() - 1) : serverUrl;
        String apkUrl = base + "/apk/thingino-android.apk";
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(apkUrl).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(120000);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return "Thingino download HTTP " + code;
            }
            long contentLength = conn.getContentLengthLong();
            if (contentLength > THINGINO_MAX_BYTES) {
                return "Thingino APK exceeds size limit (" + contentLength + " bytes)";
            }

            PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            if (contentLength > 0) {
                params.setSize(contentLength);
            }
            int sessionId = installer.createSession(params);
            boolean committed = false;
            try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
                long totalRead = 0L;
                try (InputStream in = conn.getInputStream();
                     OutputStream out = session.openWrite("thingino.apk", 0, contentLength > 0 ? contentLength : -1)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        totalRead += n;
                        if (totalRead > THINGINO_MAX_BYTES) {
                            session.abandon();
                            return "Thingino APK exceeded 64 MB limit — install aborted";
                        }
                        sha256.update(buf, 0, n);
                        out.write(buf, 0, n);
                    }
                    session.fsync(out);
                }
                StringBuilder hex = new StringBuilder(64);
                for (byte b : sha256.digest()) {
                    hex.append(String.format("%02x", b & 0xff));
                }
                if (!THINGINO_APK_SHA256.equalsIgnoreCase(hex.toString())) {
                    session.abandon();
                    return "Thingino SHA-256 mismatch — install aborted";
                }
                Intent intent = new Intent(ctx, AreoleDeviceAdminReceiver.class);
                intent.setAction("com.areole.dpc.INSTALL_COMPLETE");
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent pi = PendingIntent.getBroadcast(ctx, 4201, intent, flags);
                session.commit(pi.getIntentSender());
                committed = true;
                lastThinginoCommitMs = SystemClock.elapsedRealtime();
                return "Committed Thingino APK install session (SHA-256 verified)";
            } catch (Throwable t) {
                if (!committed) {
                    try { installer.abandonSession(sessionId); } catch (Throwable ignored) {}
                }
                throw t;
            }
        } catch (Throwable t) {
            return "Thingino install failed: " + t.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String managementRole(Context ctx) {
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return "NONE";
        String pkg = ctx.getPackageName();
        if (dpm.isDeviceOwnerApp(pkg)) return "DEVICE_OWNER";
        if (dpm.isProfileOwnerApp(pkg)) {
            if (Build.VERSION.SDK_INT >= 30 && dpm.isOrganizationOwnedDeviceWithManagedProfile()) {
                return "COPE_WORK_PROFILE";
            }
            return "WORK_PROFILE";
        }
        return "UNPROVISIONED";
    }

    /**
     * Actively clears restrictive UserManager flags, user-control locks, and any
     * system update policy without touching runtime notification permissions.
     * Safe for BOOT_COMPLETED and deprovisioning (never re-mutes personal apps).
     */
    public static void clearAllRestrictionsAndLabel(Context ctx) {
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return;
        ComponentName admin = adminComponent(ctx);
        String role = managementRole(ctx);
        if ("NONE".equals(role) || "UNPROVISIONED".equals(role)) return;

        String username = prefs(ctx).getString(KEY_USERNAME, "Owner");
        try {
            dpm.setOrganizationName(admin, username);
        } catch (Throwable ignored) {}
        if ("WORK_PROFILE".equals(role) || "COPE_WORK_PROFILE".equals(role)) {
            try {
                dpm.setProfileName(admin, username);
            } catch (Throwable ignored) {}
        }

        String[] restrictions = new String[] {
            UserManager.DISALLOW_DEBUGGING_FEATURES,
            UserManager.DISALLOW_INSTALL_APPS,
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
            UserManager.DISALLOW_APPS_CONTROL,
            UserManager.DISALLOW_UNINSTALL_APPS,
            UserManager.DISALLOW_REMOVE_MANAGED_PROFILE,
            UserManager.DISALLOW_CONFIG_CREDENTIALS,
            UserManager.DISALLOW_MODIFY_ACCOUNTS,
            UserManager.DISALLOW_SHARE_LOCATION,
            UserManager.DISALLOW_USB_FILE_TRANSFER,
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_CONFIG_WIFI,
            UserManager.DISALLOW_BLUETOOTH
        };
        for (String r : restrictions) {
            try {
                dpm.clearUserRestriction(admin, r);
            } catch (Throwable ignored) {}
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY);
            } catch (Throwable ignored) {}
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                dpm.setUserControlDisabledPackages(admin, Collections.emptyList());
            } catch (Throwable ignored) {}
        }
        if ("DEVICE_OWNER".equals(role) || "COPE_WORK_PROFILE".equals(role)) {
            try {
                dpm.setSystemUpdatePolicy(admin, null);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Clears all restrictive UserManager/DPM flags and, when enabled in prefs,
     * applies the initial Android 13+ non-core notification mute.
     */
    public static void applyZeroRestrictionsAndLabel(Context ctx) {
        clearAllRestrictionsAndLabel(ctx);
        if (prefs(ctx).getBoolean(KEY_NOTIF_OFF, false)) {
            muteNotificationsByDefault(ctx);
        }
    }

    /**
     * Applies owner-preferred display defaults on Device Owner provisions:
     *   - Screen timeout -> 5 minutes (300,000 ms) via DPM setSystemSetting (API 28+)
     *   - Night Light -> enabled via DPM setSecureSetting("night_display_activated", "1")
     *     (applied where permitted by OEM/Android policy; degrades safely otherwise).
     */
    public static String applyDisplayDefaults(Context ctx) {
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return "DPM unavailable";
        String role = managementRole(ctx);
        if (!"DEVICE_OWNER".equals(role)) return "Display defaults require Device Owner";
        ComponentName admin = adminComponent(ctx);
        StringBuilder sb = new StringBuilder();

        if (prefs(ctx).getBoolean(KEY_SCREEN_TIMEOUT_5M, true)) {
            boolean ok = false;
            boolean stayAwake = false;
            try {
                if (Build.VERSION.SDK_INT >= 28) {
                    dpm.setSystemSetting(admin, Settings.System.SCREEN_OFF_TIMEOUT, "300000");
                    ok = true;
                }
            } catch (Throwable ignored) {}
            try {
                // 7 = AC (1) | USB (2) | Wireless (4): stay awake while plugged in
                dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7");
                stayAwake = true;
            } catch (Throwable ignored) {}
            sb.append(ok ? "Timeout=5m" : "Timeout=unsupported");
            if (stayAwake) sb.append("+StayAwake");
        }

        if (prefs(ctx).getBoolean(KEY_NIGHT_LIGHT, true)) {
            if (sb.length() > 0) sb.append(", ");
            String nl;
            try {
                dpm.setSecureSetting(admin, "night_display_activated", "1");
                nl = "NightLight=ON";
            } catch (Throwable t) {
                nl = "NightLight=" + t.getClass().getSimpleName();
            }
            sb.append(nl);
        }
        return sb.length() > 0 ? sb.toString() : "Display defaults disabled";
    }

    /**
     * Android 13+ (API 33+) runtime notification gate: denies POST_NOTIFICATIONS
     * across non-core packages so the status bar starts silent and calm.
     */
    public static int muteNotificationsByDefault(Context ctx) {
        if (Build.VERSION.SDK_INT < 33) return 0;
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return 0;
        String role = managementRole(ctx);
        if (!"DEVICE_OWNER".equals(role) && !"WORK_PROFILE".equals(role) && !"COPE_WORK_PROFILE".equals(role)) {
            return 0;
        }
        ComponentName admin = adminComponent(ctx);
        PackageManager pm = ctx.getPackageManager();
        int muted = 0;
        try {
            List<PackageInfo> installed = pm.getInstalledPackages(PackageManager.MATCH_ALL);
            for (PackageInfo pi : installed) {
                String pkg = pi.packageName;
                if (pkg == null || CORE_NOTIFICATION_EXEMPT.contains(pkg)) continue;
                try {
                    if (dpm.setPermissionGrantState(
                            admin,
                            pkg,
                            "android.permission.POST_NOTIFICATIONS",
                            DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED)) {
                        muted++;
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return muted;
    }

    /**
     * Uses DevicePolicyManager.setApplicationHidden() to hide/unhide packages safely.
     * Hiding stops background execution and removes launcher icons without corrupting
     * system partitions or breaking future OTA system updates.
     */
    public static int setPackagesHidden(Context ctx, List<String> pkgs, boolean hide) {
        if (hide && DEPROVISIONING.get()) return 0;
        if (hide) {
            synchronized (DEPROVISION_LOCK) {
                if (DEPROVISIONING.get()) return 0;
                return setPackagesHiddenUnchecked(ctx, pkgs, true);
            }
        }
        return setPackagesHiddenUnchecked(ctx, pkgs, false);
    }

    private static int setPackagesHiddenUnchecked(Context ctx, List<String> pkgs, boolean hide) {
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null || pkgs == null) return 0;
        String role = managementRole(ctx);
        if (!"DEVICE_OWNER".equals(role) && !"WORK_PROFILE".equals(role) && !"COPE_WORK_PROFILE".equals(role)) {
            return 0;
        }
        ComponentName admin = adminComponent(ctx);
        int changed = 0;
        PackageManager pm = ctx.getPackageManager();
        boolean setupComplete = true;
        try {
            setupComplete = Settings.Secure.getInt(ctx.getContentResolver(), "user_setup_complete", 1) == 1;
        } catch (Throwable ignored) {}
        for (String pkg : pkgs) {
            if (pkg == null || pkg.isEmpty() || pkg.equals(ctx.getPackageName())) continue;
            if (hide && CORE_HIDE_EXEMPT.contains(pkg)) continue;
            if (hide && !setupComplete && ("com.motorola.setup".equals(pkg) || pkg.contains("setupwizard"))) continue;
            try {
                pm.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES);
                if (dpm.setApplicationHidden(admin, pkg, hide)) {
                    changed++;
                }
            } catch (Throwable ignored) {}
        }
        return changed;
    }

    public static int stripMotoBloatware(Context ctx, List<String> extraPkgs) {
        List<String> targets = new ArrayList<>(MOTO_BLOAT_PACKAGES);
        if (extraPkgs != null) targets.addAll(extraPkgs);
        int hidden = setPackagesHidden(ctx, targets, true);
        prefs(ctx).edit().putInt(KEY_HIDDEN_COUNT, hidden).apply();
        return hidden;
    }

    public static void unhideAllBloatware(Context ctx) {
        setPackagesHidden(ctx, MOTO_BLOAT_PACKAGES, false);
    }

    /**
     * Collects launcher apps, installed user apps, and OEM/carrier packages so
     * your self-hosted dashboard can hide or restore any app with one click.
     */
    public static JSONArray collectAppInventory(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            PackageManager pm = ctx.getPackageManager();
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = adminComponent(ctx);
            String role = managementRole(ctx);
            boolean canQueryHidden = !"NONE".equals(role) && !"UNPROVISIONED".equals(role) && dpm != null;

            Set<String> launcherPkgs = new HashSet<>();
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL);
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo != null) launcherPkgs.add(ri.activityInfo.packageName);
            }

            List<PackageInfo> installed = pm.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES);
            for (PackageInfo pi : installed) {
                if (pi.applicationInfo == null) continue;
                String pkg = pi.packageName;
                boolean isSys = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean isLauncher = launcherPkgs.contains(pkg);
                boolean isBloat = MOTO_BLOAT_PACKAGES.contains(pkg);
                if (isSys && !isLauncher && !isBloat
                        && !pkg.contains("motorola") && !pkg.contains("aura")
                        && !pkg.contains("dti") && !pkg.contains("tracfone")
                        && !pkg.contains("vzw") && !pkg.contains("verizon")
                        && !pkg.contains("facebook") && !pkg.contains("amazon")) {
                    continue;
                }
                if (pkg.contains(".overlay") || pkg.contains("auto_generated_rro")) continue;

                boolean hidden = false;
                if (canQueryHidden) {
                    try {
                        hidden = dpm.isApplicationHidden(admin, pkg);
                    } catch (Throwable ignored) {}
                }
                JSONObject item = new JSONObject();
                item.put("pkg", pkg);
                item.put("label", String.valueOf(pm.getApplicationLabel(pi.applicationInfo)));
                item.put("system", isSys);
                item.put("launcher", isLauncher);
                item.put("hidden", hidden);
                item.put("bloat_preset", isBloat);
                arr.put(item);
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    /**
     * Converts packages currently hidden via setApplicationHidden() into permanent
     * user-0 uninstalls, right before management is removed.
     *
     * WHY THIS MATTERS: Android RESTORES every app an admin hid with
     * setApplicationHidden() the moment that admin is removed — which would
     * silently undo the entire debloat at the exact moment the user wants to
     * "remove the corporate stuff and keep the clean phone". A user-0 uninstall
     * is plain PackageManager state (identical to the ADB path's
     * `pm uninstall -k --user 0`): it survives management removal, reboots, and
     * app drawer refreshes, while the APK stays on /system so a factory reset
     * can always bring the packages back and OS updates are unaffected.
     *
     * Scope: everything THIS admin hid (the bloat preset plus any apps the user
     * hid via the dashboard drawer). Note PackageInstaller.uninstall() removes
     * app data for those bloat packages — they are carrier/OEM junk the user
     * explicitly chose to remove, and "keep personal" applies to the user's own
     * apps, accounts, photos, and settings, which are never touched here.
     */
    private static final class PersistUninstallResult {
        final int succeeded;
        final int rejected;
        final int timedOut;

        PersistUninstallResult(int succeeded, int rejected, int timedOut) {
            this.succeeded = succeeded;
            this.rejected = rejected;
            this.timedOut = timedOut;
        }
    }

    private static PersistUninstallResult persistHiddenAsUninstalled(Context ctx, DevicePolicyManager dpm, ComponentName admin) {
        // Clear any stale interrupt flag delivered before DEPROVISIONING was set so
        // settled.await() cannot abort immediately at 0 ms before commits finish.
        Thread.interrupted();
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        PackageManager pm = appCtx.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();

        // Targets: ONLY the packages THIS admin currently has hidden — found by
        // scanning installed packages for the hidden (uninstalled-for-user) state,
        // which MATCH_UNINSTALLED_PACKAGES exposes. This covers preset packages
        // hidden at enrollment AND apps the user hid via the dashboard drawer,
        // while honoring anything they deliberately unhid or never checked —
        // seeding with the raw preset here would force-uninstall packages the
        // user chose to keep.
        Set<String> targets = new HashSet<>();
        try {
            List<PackageInfo> installed = pm.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES);
            for (PackageInfo pi : installed) {
                if (pi == null || pi.packageName == null) continue;
                try {
                    if (dpm.isApplicationHidden(admin, pi.packageName)) {
                        targets.add(pi.packageName);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        if (targets.isEmpty()) return new PersistUninstallResult(0, 0, 0);

        // Real PendingIntent (NOT null): AOSP's uninstall() overload requires a
        // non-null statusReceiver on some Android builds/OEM skins — passing null
        // throws NPE there, which would silently skip the whole conversion. Each
        // session carries a per-run random token so API 26-32 external broadcasts
        // or delayed callbacks from an earlier run cannot spoof or cross-talk
        // with this CountDownLatch.
        final String runToken = UUID.randomUUID().toString();
        final CountDownLatch settled = new CountDownLatch(targets.size());
        final AtomicInteger succeeded = new AtomicInteger(0);
        final AtomicInteger rejected = new AtomicInteger(0);
        final BroadcastReceiver reporter = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (i == null || !runToken.equals(i.getStringExtra("run_token"))) {
                    return;
                }
                int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    succeeded.incrementAndGet();
                } else {
                    String failedPkg = i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
                    String detail = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    Log.w(TAG, "User-0 uninstall did not succeed for " + failedPkg
                        + " (status=" + status + ", msg=" + detail + ")");
                    rejected.incrementAndGet();
                }
                settled.countDown();
            }
        };
        final IntentFilter reportFilter = new IntentFilter("com.areole.dpc.UNINSTALL_COMPLETE");
        boolean registered = false;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(reporter, reportFilter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appCtx.registerReceiver(reporter, reportFilter);
            }
            registered = true;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to register uninstall status receiver: " + t.getMessage());
        }

        int committed = 0;
        for (String pkg : targets) {
            if (pkg == null || pkg.equals(appCtx.getPackageName())) {
                settled.countDown();
                continue;
            }
            // Unhide FIRST, then uninstall: clearDeviceOwnerApp() reverts ALL
            // setApplicationHidden state and unhiding a package REINSTALLS it
            // for user 0 — on-device testing showed packages whose uninstall
            // session was still pending at owner-removal came straight back.
            // With no hidden-by-admin state left for a package, the revert has
            // nothing to restore.
            try {
                dpm.setApplicationHidden(admin, pkg, false);
            } catch (Throwable ignored) {}
            boolean fired = false;
            try {
                // Package-scoped IMPLICIT intent, not an explicit component one:
                // the status receiver is a dynamically registered receiver, and
                // Android delivers explicit-component broadcasts only to the
                // manifest component — the latch would never count down and
                // deprovision would always burn the full wait timeout.
                // .setPackage() scopes the action to this app (and satisfies
                // Android 14+ explicitness requirements for FLAG_MUTABLE) while
                // run_token authenticates callbacks on API 26-32 as well.
                Intent intent = new Intent("com.areole.dpc.UNINSTALL_COMPLETE")
                    .setPackage(appCtx.getPackageName())
                    .putExtra("run_token", runToken);
                // FLAG_MUTABLE (not IMMUTABLE): PackageInstaller appends the
                // status extras via a fill-in intent, which immutable
                // PendingIntents reject. FLAG_CANCEL_CURRENT prevents stale reuse.
                int flags = PendingIntent.FLAG_CANCEL_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent result = PendingIntent.getBroadcast(appCtx, 4300 + committed, intent, flags);
                installer.uninstall(pkg, result.getIntentSender()); // device owner: silent uninstall for user 0
                committed++;
                fired = true;
            } catch (Throwable t) {
                Log.w(TAG, "PackageInstaller.uninstall failed for " + pkg + ": " + t.getMessage());
            }
            if (!fired) {
                rejected.incrementAndGet();
                settled.countDown(); // no session will report for this one
            }
        }
        try {
            if (registered) {
                // Scale wait budget to package count (15s floor, 45s cap) so slower
                // SoCs with 40+ hidden bloat packages finish PackageInstaller commits
                // BEFORE clearDeviceOwnerApp() revokes silent-uninstall authority.
                // Returns immediately once all sessions settle.
                long timeoutSec = Math.max(15L, Math.min(45L, targets.size() * 2L));
                settled.await(timeoutSec, TimeUnit.SECONDS);
            } else if (committed > 0) {
                // Receiver registration failed; wait briefly rather than burning the full
                // 15-45s timeout on a latch that cannot receive broadcasts.
                Thread.sleep(Math.min(5000L, committed * 150L));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (registered) {
                try {
                    appCtx.unregisterReceiver(reporter);
                } catch (Throwable ignored) {}
            }
        }
        int remaining = (int) Math.max(0L, settled.getCount());
        return new PersistUninstallResult(succeeded.get(), rejected.get(), remaining);
    }

    /**
     * Clean, non-destructive unenrollment:
     *   - Serialized by DEPROVISION_LOCK so overlapping triggers (double-tap,
     *     MainActivity poller, AreoleSyncJobService) can never clear Device Owner
     *     while another thread's PackageInstaller uninstalls are still settling.
     *   - Under DEVICE_OWNER: clears restrictions (without re-muting personal app
     *     notifications), converts hidden bloat into permanent user-0 uninstalls,
     *     then clears Device Owner while keeping user files, accounts, and settings.
     *   - Under WORK_PROFILE: removes only the managed profile container.
     */
    public static String deprovisionKeepPersonal(Context ctx) {
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        DevicePolicyManager dpm = (DevicePolicyManager) appCtx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        if (dpm == null) return "DPM unavailable";
        synchronized (DEPROVISION_LOCK) {
            String pkg = appCtx.getPackageName();
            String role = managementRole(appCtx);
            DEPROVISIONING.set(true);
            try {
                if ("DEVICE_OWNER".equals(role)) {
                    clearAllRestrictionsAndLabel(appCtx);
                    // Convert hidden bloat to permanent user-0 uninstalls BEFORE the owner
                    // is cleared — Android would otherwise restore every hidden app the
                    // moment this admin disappears, undoing the debloat.
                    PersistUninstallResult res = persistHiddenAsUninstalled(appCtx, dpm, adminComponent(appCtx));
                    try {
                        dpm.clearDeviceOwnerApp(pkg);
                    } catch (Throwable t) {
                        Log.w(TAG, "clearDeviceOwnerApp failed: " + t.getMessage());
                        return "Failed to clear Device Owner: " + t.getMessage();
                    }
                    StringBuilder msg = new StringBuilder();
                    msg.append("Cleared Device Owner cleanly (").append(res.succeeded)
                        .append(" bloat packages kept permanently uninstalled");
                    if (res.rejected > 0) {
                        msg.append("; ").append(res.rejected).append(" skipped/protected");
                    }
                    if (res.timedOut > 0) {
                        msg.append("; ").append(res.timedOut).append(" uninstall callbacks timed out");
                    }
                    msg.append("; personal data intact).");
                    String summary = msg.toString();
                    prefs(appCtx).edit().putString(KEY_LAST_SYNC, summary).commit();
                    return summary;
                }
                if ("WORK_PROFILE".equals(role) || "COPE_WORK_PROFILE".equals(role)) {
                    try {
                        dpm.wipeData(0);
                        WIPE_REQUESTED.set(true);
                        String summary = "Work Profile wipe initiated (Personal profile kept intact).";
                        prefs(appCtx).edit().putString(KEY_LAST_SYNC, summary).commit();
                        return summary;
                    } catch (Throwable t) {
                        return "Work Profile wipe failed: " + t.getMessage();
                    }
                }
                return "Device is already unprovisioned.";
            } finally {
                DEPROVISIONING.set(false);
                // Only cancel AreoleSyncJobService directly for external callers (e.g.,
                // MainActivity) once unprovisioned or profile wipe was requested. When
                // running inside AreoleSyncJobService's own worker thread, the JobService
                // calls jobFinished() first and cancels itself afterwards so JobScheduler
                // never fires onStopJob() -> interrupt() before commit() finishes.
                String postRole = managementRole(appCtx);
                if ((WIPE_REQUESTED.get() || "UNPROVISIONED".equals(postRole) || "NONE".equals(postRole))
                        && !AreoleSyncJobService.isRunningOnSyncJobThread()) {
                    AreoleSyncJobService.cancel(appCtx);
                }
            }
        }
    }

    public static String syncWithServer(Context ctx) {
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (SYNC_LOCK) {
            String role = managementRole(appCtx);
            if (DEPROVISIONING.get() || WIPE_REQUESTED.get()
                    || "UNPROVISIONED".equals(role) || "NONE".equals(role)) {
                return prefs(appCtx).getString(KEY_LAST_SYNC, "Device is unprovisioned");
            }
            String serverUrl = prefs(appCtx).getString(KEY_SERVER_URL, "");
            if (serverUrl == null || serverUrl.isEmpty()) {
                return "Offline / no server URL configured";
            }
            String base = serverUrl.endsWith("/") ? serverUrl.substring(0, serverUrl.length() - 1) : serverUrl;
            String devId = ensureDeviceId(appCtx);
            HttpURLConnection conn = null;
            try {
                JSONObject payload = new JSONObject();
                payload.put("device_id", devId);
                payload.put("token", prefs(appCtx).getString(KEY_TOKEN, ""));
                payload.put("username", prefs(appCtx).getString(KEY_USERNAME, "Owner"));
                payload.put("model", Build.MANUFACTURER + " " + Build.MODEL);
                payload.put("android_version", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
                payload.put("role", role);
                payload.put("user_hash", Process.myUserHandle().hashCode());
                payload.put("hidden_count", prefs(appCtx).getInt(KEY_HIDDEN_COUNT, 0));
                payload.put("installed_apps", collectAppInventory(appCtx));

                conn = (HttpURLConnection) new URL(base + "/api/device/checkin").openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] out = payload.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(out);
                }
                int code = conn.getResponseCode();
                StringBuilder sb = new StringBuilder();
                InputStream stream = code < 400 ? conn.getInputStream() : conn.getErrorStream();
                if (stream != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                }
                if (code >= 400) return "HTTP " + code;

                JSONObject resp = new JSONObject(sb.toString());
                JSONArray cmds = resp.optJSONArray("commands");
                String actionNote = "Synced";
                boolean ranDeprovision = false;
                if (cmds != null) {
                    for (int i = 0; i < cmds.length(); i++) {
                        if (DEPROVISIONING.get() || WIPE_REQUESTED.get()) {
                            break;
                        }
                        String liveRole = managementRole(appCtx);
                        if ("UNPROVISIONED".equals(liveRole) || "NONE".equals(liveRole)) {
                            break;
                        }
                        JSONObject c = cmds.optJSONObject(i);
                        if (c == null) continue;
                        String action = c.optString("action", "");
                        JSONObject cp = c.optJSONObject("payload");
                        if ("DEPROVISION_KEEP_PERSONAL".equals(action)) {
                            actionNote = deprovisionKeepPersonal(appCtx);
                            ranDeprovision = true;
                            break; // Stop processing queued commands once unenrollment runs.
                        } else if ("STRIP_BLOATWARE".equals(action)) {
                            int n = stripMotoBloatware(appCtx, null);
                            actionNote = "Hid " + n + " bloat packages";
                        } else if ("HIDE_PACKAGES".equals(action) || "UNHIDE_PACKAGES".equals(action)) {
                            boolean hide = "HIDE_PACKAGES".equals(action);
                            List<String> list = new ArrayList<>();
                            JSONArray arr = cp != null ? cp.optJSONArray("packages") : null;
                            if (arr != null) {
                                for (int j = 0; j < arr.length(); j++) list.add(arr.optString(j));
                            }
                            int n = setPackagesHidden(appCtx, list, hide);
                            actionNote = (hide ? "Hid " : "Unhid ") + n + " packages";
                        } else if ("CLEAR_RESTRICTIONS".equals(action)) {
                            clearAllRestrictionsAndLabel(appCtx);
                            actionNote = "Cleared restrictions";
                        } else if ("MUTE_NOTIFICATIONS".equals(action)) {
                            int m = muteNotificationsByDefault(appCtx);
                            actionNote = "Muted notifications for " + m + " apps";
                        } else if ("INSTALL_THINGINO".equals(action)) {
                            ThinginoInstallJobService.schedule(appCtx);
                            actionNote = "Scheduled Thingino v0.6.0 install job";
                        } else if ("APPLY_DISPLAY_DEFAULTS".equals(action)) {
                            actionNote = applyDisplayDefaults(appCtx);
                        }
                    }
                }
                // Guard against an in-flight HTTP check-in overwriting the deprovision
                // summary committed concurrently by MainActivity on another thread.
                String postRole = managementRole(appCtx);
                boolean stillManaged = !DEPROVISIONING.get() && !WIPE_REQUESTED.get()
                        && !"UNPROVISIONED".equals(postRole) && !"NONE".equals(postRole);
                if (stillManaged) {
                    prefs(appCtx).edit().putString(KEY_LAST_SYNC, actionNote).commit();
                } else if (!ranDeprovision) {
                    return prefs(appCtx).getString(KEY_LAST_SYNC, actionNote);
                }
                return actionNote;
            } catch (Throwable t) {
                return "Sync error: " + t.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
    }
}
