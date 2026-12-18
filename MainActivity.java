package com.dangi.rammonitor;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * RAM Monitor by Dangi  v1.1
 * - RAM / storage / battery (har 2 second)
 * - Apps: aaj ka screen time, kitni baar khola, aakhri use, data (Wi-Fi / Mobile), app ka size
 * - Sort, filter, search; app pe tap: Kholo, Force stop (App info), Background band, Uninstall, Play Store
 * - List har 2 second refresh (jab app khula ho)
 */
public class MainActivity extends Activity {

    private static final long REFRESH_MS = 2000;
    private static final long RECENT_WINDOW_MS = 3L * 60 * 60 * 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean loading = new AtomicBoolean(false);

    private final List<AppRow> rows = new ArrayList<>();
    // dheere badalne wali cheezein (har 10 second): data aur size
    private final Map<String, long[]> dataCache = new ConcurrentHashMap<>();   // pkg -> {wifi, mobile}
    private final Map<String, long[]> sizeCache = new ConcurrentHashMap<>();   // pkg -> {app, data, cache}
    private final Map<String, AppInfo> infoCache = new ConcurrentHashMap<>();
    private volatile long lastHeavy = 0;

    private boolean hindi = true;
    private int sortMode = 0;     // 0 aakhri use, 1 screen time, 2 kitni baar khola, 3 data, 4 size
    private int rangeMode = 0;    // 0 pichhle 3 ghante, 1 aaj ke saare, 2 aaj data use karne wale
    private String query = "";

    private TextView ramText, ramPct, storageText, batteryText, totalsText, appsHeader;
    private ProgressBar ramBar;
    private Button permButton;
    private AppAdapter adapter;

    static class AppInfo {
        String label;
        Drawable icon;
        boolean system;
    }

