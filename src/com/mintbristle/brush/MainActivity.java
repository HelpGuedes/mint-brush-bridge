package com.mintbristle.brush;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One screen: the brush, the glasses, and what happened. */
@SuppressLint({"MissingPermission", "SetTextI18n"})
public final class MainActivity extends Activity {
    // The same blues as the Mint Bristle Lens phone app.
    private static final int PAGE = 0xFFF5F8FB, CARD = 0xFFFCFDFE, SURFACE = 0xFFEBF1F6, LINE = 0xFFD5E0EA, HEADING = 0xFF12304D, TEXT = 0xFF27455F,
        QUIET = 0xFF506B85, ACCENT = 0xFF1D62A3;
    private static final String CHOSEN = "glasses";
    private static final String[] PRESSURE = {"", "Too light", "Good", "Too hard", "OK"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView brushState, brushDetail, glassesState, glassesDetail, log;
    private Button connect, stop;

    // ---- layout ----

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView text(String value, float size, int colour, boolean strong) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(colour);
        if (strong) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private GradientDrawable shape(int fill, int line, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(dp(1), line);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private Button button(String label, boolean primary, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTextColor(primary ? 0xFFFFFFFF : TEXT);
        button.setStateListAnimator(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33FFFFFF : 0x221D62A3), shape(primary ? ACCENT : SURFACE, primary ? ACCENT : LINE, 10), null));
        button.setOnClickListener(action);
        return button;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private void add(LinearLayout parent, View child, int height, int above) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height > 0 ? dp(height) : LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(above);
        parent.addView(child, params);
    }

    private LinearLayout card(LinearLayout parent, String title, int above) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(shape(CARD, LINE, 16));
        add(card, text(title, 13, QUIET, false), 0, 0);
        add(parent, card, 0, above);
        return card;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout page = column();
        page.setPadding(dp(16), dp(20), dp(16), dp(24));
        add(page, text("Mint Brush Bridge", 22, HEADING, true), 0, 0);
        add(page, text("Reads your Oral-B iO6 and passes it to Mint Bristle Lens on your glasses", 14, QUIET, false), 0, 4);

        LinearLayout brush = card(page, "Brush", 20);
        add(brush, brushState = text("", 20, HEADING, true), 0, 4);
        add(brush, brushDetail = text("", 14, TEXT, false), 0, 4);
        add(brush, connect = button("Connect to brush", true, v -> connect()), 48, 16);

        LinearLayout glasses = card(page, "Glasses", 12);
        add(glasses, glassesState = text("", 20, HEADING, true), 0, 4);
        add(glasses, glassesDetail = text("", 14, TEXT, false), 0, 4);
        add(glasses, button("Choose glasses", false, v -> { if (allowed()) chooseGlasses(); else ask(); }), 44, 16);

        add(page, stop = button("Stop", false, v -> startService(new Intent(this, BrushService.class).setAction(BrushService.STOP))), 44, 12);

