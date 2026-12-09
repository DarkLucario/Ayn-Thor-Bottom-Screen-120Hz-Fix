package com.thor.fix120hz;

import android.app.ActionBar;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    static {
        System.loadLibrary("thor_120hz");
    }

    private static final int REQUEST_SAVE_SH = 4101;
    private static final int REQUEST_LOAD_SH = 4102;
    private static final String PREF_BOTTOM_CURVE = "bottom_curve_values_v1";
    private static final String PREF_TOP_CURVE = "top_curve_values_v1";
    private String pendingShScript;
    private boolean pendingLoadTop;

    private native int[] nativeStockCurves();
    private native int[] nativeComputeCurves(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );
    private native String nativeBuildApplyCmd(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite,
        boolean withInit
    );
    private native String nativeBuildRestore60Cmd();
    private native String nativeBuildShScript(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );
    private native double[] nativeParseShCurves(String contents);
    private native String nativeBakeDtbo(
        String inImg, String outImg, String dtsiOut,
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );

    private native int[] nativeTopStockCurves();
    private native int[] nativeTopComputeCurves(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );
    private native String nativeTopBuildApplyCmd(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );
    private native String nativeTopBuildShScript(
        double master,
        double rLow, double rMid, double rHigh, double rWhite,
        double gLow, double gMid, double gHigh, double gWhite,
        double bLow, double bMid, double bHigh, double bWhite
    );
    private native double[] nativeTopParseShCurves(String contents);

    private final int[] valsBottom = new int[]{
        75, // master (75 = 1.000 stock)
        44, 48, 51, 51, // R low (1), mid (9), high (19), white (33)
        29, 40, 50, 51, // G low (1), mid (9), high (19), white (33)
        36, 44, 51, 52  // B low (1), mid (9), high (19), white (33)
    };
    private final int[] valsTop = new int[]{
        75,
        75, 75, 75, 75,
        75, 75, 75, 75,
        75, 75, 75, 75
    };

    private boolean isTopTab = false;
    private Button tabBottomBtn;
    private Button tabTopBtn;
    private Button initBtn;
    private LinearLayout row2Layout;
    private LinearLayout row3Layout;
    private SeekBar[] bars = new SeekBar[13];
    private TextView[] valLabels = new TextView[13];
    private TextView[] sliderNameLabels = new TextView[13];
    private LinearLayout[] sliderRows = new LinearLayout[13];
    private CurveView curveView;
    private CheckBox autoBox;
    private CheckBox bgBox;
    private CheckBox wakeBox;
    private TextView statusText;
    private int[] stockCurves;
    private int[] topStockCurves;
    private volatile boolean busy = false;
    private volatile boolean pendingLive = false;

    private int[] activeVals() {
        return isTopTab ? valsTop : valsBottom;
    }

    private double s(int[] v, int idx) {
        return v[idx] / 75.0;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        stockCurves = nativeStockCurves();
        topStockCurves = nativeTopStockCurves();
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        restoreCurveValues(prefs.getString(PREF_BOTTOM_CURVE, null), valsBottom);
        restoreCurveValues(prefs.getString(PREF_TOP_CURVE, null), valsTop);

        ActionBar ab = getActionBar();
        if (ab != null) {
            TextView abTitle = new TextView(this);
            abTitle.setText("Thor Rescreen");
            abTitle.setTextSize(19f);
            abTitle.setTextColor(0xFFFFFFFF);
            abTitle.setGravity(Gravity.CENTER);
            ab.setDisplayShowCustomEnabled(true);
            ab.setDisplayShowTitleEnabled(false);
            ab.setCustomView(abTitle, new ActionBar.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER
            ));
        }

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 28, 28, 28);
        scroll.addView(root);

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabBottomBtn = addBtn(tabRow, "Bottom (CH13726A)", () -> switchTab(false));
        tabTopBtn = addBtn(tabRow, "Top (ICNA3520)", () -> switchTab(true));
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tabLp.bottomMargin = 26;
        root.addView(tabRow, tabLp);

        curveView = new CurveView(this);
        curveView.setFocusable(false);
        LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 300
        );
        cvLp.bottomMargin = 16;
        root.addView(curveView, cvLp);

        String[] names = new String[]{
            "Master Brightness",
            "Red Low", "Red Mid", "Red High", "Red White",
            "Green Low", "Green Mid", "Green High", "Green White",
            "Blue Low", "Blue Mid", "Blue High", "Blue White"
        };
        String[] sectionTitles = new String[]{
            "Master Brightness", "White", "Red", "Green", "Blue"
        };
        int[][] sectionIndices = new int[][]{
            new int[]{0},
            new int[]{4, 8, 12},
            new int[]{1, 2, 3},
            new int[]{5, 6, 7},
            new int[]{9, 10, 11}
        };

        for (int sec = 0; sec < sectionTitles.length; sec++) {
            if (sec > 0) {
                addDivider(root);
            }
            TextView secHdr = new TextView(this);
            secHdr.setText(sectionTitles[sec]);
            secHdr.setTextSize(14f);
            secHdr.setTextColor(0xFFAAAACC);
            secHdr.setPadding(0, 2, 0, 6);
            root.addView(secHdr);

            for (int idx : sectionIndices[sec]) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);

                TextView lbl = new TextView(this);
                lbl.setText(names[idx]);
                lbl.setWidth(360);
                sliderNameLabels[idx] = lbl;
                row.addView(lbl);

                TextView vLbl = new TextView(this);
                vLbl.setText(String.valueOf(valsBottom[idx]));
                vLbl.setWidth(110);
                valLabels[idx] = vLbl;
                row.addView(vLbl);

                SeekBar sb = new SeekBar(this);
                sb.setMax(99); // 1..100
                sb.setKeyProgressIncrement(1);
                sb.setFocusable(true);
                sb.setProgress(valsBottom[idx] - 1);
                LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                row.addView(sb, sbLp);
                bars[idx] = sb;

                sb.setOnFocusChangeListener((v, hasFocus) ->
                    row.setBackgroundColor(hasFocus ? 0xFF28324A : 0x00000000));

                sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                        if (fromUser) {
                            int[] cur = activeVals();
                            cur[idx] = progress + 1;
                            if (isTopTab && (idx == 2 || idx == 6 || idx == 10)) cur[idx + 1] = cur[idx];
                            persistCurveValues(isTopTab);
                            syncWakeCommands();
                            valLabels[idx].setText(String.valueOf(cur[idx]));
                            refreshPlot();
                            if (autoBox.isChecked()) requestLiveApply();
                        }
                    }
                    @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                    @Override public void onStopTrackingTouch(SeekBar seekBar) {
                        if (autoBox.isChecked()) requestLiveApply();
                    }
                });

                root.addView(row);
                sliderRows[idx] = row;
            }
        }

        addDivider(root);

        autoBox = new CheckBox(this);
        autoBox.setText("Live apply while dragging");
        autoBox.setChecked(prefs.getBoolean("live_apply", true));
        autoBox.setOnCheckedChangeListener((button, checked) ->
            prefs.edit().putBoolean("live_apply", checked).apply());
        autoBox.setFocusable(true);
        autoBox.setOnFocusChangeListener((v, hasFocus) ->
            autoBox.setBackgroundColor(hasFocus ? 0xFF28324A : 0x00000000));
        root.addView(autoBox);

        bgBox = new CheckBox(this);
        bgBox.setText("Keep alive in background");
        bgBox.setChecked(getPreferences(MODE_PRIVATE).getBoolean("bg_service", true));
        bgBox.setFocusable(true);
        bgBox.setOnFocusChangeListener((v, hasFocus) ->
            bgBox.setBackgroundColor(hasFocus ? 0xFF28324A : 0x00000000));
        bgBox.setOnCheckedChangeListener((b, checked) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("bg_service", checked).apply();
            updateBgService(checked);
        });
        root.addView(bgBox);

        wakeBox = new CheckBox(this);
        wakeBox.setText("Auto re-apply on screen wake");
        wakeBox.setChecked(getPreferences(MODE_PRIVATE).getBoolean("reapply_wake", false));
        wakeBox.setFocusable(true);
        wakeBox.setOnFocusChangeListener((v, hasFocus) ->
            wakeBox.setBackgroundColor(hasFocus ? 0xFF28324A : 0x00000000));
        wakeBox.setOnCheckedChangeListener((b, checked) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("reapply_wake", checked).apply();
            syncWakeCommands();
        });
        root.addView(wakeBox);

        addDivider(root);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        initBtn = addBtn(row1, "Init 120Hz", () -> applyCurve(true));
        addBtn(row1, "Apply", () -> applyCurve(false));
        addBtn(row1, "Load Saved", this::loadSaved);
        addBtn(row1, "Stock", this::resetStock);
        root.addView(row1);

        row2Layout = new LinearLayout(this);
        row2Layout.setOrientation(LinearLayout.HORIZONTAL);
        addBtn(row2Layout, "Restore 60Hz", this::restore60Hz);
        addBtn(row2Layout, "Save .sh", this::saveSh);
        addBtn(row2Layout, "Bake DTBO", this::bakeDtbo);
        addBtn(row2Layout, "Flash DTBO", this::confirmFlashDtbo);
        root.addView(row2Layout);

        row3Layout = new LinearLayout(this);
        row3Layout.setOrientation(LinearLayout.HORIZONTAL);
        addBtn(row3Layout, "Save Top .sh", this::saveSh);
        root.addView(row3Layout);

        statusText = new TextView(this);
        statusText.setText("Ready (Rust JNI loaded). Tap 'Init 120Hz' after boot/wake.");
        statusText.setPadding(0, 14, 0, 0);
        root.addView(statusText);

        setContentView(scroll);
        switchTab(prefs.getBoolean("active_top_tab", false));
        bars[0].requestFocus();
        syncWakeCommands();
        if (bgBox.isChecked()) updateBgService(true);
    }

    private void updateBgService(boolean enable) {
        Intent svc = new Intent(this, RescreenService.class);
        if (enable) {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 100);
            }
            startForegroundService(svc);
        } else {
            stopService(svc);
        }
    }

    private void syncWakeCommands() {
        boolean on = wakeBox != null && wakeBox.isChecked();
        String bCmd = nativeBuildApplyCmd(
            s(valsBottom, 0),
            s(valsBottom, 1), s(valsBottom, 2), s(valsBottom, 3), s(valsBottom, 4),
            s(valsBottom, 5), s(valsBottom, 6), s(valsBottom, 7), s(valsBottom, 8),
            s(valsBottom, 9), s(valsBottom, 10), s(valsBottom, 11), s(valsBottom, 12),
            true
        );
        String tCmd = nativeTopBuildApplyCmd(
            s(valsTop, 0),
            s(valsTop, 1), s(valsTop, 2), s(valsTop, 3), s(valsTop, 4),
            s(valsTop, 5), s(valsTop, 6), s(valsTop, 7), s(valsTop, 8),
            s(valsTop, 9), s(valsTop, 10), s(valsTop, 11), s(valsTop, 12)
        );
        RescreenService.setWakeState(on, bCmd, tCmd);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_L1) {
                if (isTopTab) switchTab(false);
                return true;
            }
            if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_R1) {
                if (!isTopTab) switchTab(true);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private StateListDrawable makeButtonBg() {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0xFF36496E);
        focused.setCornerRadius(10f);
        focused.setStroke(4, 0xFF77BBFF);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(0xFF4A628F);
        pressed.setCornerRadius(10f);
        pressed.setStroke(4, 0xFFFFFFFF);

        GradientDrawable activeTab = new GradientDrawable();
        activeTab.setColor(0xFF2B4C7E);
        activeTab.setCornerRadius(10f);
        activeTab.setStroke(2, 0xFF5599FF);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0xFF24242E);
        normal.setCornerRadius(10f);
        normal.setStroke(2, 0xFF3A3A48);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{-android.R.attr.state_enabled}, activeTab);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private void addDivider(LinearLayout parent) {
        View div = new View(this);
        div.setBackgroundColor(0xFF333340);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 2
        );
        divLp.topMargin = 14;
        divLp.bottomMargin = 10;
        parent.addView(div, divLp);
    }

    private Button addBtn(LinearLayout parent, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setTextColor(0xFFFFFFFF);
        b.setBackground(makeButtonBg());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(4, 4, 4, 4);
        parent.addView(b, lp);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void switchTab(boolean top) {
        isTopTab = top;
        getPreferences(MODE_PRIVATE).edit().putBoolean("active_top_tab", top).apply();
        syncPanelControls();
        tabBottomBtn.setEnabled(top);
        tabTopBtn.setEnabled(!top);
        initBtn.setVisibility(top ? android.view.View.GONE : android.view.View.VISIBLE);
        row2Layout.setVisibility(top ? android.view.View.GONE : android.view.View.VISIBLE);
        row3Layout.setVisibility(top ? android.view.View.VISIBLE : android.view.View.GONE);
        syncSliders();
        statusText.setText(top
            ? "Top Screen (ICNA3520 / DSI-1): Low tap 0, Mid tap 9, White tap 19. 75 = Stock."
            : "Bottom Screen (CH13726A / DSI-2): 75 = Stock. Tap 'Init 120Hz' after boot/wake.");
    }

    private void syncPanelControls() {
        String[] colors = new String[]{"Red", "Green", "Blue"};
        for (int channel = 0; channel < colors.length; channel++) {
            int base = 1 + channel * 4;
            sliderNameLabels[base].setText(colors[channel] + " Low (tap " + (isTopTab ? "0" : "1") + ")");
            sliderNameLabels[base + 1].setText(colors[channel] + " Mid (tap 9)");
            sliderNameLabels[base + 2].setText(colors[channel] + " High (tap 19)");
            sliderNameLabels[base + 3].setText(colors[channel] + " White (tap " + (isTopTab ? "19" : "33") + ")");
            sliderRows[base + 2].setVisibility(isTopTab ? View.GONE : View.VISIBLE);
            if (isTopTab) {
                valsTop[base + 2] = valsTop[base + 1];
            }
        }
    }

    private void refreshPlot() {
        int[] v = activeVals();
        if (isTopTab) {
            int[] act = nativeTopComputeCurves(
                s(v, 0),
                s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                s(v, 9), s(v, 10), s(v, 11), s(v, 12)
            );
            curveView.setCurves(topStockCurves, act, 20, 2047f);
        } else {
            int[] act = nativeComputeCurves(
                s(v, 0),
                s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                s(v, 9), s(v, 10), s(v, 11), s(v, 12)
            );
            curveView.setCurves(stockCurves, act, 34, 1023f);
        }
    }

    private void syncSliders() {
        int[] v = activeVals();
        for (int i = 0; i < 13; i++) {
            bars[i].setProgress(Math.max(0, Math.min(99, v[i] - 1)));
            valLabels[i].setText(String.valueOf(v[i]));
        }
        refreshPlot();
    }

    private void restoreCurveValues(String saved, int[] destination) {
        if (saved == null) return;
        String[] values = saved.split(",");
        if (values.length != destination.length) return;
        int[] restored = new int[destination.length];
        try {
            for (int i = 0; i < values.length; i++) {
                restored[i] = Integer.parseInt(values[i]);
                if (restored[i] < 1 || restored[i] > 100) return;
            }
        } catch (NumberFormatException ignored) {
            return;
        }
        if (destination == valsTop) {
            restored[3] = restored[2];
            restored[7] = restored[6];
            restored[11] = restored[10];
        }
        System.arraycopy(restored, 0, destination, 0, destination.length);
    }

    private void persistCurveValues(boolean top) {
        StringBuilder encoded = new StringBuilder();
        int[] values = top ? valsTop : valsBottom;
        for (int i = 0; i < values.length; i++) {
            if (i > 0) encoded.append(',');
            int value = values[i];
            if (top && (i == 3 || i == 7 || i == 11)) value = values[i - 1];
            encoded.append(value);
        }
        getPreferences(MODE_PRIVATE).edit()
            .putString(top ? PREF_TOP_CURVE : PREF_BOTTOM_CURVE, encoded.toString())
            .apply();
    }

    private int[] profileValues(double[] parsed) {
        int[] values = new int[13];
        for (int i = 0; i < values.length; i++) {
            values[i] = Math.max(1, Math.min(100, (int) Math.round(parsed[i] * 75.0)));
        }
        return values;
    }

    private void requestLiveApply() {
        if (busy) {
            pendingLive = true;
        } else {
            applyCurve(false);
        }
    }

    private void runSu(String shellCmd, String okMsg) {
        if (busy) {
            pendingLive = true;
            return;
        }
        busy = true;
        statusText.setText("Running...");
        RescreenService.execRootAsync(shellCmd, fErr -> runOnUiThread(() -> {
            busy = false;
            statusText.setText(fErr == null ? okMsg : ("Error: " + fErr));
            if (pendingLive) {
                pendingLive = false;
                applyCurve(false);
            }
        }));
    }

    private String withPanelReadinessCheck(boolean top, String command) {
        String tx = top
            ? "/sys/kernel/debug/dri/0/DSI-1/tx_cmd"
            : "/sys/kernel/debug/dri/0/DSI-2/tx_cmd";
        String panel = top ? "Top DSI-1" : "Bottom DSI-2";
        return "( set -e; "
            + "if [ \"$(id -u)\" != 0 ]; then echo 'Root access was not granted'; exit 10; fi; "
            + "if [ ! -e '" + tx + "' ]; then echo '" + panel + " command interface is missing'; exit 11; fi; "
            + "if [ ! -w '" + tx + "' ]; then echo '" + panel + " command interface is not writable'; exit 12; fi; "
            + command + " )";
    }

    private void applyCurve(boolean withInit) {
        int[] v = activeVals();
        syncWakeCommands();
        if (isTopTab) {
            String cmd = nativeTopBuildApplyCmd(
                s(v, 0),
                s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                s(v, 9), s(v, 10), s(v, 11), s(v, 12)
            );
            runSu(withPanelReadinessCheck(true, cmd), "Applied Top (ICNA3520) curve");
        } else {
            String cmd = nativeBuildApplyCmd(
                s(v, 0),
                s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                s(v, 9), s(v, 10), s(v, 11), s(v, 12),
                withInit
            );
            runSu(withPanelReadinessCheck(false, cmd), withInit ? "Initialized 120Hz (B9 00) + curve" : "Applied F0=52 curve");
        }
    }

    private void restore60Hz() {
        runSu(withPanelReadinessCheck(false, nativeBuildRestore60Cmd()), "Restored 60Hz (B9 11) + stock curve");
    }

    private void resetStock() {
        int[] v = activeVals();
        for (int i = 0; i < 13; i++) v[i] = 75;
        persistCurveValues(isTopTab);
        syncWakeCommands();
        syncSliders();
        if (autoBox.isChecked()) applyCurve(false);
        else statusText.setText("Sliders reset to stock (75)");
    }

    private void saveSh() {
        final boolean top = isTopTab;
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(top ? "apply_top_curve.sh" : "apply_120hz_fix.sh");

        new AlertDialog.Builder(this)
            .setTitle("Save .sh Profile")
            .setMessage("Choose where to save the script. It will be visible in your file explorer.")
            .setView(input)
            .setPositiveButton("Save", (d, w) -> {
                String name = input.getText().toString().trim().replace("/", "");
                if (name.isEmpty()) name = top ? "apply_top_curve.sh" : "apply_120hz_fix.sh";
                if (!name.endsWith(".sh")) name += ".sh";
                int[] v = activeVals();
                pendingShScript = top
                    ? nativeTopBuildShScript(
                        s(v, 0),
                        s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                        s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                        s(v, 9), s(v, 10), s(v, 11), s(v, 12)
                    )
                    : nativeBuildShScript(
                        s(v, 0),
                        s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                        s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                        s(v, 9), s(v, 10), s(v, 11), s(v, 12)
                    );
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(intent, REQUEST_SAVE_SH);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void loadSaved() {
        pendingLoadTop = isTopTab;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        // Shell scripts are commonly reported as application/octet-stream by document providers.
        statusText.setText("Choose a saved .sh profile");
        startActivityForResult(intent, REQUEST_LOAD_SH);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQUEST_SAVE_SH) {
            final String script = pendingShScript;
            pendingShScript = null;
            if (script == null) return;
            new Thread(() -> {
                String err = null;
                try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                    if (out == null) throw new IllegalStateException("Could not open destination");
                    out.write(script.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) { err = e.getMessage(); }
                final String result = err;
                runOnUiThread(() -> statusText.setText(result == null ? "Saved profile to " + uri : "Save failed: " + result));
            }).start();
        } else if (requestCode == REQUEST_LOAD_SH) {
            loadShFile(uri, pendingLoadTop);
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {}
        String segment = uri.getLastPathSegment();
        return segment != null ? segment : "Selected profile";
    }

    private String profileSummary(boolean top, int[] values) {
        if (top) {
            return "Master: " + values[0] + "\n"
                + "Red (low / mid / white, taps 0 / 9 / 19): " + values[1] + " / " + values[2] + " / " + values[4] + "\n"
                + "Green (low / mid / white, taps 0 / 9 / 19): " + values[5] + " / " + values[6] + " / " + values[8] + "\n"
                + "Blue (low / mid / white, taps 0 / 9 / 19): " + values[9] + " / " + values[10] + " / " + values[12];
        }
        return "Master: " + values[0] + "\n"
            + "Red (low / mid / high / white, taps 1 / 9 / 19 / 33): " + values[1] + " / " + values[2] + " / " + values[3] + " / " + values[4] + "\n"
            + "Green (low / mid / high / white, taps 1 / 9 / 19 / 33): " + values[5] + " / " + values[6] + " / " + values[7] + " / " + values[8] + "\n"
            + "Blue (low / mid / high / white, taps 1 / 9 / 19 / 33): " + values[9] + " / " + values[10] + " / " + values[11] + " / " + values[12];
    }

    private void acceptLoadedProfile(boolean top, double[] parsed, boolean applyNow) {
        if (isTopTab != top) switchTab(top);
        int[] destination = top ? valsTop : valsBottom;
        int[] values = profileValues(parsed);
        if (top) {
            values[3] = values[2];
            values[7] = values[6];
            values[11] = values[10];
        }
        System.arraycopy(values, 0, destination, 0, destination.length);
        persistCurveValues(top);
        syncWakeCommands();
        syncSliders();
        if (applyNow) applyCurve(false);
        else statusText.setText("Profile loaded into sliders; no command sent");
    }

    private void showProfilePreview(boolean top, String name, double[] parsed) {
        int[] values = profileValues(parsed);
        String panel = top ? "Top (ICNA3520)" : "Bottom (CH13726A)";
        new AlertDialog.Builder(this)
            .setTitle("Preview " + name)
            .setMessage("Target panel: " + panel + "\n\n" + profileSummary(top, values)
                + "\n\nChoose whether to apply this profile now or only load its values into the sliders.")
            .setPositiveButton("Apply Profile", (dialog, which) -> acceptLoadedProfile(top, parsed, true))
            .setNegativeButton("Load Only", (dialog, which) -> acceptLoadedProfile(top, parsed, false))
            .setNeutralButton("Cancel", null)
            .show();
    }

    private void loadShFile(final Uri uri, final boolean top) {
        final String name = displayName(uri);
        new Thread(() -> {
            String err = null;
            double[] parsed = null;
            try {
                StringBuilder contents = new StringBuilder();
                try (InputStream in = getContentResolver().openInputStream(uri);
                     InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8);
                     BufferedReader br = new BufferedReader(reader)) {
                    String line;
                    while ((line = br.readLine()) != null) contents.append(line).append('\n');
                }
                parsed = top ? nativeTopParseShCurves(contents.toString()) : nativeParseShCurves(contents.toString());
                if (parsed == null || parsed.length != 13) err = "Invalid curve in selected file";
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fErr = err;
            final double[] fParsed = parsed;
            runOnUiThread(() -> {
                if (fErr != null) {
                    statusText.setText("Load failed: " + fErr);
                    return;
                }
                showProfilePreview(top, name, fParsed);
            });
        }).start();
    }

    private static final class DtboTarget {
        final String slot;
        final String device;
        final long size;

        DtboTarget(String slot, String device, long size) {
            this.slot = slot;
            this.device = device;
            this.size = size;
        }
    }

    private String runSuCapture(String command) throws Exception {
        Process process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) output.append(line).append('\n');
        }
        int exit = process.waitFor();
        String text = output.toString().trim();
        if (exit != 0) throw new IllegalStateException(text.isEmpty() ? "Root command failed (exit " + exit + ")" : text);
        return text;
    }

    private DtboTarget activeDtboTarget() throws Exception {
        String info = runSuCapture(
            "set -e; SLOT=$(getprop ro.boot.slot_suffix); "
            + "case \"$SLOT\" in _a|_b) ;; *) echo 'Could not identify active A/B slot'; exit 20;; esac; "
            + "DEV=/dev/block/bootdevice/by-name/dtbo${SLOT}; "
            + "[ -b \"$DEV\" ] || { echo 'Active DTBO block device is missing'; exit 21; }; "
            + "REAL=$(readlink \"$DEV\"); BASE=${REAL##*/}; "
            + "SECTORS=$(cat \"/sys/class/block/$BASE/size\"); "
            + "case \"$SECTORS\" in ''|*[!0-9]*) echo 'Could not read DTBO partition size'; exit 22;; esac; "
            + "SIZE=$((SECTORS * 512)); "
            + "echo \"$SLOT $DEV $SIZE\""
        );
        String[] fields = info.split("\\s+");
        if (fields.length != 3 || !("_a".equals(fields[0]) || "_b".equals(fields[0]))) {
            throw new IllegalStateException("Could not read active DTBO slot and partition size: " + info);
        }
        long size;
        try { size = Long.parseLong(fields[2]); }
        catch (NumberFormatException e) { throw new IllegalStateException("Invalid DTBO partition size: " + info); }
        if (size < 32) throw new IllegalStateException("DTBO partition is too small: " + size + " bytes");
        return new DtboTarget(fields[0], fields[1], size);
    }

    private File dtboFile(String kind, String slot, String extension) {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        return new File(dir, "dtbo_" + kind + slot + extension);
    }

    private void bakeDtbo() {
        statusText.setText("Checking root, active slot, and DTBO partition...");
        new Thread(() -> {
            String msg;
            DtboTarget target = null;
            File stock = null;
            File patched = null;
            File dtsi = null;
            try {
                target = activeDtboTarget();
                stock = dtboFile("stock", target.slot, ".img");
                File stockTemp = dtboFile("stock", target.slot, ".img.tmp");
                patched = dtboFile("patched", target.slot, ".img");
                dtsi = dtboFile("patch_commands", target.slot, ".dtsi");
                if (patched.exists() && !patched.delete()) throw new IllegalStateException("Could not remove the previous patched image");

                runSuCapture("set -e; dd if='" + target.device + "' of='" + stockTemp.getAbsolutePath() + "' bs=1M; chmod 644 '" + stockTemp.getAbsolutePath() + "'");
                if (stockTemp.length() != target.size || !isValidDtboMagic(stockTemp, target.size, true)) {
                    stockTemp.delete();
                    throw new IllegalStateException("The stock backup failed validation; the partition was not changed");
                }
                if (!stockTemp.renameTo(stock)) {
                    stockTemp.delete();
                    throw new IllegalStateException("Could not finalize the validated stock backup");
                }

                msg = nativeBakeDtbo(
                    stock.getAbsolutePath(), patched.getAbsolutePath(), dtsi.getAbsolutePath(),
                    s(valsBottom, 0),
                    s(valsBottom, 1), s(valsBottom, 2), s(valsBottom, 3), s(valsBottom, 4),
                    s(valsBottom, 5), s(valsBottom, 6), s(valsBottom, 7), s(valsBottom, 8),
                    s(valsBottom, 9), s(valsBottom, 10), s(valsBottom, 11), s(valsBottom, 12)
                );
                int propertyCount = bakedPropertyCount(msg);
                if (propertyCount < 2) {
                    patched.delete();
                    throw new IllegalStateException(msg.startsWith("ERR:") ? msg : "DTBO patch did not update both panel command properties; image rejected");
                }
                if (!isValidDtboMagic(patched, target.size, false)) {
                    patched.delete();
                    throw new IllegalStateException("Patched image failed size or magic validation");
                }
                msg = "Validated: " + propertyCount + " panel command properties updated";
            } catch (Exception e) {
                msg = "DTBO bake failed: " + e.getMessage();
            }
            final String result = msg;
            final DtboTarget fTarget = target;
            final File fStock = stock;
            final File fPatched = patched;
            final File fDtsi = dtsi;
            runOnUiThread(() -> {
                statusText.setText(result);
                String details = result;
                if (fTarget != null) {
                    details += "\n\nActive slot: " + fTarget.slot + "\nPartition size: " + fTarget.size + " bytes"
                        + "\nStock backup: " + (fStock != null && isValidDtboMagic(fStock, fTarget.size, true) ? "VALID" : "not valid")
                        + (fStock != null ? "\n" + fStock.getAbsolutePath() : "")
                        + "\nPatched image: " + (fPatched != null && isValidDtboMagic(fPatched, fTarget.size, false) ? "VALID" : "not valid")
                        + (fDtsi != null ? "\nCommands: " + fDtsi.getAbsolutePath() : "")
                        + "\n\nCopy the stock backup off-device before flashing so it is available for recovery.";
                }
                new AlertDialog.Builder(this)
                    .setTitle("DTBO Bake Preflight")
                    .setMessage(details)
                    .setPositiveButton("OK", null)
                    .show();
            });
        }).start();
    }

    private int bakedPropertyCount(String result) {
        if (result == null || !result.startsWith("OK: Baked ")) return 0;
        int start = "OK: Baked ".length();
        int end = result.indexOf(" properties", start);
        if (end < 0) return 0;
        try { return Integer.parseInt(result.substring(start, end)); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private boolean isValidDtboMagic(File f, long maxSize, boolean requireFullBackup) {
        if (f == null || !f.isFile() || f.length() < 32 || f.length() > maxSize) return false;
        if (requireFullBackup && f.length() != maxSize) return false;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] hdr = new byte[8];
            if (fis.read(hdr) != hdr.length || hdr[0] != (byte) 0xD7 || hdr[1] != (byte) 0xB7
                || hdr[2] != (byte) 0xAB || hdr[3] != (byte) 0x1E) return false;
            long totalSize = ((long) (hdr[4] & 0xFF) << 24) | ((long) (hdr[5] & 0xFF) << 16)
                | ((long) (hdr[6] & 0xFF) << 8) | (long) (hdr[7] & 0xFF);
            return totalSize >= 32 && totalSize <= f.length();
        } catch (Exception e) {
            return false;
        }
    }

    private void confirmFlashDtbo() {
        statusText.setText("Checking root, active slot, backup, and patched image...");
        new Thread(() -> {
            DtboTarget target = null;
            String error = null;
            try { target = activeDtboTarget(); }
            catch (Exception e) { error = e.getMessage(); }
            final DtboTarget checkedTarget = target;
            final String checkedError = error;
            runOnUiThread(() -> {
                if (checkedError != null) {
                    statusText.setText("DTBO preflight failed: " + checkedError);
                    new AlertDialog.Builder(this).setTitle("DTBO Preflight Failed")
                        .setMessage(checkedError).setPositiveButton("OK", null).show();
                    return;
                }
                showDtboFlashDialog(checkedTarget);
            });
        }).start();
    }

    private void showDtboFlashDialog(DtboTarget target) {
        final File stockFile = dtboFile("stock", target.slot, ".img");
        final File patchedFile = dtboFile("patched", target.slot, ".img");
        boolean hasStock = isValidDtboMagic(stockFile, target.size, true);
        boolean hasPatched = isValidDtboMagic(patchedFile, target.size, false);
        if (!hasStock && !hasPatched) {
            statusText.setText("No valid backup or patch for active slot " + target.slot + ". Bake DTBO first.");
            return;
        }
        String backupStatus = hasStock
            ? "VALID · " + stockFile.length() + " bytes · " + stockFile.getAbsolutePath()
            : "MISSING OR INVALID for slot " + target.slot;
        String patchStatus = hasPatched
            ? "VALID · " + patchedFile.length() + " bytes"
            : "MISSING OR INVALID for slot " + target.slot;
        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
            .setTitle("WARNING: Flash DTBO?")
            .setMessage(
                "FLASHING A KERNEL/DTBO PARTITION CARRIES RISK:\n"
                + "• A bad or incompatible DTBO can cause a bootloop or blank screen (soft-brick).\n"
                + "• Only proceed if your bootloader is unlocked and you know how to recover via fastboot.\n"
                + "Active slot: " + target.slot + "\nPartition: " + target.device + " (" + target.size + " bytes)\n\n"
                + "Stock backup: " + backupStatus + "\nPatched image: " + patchStatus + "\n\n"
                + "Copy the stock backup off-device before flashing. Recovery command: fastboot flash dtbo" + target.slot + " dtbo_stock" + target.slot + ".img\n\n"
                + "Reboot required after flashing."
            )
            .setNegativeButton("Cancel", null);
        if (hasStock) {
            dlg.setNeutralButton("Reflash Stock", (d, w) ->
                flashDtbo(stockFile, target, true, "Restored stock DTBO to slot " + target.slot + ". Reboot to finish."));
        }
        if (hasStock && hasPatched) {
            dlg.setPositiveButton("I Understand, Flash Now", (d, w) ->
                flashDtbo(patchedFile, target, false, "Flashed patched DTBO to slot " + target.slot + ". Reboot to apply."));
        }
        dlg.show();
    }

    private void flashDtbo(File image, DtboTarget target, boolean fullPartition, String okMsg) {
        String imagePath = image.getAbsolutePath();
        String cmd = "( set -e; SLOT=$(getprop ro.boot.slot_suffix); "
            + "[ \"$SLOT\" = '" + target.slot + "' ] || { echo 'Active slot changed; bake and review again'; exit 30; }; "
            + "DEV='" + target.device + "'; [ -b \"$DEV\" ] || { echo 'DTBO block device missing'; exit 31; }; "
            + "REAL=$(readlink \"$DEV\"); BASE=${REAL##*/}; SECTORS=$(cat \"/sys/class/block/$BASE/size\"); "
            + "case \"$SECTORS\" in ''|*[!0-9]*) echo 'Could not read DTBO partition size'; exit 32;; esac; "
            + "SIZE=$((SECTORS * 512)); [ \"$SIZE\" = '" + target.size + "' ] || { echo 'DTBO partition size changed'; exit 32; }; "
            + "IMAGE='" + imagePath.replace("'", "'\\''") + "'; [ -r \"$IMAGE\" ] || { echo 'Image is not readable'; exit 33; }; "
            + "IMAGE_SIZE=$(stat -c%s \"$IMAGE\"); "
            + (fullPartition
                ? "[ \"$IMAGE_SIZE\" = \"$SIZE\" ] || { echo 'Stock backup size mismatch'; exit 34; }; "
                : "[ \"$IMAGE_SIZE\" -le \"$SIZE\" ] || { echo 'Patched image exceeds partition size'; exit 35; }; ")
            + "dd if=\"$IMAGE\" of=\"$DEV\" bs=1M; sync )";
        runSu(cmd, okMsg);
    }
}