    static class AppRow {
        String pkg;
        String label;
        Drawable icon;
        boolean system;
        long lastUsed;
        long fgMs;
        int opens;
        long wifi;
        long mobile;
        long size;
        boolean onScreenNow;
    }

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            updateRam();
            updateBattery();
            loadAppsAsync();
            handler.postDelayed(this, REFRESH_MS);
        }
    };

    // ---------------------------------------------------------------- helpers
    private String t(String hi, String en) {
        return hindi ? hi : en;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String fmt(long bytes) {
        if (bytes <= 0) return "0";
        if (bytes >= 1073741824L) return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
        if (bytes >= 1048576L) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
    }

    private static String dur(long ms) {
        long m = ms / 60000;
        if (m < 1) return (ms / 1000) + " s";
        if (m < 60) return m + " min";
        return (m / 60) + " h " + (m % 60) + " min";
    }

    private TextView label(String text, int sizeSp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(Color.rgb(33, 33, 33));
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private Button smallButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        return b;
    }

    private static long dayStart() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    // ---------------------------------------------------------------- lifecycle
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
        hindi = prefs.getBoolean("hinglish", true);
        sortMode = prefs.getInt("sort", 0);
        rangeMode = prefs.getInt("range", 0);
        setTitle("RAM Monitor by Dangi");
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastHeavy = 0;
        handler.removeCallbacks(refresher);
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }

    private void savePrefs() {
        getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putInt("sort", sortMode).putInt("range", rangeMode).apply();
    }

    // ---------------------------------------------------------------- UI
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(6));
        root.setBackgroundColor(Color.rgb(245, 246, 248));

        // ---- upar: language + background band
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.END);
        Button killAll = smallButton(t("Sab background apps band karo", "Stop all background apps"));
        killAll.setOnClickListener(v -> confirmKillAll());
        Button lang = smallButton(hindi ? "English" : "Hinglish");
        lang.setOnClickListener(v -> {
            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("hinglish", !hindi).apply();
            recreate();
        });
        topRow.addView(killAll);
        topRow.addView(lang);
        root.addView(topRow);

        // ---- RAM card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(8), dp(12), dp(8));
        card.setBackgroundColor(Color.WHITE);
        LinearLayout pctRow = new LinearLayout(this);
        pctRow.setOrientation(LinearLayout.HORIZONTAL);
        pctRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView ramTitle = label("RAM  ", 18, true);
        ramPct = label("", 26, true);
        pctRow.addView(ramTitle);
        pctRow.addView(ramPct);
        card.addView(pctRow);
        ramBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ramBar.setMax(100);
        card.addView(ramBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)));
        ramText = label("", 14, false);
        card.addView(ramText);
        storageText = label("", 13, false);
        storageText.setTextColor(Color.rgb(80, 80, 80));
        card.addView(storageText);
        batteryText = label("", 13, false);
        batteryText.setTextColor(Color.rgb(80, 80, 80));
        card.addView(batteryText);
        root.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        totalsText = label("", 13, true);
        totalsText.setPadding(0, dp(6), 0, dp(2));
        totalsText.setTextColor(Color.rgb(21, 101, 192));
        root.addView(totalsText);

        // ---- filter / sort / search
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        Spinner range = new Spinner(this);
        ArrayAdapter<String> ra = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new String[]{
                t("Pichhle 3 ghante", "Last 3 hours"),
                t("Aaj ke saare", "All today"),
                t("Aaj data wale", "Used data today")});
        ra.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        range.setAdapter(ra);
        range.setSelection(rangeMode);
        range.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos != rangeMode) {
                    rangeMode = pos;
                    savePrefs();
                    loadAppsAsync();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> p) {
            }
        });
        Spinner sort = new Spinner(this);
        ArrayAdapter<String> sa = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new String[]{
                t("Sort: aakhri use", "Sort: last used"),
                t("Sort: screen time", "Sort: screen time"),
                t("Sort: kitni baar khola", "Sort: times opened"),
                t("Sort: data", "Sort: data"),
                t("Sort: app size", "Sort: app size")});
        sa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sort.setAdapter(sa);
        sort.setSelection(sortMode);
        sort.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos != sortMode) {
                    sortMode = pos;
                    savePrefs();
                    loadAppsAsync();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> p) {
            }
        });
        ctrl.addView(range, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ctrl.addView(sort, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(ctrl);

        EditText search = new EditText(this);
        search.setHint(t("App dhoondo...", "Search app..."));
        search.setSingleLine(true);
        search.setTextSize(14);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                loadAppsAsync();
            }
        });
        root.addView(search);

        appsHeader = label("", 14, true);
        appsHeader.setPadding(0, dp(4), 0, dp(4));
        root.addView(appsHeader);

        permButton = smallButton(t("Usage Access ON karein (apps / data dekhne ke liye)", "Turn ON Usage Access (to see apps / data)"));
        permButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        root.addView(permButton);

        ListView list = new ListView(this);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < rows.size()) showDetails(rows.get(position));
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView note = label(t(
                "Note: Android normal app ko doosre app ka asli Force stop nahi karne deta. 'Force stop' App info kholta hai (wahan ek tap). "
                        + "'Background band' app ke background process band karta hai. Asli per-app RAM ke liye PC tool 'Android Debloater by Dangi' use karein.",
                "Note: Android does not let a normal app truly force-stop other apps. 'Force stop' opens App info (one tap there). "
                        + "'Stop background' kills the app's background processes. For real per-app RAM use the PC tool 'Android Debloater by Dangi'."),
                11, false);
        note.setTextColor(Color.rgb(110, 110, 110));
        root.addView(note);

        setContentView(root);
    }

    // ---------------------------------------------------------------- RAM / storage / battery
    private void updateRam() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        long total = mi.totalMem;
        long free = mi.availMem;
        long used = total - free;
        int pct = total > 0 ? (int) (used * 100 / total) : 0;
        ramPct.setText(pct + "%  " + t("use", "used"));
        ramPct.setTextColor(pct >= 85 ? Color.rgb(211, 47, 47) : (pct >= 70 ? Color.rgb(230, 126, 34) : Color.rgb(46, 125, 50)));
        ramBar.setProgress(pct);
        String s = t("Total ", "Total ") + fmt(total) + "   |   " + t("Free ", "Free ") + fmt(free) + "   |   " + t("Use ", "Used ") + fmt(used);
        if (mi.lowMemory) s += "\n" + t("(!) RAM bahut kam bachi hai", "(!) Memory is very low");
        ramText.setText(s);
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            storageText.setText(t("Storage: ", "Storage: ") + fmt(fs.getAvailableBytes()) + t(" khaali / ", " free / ") + fmt(fs.getTotalBytes()));
        } catch (Exception e) {
            storageText.setText("");
        }
    }

    private void updateBattery() {
        try {
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return;
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int pct = scale > 0 ? level * 100 / scale : level;
            long up = SystemClock.elapsedRealtime();
            batteryText.setText(t("Battery: ", "Battery: ") + pct + "%"
                    + (plugged != 0 ? t(" (charge ho raha)", " (charging)") : "")
                    + "   |   " + String.format(Locale.US, "%.1f", temp / 10.0) + " C"
                    + "   |   " + t("Phone chalu: ", "Uptime: ") + dur(up));
        } catch (Exception e) {
            batteryText.setText("");
        }
    }

    // ---------------------------------------------------------------- permission
    private boolean hasUsageAccess() {
        AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        int mode;
        if (Build.VERSION.SDK_INT >= 29) {
            mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
        } else {
            mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
        }
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    // ---------------------------------------------------------------- apps (background thread)
    private void loadAppsAsync() {
        if (!hasUsageAccess()) {
            permButton.setVisibility(View.VISIBLE);
            appsHeader.setText(t("Apps: Usage Access permission chahiye", "Apps: Usage Access permission needed"));
            totalsText.setText("");
            rows.clear();
            adapter.notifyDataSetChanged();
            return;
        }
        permButton.setVisibility(View.GONE);
        if (!loading.compareAndSet(false, true)) return;
        final int sMode = sortMode;
        final int rMode = rangeMode;
        final String q = query;
        worker.execute(() -> {
            List<AppRow> result = new ArrayList<>();
            long[] totals = new long[3];
            try {
                result = collect(sMode, rMode, q, totals);
            } catch (Exception ignored) {
            } finally {
                final List<AppRow> fin = result;
                handler.post(() -> {
                    rows.clear();
                    rows.addAll(fin);
                    adapter.notifyDataSetChanged();
                    appsHeader.setText(t("Apps: ", "Apps: ") + fin.size()
                            + t("   (har 2 second update)", "   (updates every 2 s)"));
                    totalsText.setText(t("Aaj screen time: ", "Screen time today: ") + dur(totals[0])
                            + "   |   " + t("Data aaj: Wi-Fi ", "Data today: Wi-Fi ") + fmt(totals[1])
                            + ", Mobile " + fmt(totals[2]));
                    loading.set(false);
                });
            }
        });
    }

    private AppInfo info(PackageManager pm, String pkg) {
        AppInfo ai = infoCache.get(pkg);
        if (ai != null) return ai;
        try {
            ApplicationInfo a = pm.getApplicationInfo(pkg, 0);
            ai = new AppInfo();
            ai.label = pm.getApplicationLabel(a).toString();
            ai.icon = pm.getApplicationIcon(a);
            ai.system = (a.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            infoCache.put(pkg, ai);
            return ai;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /** background thread pe chalta hai */
    private List<AppRow> collect(int sMode, int rMode, String q, long[] totals) {
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        PackageManager pm = getPackageManager();
        long now = System.currentTimeMillis();
        long day = dayStart();
        String me = getPackageName();

        // 1. screen time + aakhri use (aaj)
        Map<String, UsageStats> agg = usm.queryAndAggregateUsageStats(day, now);

        // 2. kitni baar khola + abhi screen pe kaun (events se)
        Map<String, Integer> opens = new HashMap<>();
        String lastFg = null;
        String current = null;
        try {
            UsageEvents ev = usm.queryEvents(day, now);
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                String p = e.getPackageName();
                int type = e.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    if (!p.equals(lastFg)) {
                        Integer n = opens.get(p);
                        opens.put(p, n == null ? 1 : n + 1);
                    }
                    lastFg = p;
                    current = p;
                } else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND) {
                    if (p.equals(current)) current = null;
                }
            }
        } catch (Exception ignored) {
        }

        // 3. data + size: har 10 second (bhaari)
        if (now - lastHeavy > 10000) {
            lastHeavy = now;
            refreshData(day, now);
        }

        // 4. rows
        Map<String, AppRow> map = new HashMap<>();
        for (Map.Entry<String, UsageStats> en : agg.entrySet()) {
            UsageStats s = en.getValue();
            if (s.getTotalTimeInForeground() <= 0) continue;
            AppRow r = new AppRow();
            r.pkg = en.getKey();
            r.lastUsed = s.getLastTimeUsed();
            r.fgMs = s.getTotalTimeInForeground();
            map.put(r.pkg, r);
        }
        for (Map.Entry<String, long[]> en : dataCache.entrySet()) {
            AppRow r = map.get(en.getKey());
            if (r == null && rMode == 2 && (en.getValue()[0] + en.getValue()[1]) > 0) {
                r = new AppRow();
                r.pkg = en.getKey();
                map.put(r.pkg, r);
            }
            if (r != null) {
                r.wifi = en.getValue()[0];
                r.mobile = en.getValue()[1];
            }
        }

        List<AppRow> out = new ArrayList<>();
        for (AppRow r : map.values()) {
            totals[0] += r.fgMs;
            totals[1] += r.wifi;
            totals[2] += r.mobile;
            if (r.pkg.equals(me)) continue;
            if (rMode == 0 && r.lastUsed < now - RECENT_WINDOW_MS) continue;
            if (rMode == 2 && (r.wifi + r.mobile) <= 0) continue;
            AppInfo ai = info(pm, r.pkg);
            if (ai == null) continue;
            r.label = ai.label;
            r.icon = ai.icon;
            r.system = ai.system;
            Integer n = opens.get(r.pkg);
            r.opens = n == null ? 0 : n;
            long[] sz = sizeCache.get(r.pkg);
            r.size = sz == null ? 0 : sz[0] + sz[1] + sz[2];
            r.onScreenNow = r.pkg.equals(current);
            if (!q.isEmpty() && !r.label.toLowerCase(Locale.ROOT).contains(q) && !r.pkg.toLowerCase(Locale.ROOT).contains(q)) continue;
            out.add(r);
        }
        // naye apps ka size agli baar ke liye
        if (Build.VERSION.SDK_INT >= 26) {
            for (AppRow r : out) {
                if (!sizeCache.containsKey(r.pkg)) sizeCache.put(r.pkg, appSize(r.pkg));
            }
        }

        switch (sMode) {
            case 1:
                Collections.sort(out, (a, b) -> Long.compare(b.fgMs, a.fgMs));
                break;
            case 2:
                Collections.sort(out, (a, b) -> Integer.compare(b.opens, a.opens));
                break;
            case 3:
                Collections.sort(out, (a, b) -> Long.compare(b.wifi + b.mobile, a.wifi + a.mobile));
                break;
            case 4:
                Collections.sort(out, (a, b) -> Long.compare(b.size, a.size));
                break;
            default:
                Collections.sort(out, (a, b) -> Long.compare(b.lastUsed, a.lastUsed));
        }
        return out;
    }

    private void refreshData(long start, long end) {
        PackageManager pm = getPackageManager();
        Map<Integer, long[]> byUid = new HashMap<>();
        NetworkStatsManager nsm = (NetworkStatsManager) getSystemService(Context.NETWORK_STATS_SERVICE);
        int[] types = {ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE};
        for (int i = 0; i < types.length; i++) {
            NetworkStats ns = null;
            try {
                ns = nsm.querySummary(types[i], null, start, end);
                NetworkStats.Bucket b = new NetworkStats.Bucket();
                while (ns.hasNextBucket()) {
                    ns.getNextBucket(b);
                    long[] v = byUid.get(b.getUid());
                    if (v == null) {
                        v = new long[2];
                        byUid.put(b.getUid(), v);
                    }
                    v[i] += b.getRxBytes() + b.getTxBytes();
                }
            } catch (Exception ignored) {
                // purane Android pe Mobile data ke liye phone permission chahiye - tab sirf Wi-Fi
            } finally {
                if (ns != null) ns.close();
            }
        }
        Map<String, long[]> fresh = new HashMap<>();
        for (Map.Entry<Integer, long[]> en : byUid.entrySet()) {
            String[] pkgs = pm.getPackagesForUid(en.getKey());
            if (pkgs == null || pkgs.length == 0) continue;
            // ek UID ke kai packages ho sakte hain - pehle wale ko do
            fresh.put(pkgs[0], en.getValue());
        }
        dataCache.clear();
        dataCache.putAll(fresh);
        if (Build.VERSION.SDK_INT >= 26) {
            for (String p : new ArrayList<>(sizeCache.keySet())) {
                sizeCache.put(p, appSize(p));
            }
        }
    }

    private long[] appSize(String pkg) {
        long[] out = new long[3];
        if (Build.VERSION.SDK_INT < 26) return out;
        try {
            StorageStatsManager ssm = (StorageStatsManager) getSystemService(Context.STORAGE_STATS_SERVICE);
            StorageStats st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle());
            out[0] = st.getAppBytes();
            out[1] = st.getDataBytes();
            out[2] = st.getCacheBytes();
        } catch (Exception ignored) {
        }
        return out;
    }

    // ---------------------------------------------------------------- actions
    private void openAppInfo(String pkg) {
        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)));
    }

    private void killBackground(String pkg) {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        am.killBackgroundProcesses(pkg);
    }

    private void confirmKillAll() {
        new AlertDialog.Builder(this)
                .setTitle(t("Sab background apps band karein?", "Stop all background apps?"))
                .setMessage(t("Aapke install kiye saare apps ke background process band honge. System apps ko nahi chheda jayega. "
                                + "Android kuch apps ko khud dobara chala sakta hai.",
                        "Background processes of all your installed apps will be stopped. System apps are not touched. "
                                + "Android may restart some apps by itself."))
                .setPositiveButton(t("Haan, band karo", "Yes, stop"), (d, w) -> {
                    long before = availMem();
                    int n = 0;
                    PackageManager pm = getPackageManager();
                    for (ApplicationInfo a : pm.getInstalledApplications(0)) {
                        if ((a.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                        if (a.packageName.equals(getPackageName())) continue;
                        killBackground(a.packageName);
                        n++;
                    }
                    final int count = n;
                    handler.postDelayed(() -> {
                        long freed = availMem() - before;
                        Toast.makeText(this, t(count + " apps band kiye. RAM khaali hui: ", count + " apps stopped. RAM freed: ")
                                + fmt(Math.max(0, freed)), Toast.LENGTH_LONG).show();
                        updateRam();
                    }, 1500);
                })
                .setNegativeButton(t("Nahi", "No"), null)
                .show();
    }

    private long availMem() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem;
    }

    private void showDetails(AppRow r) {
        long[] sz = sizeCache.get(r.pkg);
        if (sz == null) sz = appSize(r.pkg);
        StringBuilder sb = new StringBuilder();
        sb.append(r.pkg).append(r.system ? "  [System]" : "").append("\n\n");
        sb.append(t("Aaj screen time: ", "Screen time today: ")).append(dur(r.fgMs)).append('\n');
        sb.append(t("Aaj kitni baar khola: ", "Opened today: ")).append(r.opens).append('\n');
        if (r.lastUsed > 0) {
            sb.append(t("Aakhri use: ", "Last used: ")).append(dur(System.currentTimeMillis() - r.lastUsed)).append(t(" pehle", " ago")).append('\n');
        }
        sb.append(t("Data aaj: Wi-Fi ", "Data today: Wi-Fi ")).append(fmt(r.wifi)).append(", Mobile ").append(fmt(r.mobile)).append('\n');
        if (Build.VERSION.SDK_INT >= 26) {
            sb.append(t("Size: app ", "Size: app ")).append(fmt(sz[0])).append(t(", data ", ", data ")).append(fmt(sz[1]))
                    .append(", cache ").append(fmt(sz[2])).append('\n');
        }
        if (r.onScreenNow) sb.append(t("\nAbhi screen pe / abhi band hua", "\nOn screen now / just closed"));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        TextView msg = label(sb.toString(), 14, false);
        box.addView(msg);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(r.label)
                .setIcon(r.icon)
                .setNegativeButton(t("Band", "Close"), null)
                .create();

        Button open = smallButton(t("App kholo", "Open app"));
        open.setOnClickListener(v -> {
            Intent li = getPackageManager().getLaunchIntentForPackage(r.pkg);
            if (li != null) startActivity(li);
            else Toast.makeText(this, t("Is app ko khola nahi ja sakta", "This app cannot be opened"), Toast.LENGTH_SHORT).show();
            dlg.dismiss();
        });
        Button force = smallButton(t("Force stop (App info)", "Force stop (App info)"));
        force.setOnClickListener(v -> {
            openAppInfo(r.pkg);
            dlg.dismiss();
        });
        Button bg = smallButton(t("Background band karo", "Stop background"));
        bg.setOnClickListener(v -> {
            long before = availMem();
            killBackground(r.pkg);
            handler.postDelayed(() -> Toast.makeText(this, t("Band kiya. RAM khaali hui: ", "Stopped. RAM freed: ")
                    + fmt(Math.max(0, availMem() - before)), Toast.LENGTH_SHORT).show(), 1000);
            dlg.dismiss();
        });
        Button play = smallButton("Play Store");
        play.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + r.pkg)));
            } catch (Exception e) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + r.pkg)));
            }
            dlg.dismiss();
        });
        box.addView(open);
        box.addView(force);
        box.addView(bg);
        box.addView(play);
        if (!r.system) {
            Button un = smallButton(t("Uninstall", "Uninstall"));
            un.setTextColor(Color.rgb(198, 40, 40));
            un.setOnClickListener(v -> {
                startActivity(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", r.pkg, null)));
                dlg.dismiss();
            });
            box.addView(un);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        dlg.setView(sv);
        dlg.show();
    }

    // ---------------------------------------------------------------- list
    private class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            AppRow r = rows.get(position);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(6), dp(7), dp(6), dp(7));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(r.onScreenNow ? Color.rgb(232, 245, 233) : Color.WHITE);

            ImageView icon = new ImageView(MainActivity.this);
            icon.setImageDrawable(r.icon);
            row.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(10), 0, 0, 0);
            TextView name = label(r.label + (r.system ? "  [System]" : ""), 15, true);
            long ago = System.currentTimeMillis() - r.lastUsed;
            String when = r.lastUsed <= 0 ? "-" : (r.onScreenNow ? t("ABHI screen pe", "On screen now")
                    : (ago < 60000 ? t("abhi band hua", "just closed") : t(dur(ago) + " pehle", dur(ago) + " ago")));
            TextView line1 = label(t("Screen: ", "Screen: ") + dur(r.fgMs) + "   |   "
                    + r.opens + t(" baar khola", " opens") + "   |   " + when, 12, false);
            line1.setTextColor(r.onScreenNow ? Color.rgb(46, 125, 50) : Color.rgb(60, 60, 60));
            TextView line2 = label("Wi-Fi " + fmt(r.wifi) + "   |   Mobile " + fmt(r.mobile)
                    + (r.size > 0 ? "   |   " + t("Size ", "Size ") + fmt(r.size) : ""), 12, false);
            line2.setTextColor(Color.rgb(100, 100, 100));
            col.addView(name);
            col.addView(line1);
            col.addView(line2);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return row;
        }
    }
}