        LinearLayout events = card(page, "Events", 12);
        log = text("", 12, TEXT, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        add(events, log, 0, 8);
        add(events, button("Copy events", false, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Mint Brush Bridge events", about() + BrushService.logText()));
            ((Button) v).setText("Copied");
            handler.postDelayed(() -> ((Button) v).setText("Copy events"), 2_000);
        }), 44, 12);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(PAGE);
        scroll.setFillViewport(true);
        scroll.addView(page);
        // Stay clear of the status and navigation bars.
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else view.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(scroll);
    }

    /** The first line of the copied events. */
    private String about() {
        String version = "?";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { /* this app is installed */ }
        return Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + ", Mint Brush Bridge " + version + "\n";
    }

    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { super.onPause(); handler.removeCallbacks(refresh); }

    private final Runnable refresh = new Runnable() {
        @Override public void run() { show(); handler.postDelayed(this, 300); }
    };

    private void set(TextView view, String value) { if (!value.contentEquals(view.getText())) view.setText(value); }

    private void show() {
        BrushService service = BrushService.running;
        int link = service == null ? 0 : service.brushLink();
        BrushCodec.Brush b = service == null ? new BrushCodec.Brush() : service.brush();
        boolean here = link == BrushReader.CONNECTED || link == BrushReader.HEARING;
        set(brushState, link == 0 ? "Not connected" : link == BrushReader.SEARCHING ? "Looking for your brush" : link == BrushReader.CONNECTING ? "Connecting"
            : b.activity == BrushCodec.BRUSHING ? String.format(Locale.ROOT, "Brushing %d:%02d", b.seconds / 60, b.seconds % 60)
            : b.activity == BrushCodec.PAUSED ? "Paused" : link == BrushReader.CONNECTED ? "Connected" : "Nearby");
        String detail = link == 0 ? "Wake the brush with its button and close the Oral-B app, then press Connect."
            : link == BrushReader.SEARCHING ? "Wake the brush with its button and keep it close. Close the Oral-B app." : "";
        if (here) {
            List<String> parts = new ArrayList<>();
            if (b.brushing() && b.pressure != BrushCodec.UNKNOWN) parts.add("Pressure: " + PRESSURE[b.pressure]);
            if (b.battery != BrushCodec.NONE) parts.add("Battery " + b.battery + "%");
            parts.add(link == BrushReader.CONNECTED ? "connected" : "read from its broadcasts");
            detail = String.join(", ", parts);
            if (link == BrushReader.HEARING && service.listenOnly()) detail += service.brushPaired()
                ? "\nIt keeps hanging up. Your phone has the brush paired, which it does not need: forget \"Oral-B Toothbrush\" in the Bluetooth settings, then press Connect."
                : "\nIt keeps hanging up, so pressure only shows OK or too hard. Press Connect to try again.";
        }
        set(brushDetail, detail);
        set(connect, link == BrushReader.CONNECTED ? "Reconnect" : "Connect to brush");

        int glasses = service == null ? GlassesLink.OFF : service.glassesState;
        BluetoothDevice device = allowed() ? chosenGlasses(this, adapter()) : null;
        set(glassesState, glasses == GlassesLink.CONNECTED ? "Connected" : glasses == GlassesLink.NO_PLUGIN ? "App not open on the glasses"
            : glasses == GlassesLink.WAITING ? "Ready" : glasses == GlassesLink.TRYING ? "Connecting" : device == null ? "None chosen" : "Not connected");
        set(glassesDetail, (device == null ? "Choose the glasses you paired with this phone." : name(device))
            + (glasses == GlassesLink.CONNECTED ? ", " + service.glassesHow : glasses == GlassesLink.NO_PLUGIN ? ". Open Mint Bristle Lens in the MemoMind app." : glasses == GlassesLink.WAITING ? ". Connects when you start brushing." : ""));
        stop.setVisibility(service == null ? View.GONE : View.VISIBLE);
        set(log, BrushService.logText().isEmpty() ? "Nothing yet" : firstLines(BrushService.logText(), 40));
    }

    private static String firstLines(String text, int count) {
        int at = -1;
        while (count-- > 0) { at = text.indexOf('\n', at + 1); if (at < 0) return text; }
        return text.substring(0, at);
    }

    // ---- actions ----

    private BluetoothAdapter adapter() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        return manager == null ? null : manager.getAdapter();
    }

    private void connect() {
        if (!allowed()) { ask(); return; }
        BluetoothAdapter adapter = adapter();
        if (adapter == null) { BrushService.log("this phone has no Bluetooth"); return; }
        if (!adapter.isEnabled()) { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 2); return; }
        if (chosenGlasses(this, adapter) == null && !adapter.getBondedDevices().isEmpty()) { chooseGlasses(); return; }
        BrushService.start(this, BrushService.CONNECT);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 2 && result == RESULT_OK) connect();
    }

    private void chooseGlasses() {
        BluetoothAdapter adapter = adapter();
        if (adapter == null) return;
        List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
        if (devices.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("No paired devices").setMessage("Pair the glasses in the MemoMind app first, with Bluetooth on.").setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[devices.size()];
        for (int i = 0; i < names.length; i++) names[i] = name(devices.get(i));
        new AlertDialog.Builder(this).setTitle("Which are your glasses?").setItems(names, (dialog, i) -> {
            getSharedPreferences("settings", MODE_PRIVATE).edit().putString(CHOSEN, devices.get(i).getAddress()).apply();
            BrushService.log("glasses chosen: " + names[i]);
            if (BrushService.running != null) BrushService.running.openGlasses(adapter);
            else connect();
        }).show();
    }

    private static String name(BluetoothDevice device) {
        String name = device.getName();
        return name == null || name.isEmpty() ? device.getAddress() : name;
    }

    /** The glasses picked before, as long as they are still paired. One MemoMind device needs no picking. */
    static BluetoothDevice chosenGlasses(Context context, BluetoothAdapter adapter) {
        if (adapter == null || !adapter.isEnabled()) return null;
        String chosen = context.getSharedPreferences("settings", MODE_PRIVATE).getString(CHOSEN, null);
        BluetoothDevice guess = null;
        int guesses = 0;
        for (BluetoothDevice device : adapter.getBondedDevices()) {
            if (device.getAddress().equals(chosen)) return device;
            if (name(device).toLowerCase(Locale.ROOT).contains("memo")) { guess = device; guesses++; }
        }
        return guesses == 1 ? guess : null;
    }

    // ---- permissions ----

    private String[] needed() {
        if (Build.VERSION.SDK_INT >= 33) return new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS};
        if (Build.VERSION.SDK_INT >= 31) return new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        return new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }

    /** Notifications are only nice to have. */
    private boolean allowed() {
        for (String permission : needed())
            if (!permission.equals("android.permission.POST_NOTIFICATIONS") && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private void ask() { requestPermissions(needed(), 1); }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (allowed()) { connect(); return; }
        boolean canAsk = false;
        for (String permission : needed()) canAsk |= shouldShowRequestPermissionRationale(permission);
        AlertDialog.Builder box = new AlertDialog.Builder(this).setTitle("Bluetooth is needed").setMessage("Without the Nearby devices permission this app cannot find the brush or the glasses.");
        if (!canAsk) box.setPositiveButton("Open settings", (d, w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))));
        else box.setPositiveButton("OK", null);
        box.show();
    }
}
