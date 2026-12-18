package com.dangi.rammonitor;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.StatFs;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RAM Monitor by Dangi
 * - Total / Free / Used RAM (har 2 second update)
 * - Internal storage free / total
 * - Haal mein use hue apps (Usage Access permission se) - tap karke App info / Force stop
 */
public class MainActivity extends Activity {

    private static final long RECENT_WINDOW_MS = 3L * 60 * 60 * 1000; // pichhle 3 ghante

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<AppRow> rows = new ArrayList<>();
    private boolean hindi = true;
    private int tick = 0;

    private TextView ramText, ramPct, storageText, appsHeader;
    private ProgressBar ramBar;
    private Button permButton;
    private AppAdapter adapter;

    static class AppRow {
        String pkg;
        String label;
        Drawable icon;
        long lastUsed;
        long fgMs;
        boolean system;
    }

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            updateRam();
            if (tick % 5 == 0) {      // apps list har 10 second
                updateApps();
            }
            tick++;
            handler.postDelayed(this, 2000);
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
        double gb = bytes / 1073741824.0;
        if (gb >= 1) {
            return String.format(Locale.US, "%.2f GB", gb);
        }
        return String.format(Locale.US, "%.0f MB", bytes / 1048576.0);
    }

    private static String mins(long ms) {
        long m = ms / 60000;
        if (m < 60) {
            return m + " min";
        }
        return (m / 60) + " h " + (m % 60) + " min";
    }

    private TextView label(String text, int sizeSp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(Color.rgb(33, 33, 33));
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return tv;
    }

    // ---------------------------------------------------------------- lifecycle
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences prefs = getSharedPreferences("settings", MODE_PRIVATE);
        hindi = prefs.getBoolean("hinglish", true);
        setTitle("RAM Monitor by Dangi");
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        tick = 0;
        handler.removeCallbacks(refresher);
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    // ---------------------------------------------------------------- UI
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(8));
        root.setBackgroundColor(Color.rgb(245, 246, 248));

        // language button
        Button lang = new Button(this);
        lang.setText(hindi ? "English" : "Hinglish");
        lang.setAllCaps(false);
        lang.setOnClickListener(v -> {
            getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("hinglish", !hindi).apply();
            recreate();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END;
        root.addView(lang, lp);

        // RAM card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackgroundColor(Color.WHITE);
        card.addView(label("RAM", 20, true));
        ramPct = label("", 34, true);
        card.addView(ramPct);
        ramBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ramBar.setMax(100);
        card.addView(ramBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
        ramText = label("", 15, false);
        ramText.setPadding(0, dp(8), 0, 0);
        card.addView(ramText);
        storageText = label("", 14, false);
        storageText.setPadding(0, dp(8), 0, 0);
        storageText.setTextColor(Color.rgb(90, 90, 90));
        card.addView(storageText);
        root.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // apps header + permission button
        appsHeader = label("", 16, true);
        appsHeader.setPadding(0, dp(14), 0, dp(6));
        root.addView(appsHeader);

        permButton = new Button(this);
        permButton.setAllCaps(false);
        permButton.setText(t("Usage Access ON karein (apps dekhne ke liye)", "Turn ON Usage Access (to see apps)"));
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
            AppRow r = rows.get(position);
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", r.pkg, null));
            startActivity(i);
        });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView note = label(t(
                "Note: Android 5.1 ke baad koi bhi normal app doosre apps ki asli running list aur unki RAM nahi dekh sakta. "
                        + "Isliye yahan 'haal mein use hue apps' dikhte hain. App pe tap karke uski Settings (Force stop) khulti hai. "
                        + "Har app ki asli RAM ke liye PC tool 'Android Debloater by Dangi' > 'Running apps + RAM' use karein.",
                "Note: Since Android 5.1 a normal app cannot see the real running list or RAM of other apps. "
                        + "So this shows 'recently used apps'. Tap an app to open its Settings (Force stop). "
                        + "For real per-app RAM, use the PC tool 'Android Debloater by Dangi' > 'Running apps + RAM'."),
                12, false);
        note.setTextColor(Color.rgb(110, 110, 110));
        note.setPadding(0, dp(6), 0, 0);
        root.addView(note);

        setContentView(root);
    }

    // ---------------------------------------------------------------- RAM + storage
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

        StringBuilder sb = new StringBuilder();
        sb.append(t("Total RAM:  ", "Total RAM:  ")).append(fmt(total)).append('\n');
        sb.append(t("Free (khaali):  ", "Free (available):  ")).append(fmt(free)).append('\n');
        sb.append(t("Use ho rahi:  ", "Used:  ")).append(fmt(used));
        if (mi.lowMemory) {
            sb.append('\n').append(t("(!) RAM bahut kam bachi hai", "(!) Memory is very low"));
        }
        ramText.setText(sb.toString());

        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            long sTotal = fs.getTotalBytes();
            long sFree = fs.getAvailableBytes();
            storageText.setText(t("Storage:  ", "Storage:  ") + fmt(sFree) + t(" khaali / ", " free / ") + fmt(sTotal));
        } catch (Exception e) {
            storageText.setText("");
        }
    }

    // ---------------------------------------------------------------- recently used apps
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

    private void updateApps() {
        if (!hasUsageAccess()) {
            permButton.setVisibility(View.VISIBLE);
            appsHeader.setText(t("Haal mein use hue apps: permission chahiye", "Recently used apps: permission needed"));
            rows.clear();
            adapter.notifyDataSetChanged();
            return;
        }
        permButton.setVisibility(View.GONE);

        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        long now = System.currentTimeMillis();
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        long dayStart = Math.min(c.getTimeInMillis(), now - RECENT_WINDOW_MS);

        Map<String, UsageStats> agg = usm.queryAndAggregateUsageStats(dayStart, now);
        PackageManager pm = getPackageManager();
        List<AppRow> fresh = new ArrayList<>();
        for (Map.Entry<String, UsageStats> e : agg.entrySet()) {
            UsageStats s = e.getValue();
            String p = e.getKey();
            if (p.equals(getPackageName())) continue;
            if (s.getLastTimeUsed() < now - RECENT_WINDOW_MS) continue;
            if (s.getTotalTimeInForeground() <= 0) continue;
            AppRow r = new AppRow();
            r.pkg = p;
            r.lastUsed = s.getLastTimeUsed();
            r.fgMs = s.getTotalTimeInForeground();
            try {
                ApplicationInfo ai = pm.getApplicationInfo(p, 0);
                r.label = pm.getApplicationLabel(ai).toString();
                r.icon = pm.getApplicationIcon(ai);
                r.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            } catch (PackageManager.NameNotFoundException ex) {
                continue;
            }
            fresh.add(r);
        }
        Collections.sort(fresh, (a, b) -> Long.compare(b.lastUsed, a.lastUsed));
        rows.clear();
        rows.addAll(fresh);
        adapter.notifyDataSetChanged();
        appsHeader.setText(t("Haal mein use hue apps (pichhle 3 ghante): ", "Recently used apps (last 3 hours): ") + rows.size());
    }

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
            row.setPadding(dp(6), dp(8), dp(6), dp(8));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(Color.WHITE);

            ImageView icon = new ImageView(MainActivity.this);
            icon.setImageDrawable(r.icon);
            row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(12), 0, 0, 0);
            TextView name = label(r.label + (r.system ? "  [System]" : ""), 15, true);
            TextView pkg = label(r.pkg, 12, false);
            pkg.setTextColor(Color.rgb(120, 120, 120));
            long ago = System.currentTimeMillis() - r.lastUsed;
            String when = ago < 60000 ? t("ABHI chal raha / abhi band hua", "Active now / just closed")
                    : t(mins(ago) + " pehle", mins(ago) + " ago");
            TextView info = label(when + "   |   " + t("Aaj screen pe: ", "Today on screen: ") + mins(r.fgMs), 13, false);
            info.setTextColor(ago < 60000 ? Color.rgb(46, 125, 50) : Color.rgb(70, 70, 70));
            col.addView(name);
            col.addView(pkg);
            col.addView(info);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            return row;
        }
    }
}
