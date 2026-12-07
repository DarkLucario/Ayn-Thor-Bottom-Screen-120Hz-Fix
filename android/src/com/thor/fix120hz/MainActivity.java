package com.thor.fix120hz;

import android.app.ActionBar;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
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
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    static {
        System.loadLibrary("thor_120hz");
    }

    private static final String PREF_SAVE_DIR = "save_dir";
    private static final String DEFAULT_SAVE_DIR = "/data/local/tmp";

    private String getSaveDir() {
        return getPreferences(MODE_PRIVATE).getString(PREF_SAVE_DIR, DEFAULT_SAVE_DIR);
    }

    private void setSaveDir(String dir) {
        getPreferences(MODE_PRIVATE).edit().putString(PREF_SAVE_DIR, dir).apply();
    }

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
        tabLp.bottomMargin = 4;
        root.addView(tabRow, tabLp);

        addDivider(root);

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
            }
        }

        addDivider(root);

        autoBox = new CheckBox(this);
        autoBox.setText("Live apply while dragging");
        autoBox.setChecked(true);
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
        switchTab(false);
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
        tabBottomBtn.setEnabled(top);
        tabTopBtn.setEnabled(!top);
        initBtn.setVisibility(top ? android.view.View.GONE : android.view.View.VISIBLE);
        row2Layout.setVisibility(top ? android.view.View.GONE : android.view.View.VISIBLE);
        row3Layout.setVisibility(top ? android.view.View.VISIBLE : android.view.View.GONE);
        syncSliders();
        statusText.setText(top
            ? "Top Screen (ICNA3520 / DSI-1): 75 = Stock. Higher = brighter, lower = darker."
            : "Bottom Screen (CH13726A / DSI-2): 75 = Stock. Tap 'Init 120Hz' after boot/wake.");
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
            runSu(cmd, "Applied Top (ICNA3520) curve");
        } else {
            String cmd = nativeBuildApplyCmd(
                s(v, 0),
                s(v, 1), s(v, 2), s(v, 3), s(v, 4),
                s(v, 5), s(v, 6), s(v, 7), s(v, 8),
                s(v, 9), s(v, 10), s(v, 11), s(v, 12),
                withInit
            );
            runSu(cmd, withInit ? "Initialized 120Hz (B9 00) + curve" : "Applied F0=52 curve");
        }
    }

    private void restore60Hz() {
        runSu(nativeBuildRestore60Cmd(), "Restored 60Hz (B9 11) + stock curve");
    }

    private void resetStock() {
        int[] v = activeVals();
        for (int i = 0; i < 13; i++) v[i] = 75;
        syncSliders();
        if (autoBox.isChecked()) applyCurve(false);
        else statusText.setText("Sliders reset to stock (75)");
    }

    private void showFolderPicker(final String curDir, final Runnable onChosen) {
        statusText.setText("Listing " + curDir + "...");
        new Thread(() -> {
            List<String> dirs = new ArrayList<>();
            if (!"/".equals(curDir)) {
                dirs.add(".. (Parent)");
            }
            try {
                Process p = new ProcessBuilder("su", "-c", "ls -1p '" + curDir.replace("'", "'\\''") + "' 2>/dev/null").start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        line = line.trim();
                        if (line.endsWith("/") && !line.equals("./") && !line.equals("../")) {
                            dirs.add(line.substring(0, line.length() - 1));
                        }
                    }
                }
                p.waitFor();
            } catch (Exception ignored) {}
            final String[] items = dirs.toArray(new String[0]);
            runOnUiThread(() -> {
                AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle("Folder: " + curDir)
                    .setItems(items, (d, which) -> {
                        String chosen = items[which];
                        if (".. (Parent)".equals(chosen)) {
                            File parent = new File(curDir).getParentFile();
                            showFolderPicker(parent != null ? parent.getAbsolutePath() : "/", onChosen);
                        } else {
                            String next = "/".equals(curDir) ? ("/" + chosen) : (curDir + "/" + chosen);
                            showFolderPicker(next, onChosen);
                        }
                    })
                    .setPositiveButton("Use This Folder", (d, w) -> {
                        setSaveDir(curDir);
                        statusText.setText("Save folder: " + curDir);
                        if (onChosen != null) onChosen.run();
                    })
                    .setNeutralButton("+ New Folder", (d, w) -> promptNewFolder(curDir, onChosen))
                    .setNegativeButton("Cancel", null);
                b.show();
            });
        }).start();
    }

    private void promptNewFolder(final String curDir, final Runnable onChosen) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("ThorRescreen");
        new AlertDialog.Builder(this)
            .setTitle("New Folder in " + curDir)
            .setView(input)
            .setPositiveButton("Create", (d, w) -> {
                String name = input.getText().toString().trim().replace("/", "");
                if (name.isEmpty()) {
                    showFolderPicker(curDir, onChosen);
                    return;
                }
                final String next = "/".equals(curDir) ? ("/" + name) : (curDir + "/" + name);
                new Thread(() -> {
                    try {
                        Process p = new ProcessBuilder("su", "-c", "mkdir -p '" + next.replace("'", "'\\''") + "'").start();
                        p.waitFor();
                    } catch (Exception ignored) {}
                    runOnUiThread(() -> showFolderPicker(next, onChosen));
                }).start();
            })
            .setNegativeButton("Cancel", (d, w) -> showFolderPicker(curDir, onChosen))
            .show();
    }

    private void saveSh() {
        final boolean top = isTopTab;
        final String dir = getSaveDir();
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(top ? "apply_top_curve.sh" : "apply_120hz_fix.sh");

        new AlertDialog.Builder(this)
            .setTitle("Save .sh Profile")
            .setMessage("Folder: " + dir)
            .setView(input)
            .setPositiveButton("Save", (d, w) -> {
                String name = input.getText().toString().trim().replace("/", "");
                if (name.isEmpty()) name = top ? "apply_top_curve.sh" : "apply_120hz_fix.sh";
                if (!name.endsWith(".sh")) name += ".sh";
                String targetPath = ("/".equals(dir) ? "" : dir) + "/" + name;

                int[] v = activeVals();
                String script = top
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
                File tmp = new File(getCacheDir(), "save_profile.sh");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(script.getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    statusText.setText("Save failed: " + e.getMessage());
                    return;
                }
                String safeDir = dir.replace("'", "'\\''");
                String safeTarget = targetPath.replace("'", "'\\''");
                runSu(
                    "mkdir -p '" + safeDir + "' && cp '" + tmp.getAbsolutePath() + "' '" + safeTarget + "' && chmod 755 '" + safeTarget + "'",
                    "Saved " + targetPath
                );
            })
            .setNeutralButton("Change Folder", (d, w) -> showFolderPicker(dir, this::saveSh))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void loadSaved() {
        final String dir = getSaveDir();
        statusText.setText("Scanning " + dir + "...");
        new Thread(() -> {
            List<String> files = new ArrayList<>();
            try {
                String safeDir = dir.replace("'", "'\\''");
                Process p = new ProcessBuilder("su", "-c", "ls -1 '" + safeDir + "'/*.sh 2>/dev/null").start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        line = line.trim();
                        if (!line.isEmpty()) {
                            files.add(new File(line).getName());
                        }
                    }
                }
                p.waitFor();
            } catch (Exception ignored) {}
            final String[] items = files.toArray(new String[0]);
            runOnUiThread(() -> {
                AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                    .setTitle("Load .sh (" + dir + ")")
                    .setNeutralButton("Change Folder", (d, w) -> showFolderPicker(dir, this::loadSaved))
                    .setNegativeButton("Cancel", null);
                if (items.length == 0) {
                    dlg.setMessage("No .sh files found in " + dir);
                } else {
                    dlg.setItems(items, (d, which) -> {
                        String path = ("/".equals(dir) ? "" : dir) + "/" + items[which];
                        loadShFile(path);
                    });
                }
                dlg.show();
            });
        }).start();
    }

    private void loadShFile(final String targetPath) {
        final boolean top = isTopTab;
        File tmp = new File(getCacheDir(), top ? "loaded_top.sh" : "loaded_120hz.sh");
        new Thread(() -> {
            String err = null;
            double[] parsed = null;
            try {
                Process p = new ProcessBuilder("su", "-c", "cat '" + targetPath.replace("'", "'\\''") + "'").start();
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = p.getInputStream().read(buf)) > 0) fos.write(buf, 0, n);
                }
                if (p.waitFor() != 0) err = "Could not read " + targetPath;
                else {
                    byte[] raw = new byte[(int) tmp.length()];
                    try (FileInputStream fis = new FileInputStream(tmp)) {
                        int off = 0;
                        while (off < raw.length) {
                            int r = fis.read(raw, off, raw.length - off);
                            if (r < 0) break;
                            off += r;
                        }
                    }
                    String txt = new String(raw, StandardCharsets.UTF_8);
                    parsed = top ? nativeTopParseShCurves(txt) : nativeParseShCurves(txt);
                    if (parsed == null || parsed.length != 13) err = "Invalid curve in " + targetPath;
                }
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
                int[] dst = top ? valsTop : valsBottom;
                for (int i = 0; i < 13; i++) {
                    dst[i] = Math.max(1, Math.min(100, (int) Math.round(fParsed[i] * 75.0)));
                }
                syncSliders();
                if (autoBox.isChecked()) applyCurve(false);
                else statusText.setText("Loaded " + targetPath);
            });
        }).start();
    }

    private void bakeDtbo() {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final String stockPath = new File(dir, "dtbo_stock.img").getAbsolutePath();
        final String patchedPath = new File(dir, "dtbo_patched.img").getAbsolutePath();
        final String dtsiPath = new File(dir, "dtbo_patch_commands.dtsi").getAbsolutePath();

        statusText.setText("Pulling & baking DTBO in Rust...");
        new Thread(() -> {
            String msg;
            try {
                String cmd = "SLOT=$(getprop ro.boot.slot_suffix); dd if=/dev/block/bootdevice/by-name/dtbo${SLOT} of='" + stockPath + "' && chmod 644 '" + stockPath + "'";
                Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
                int code = p.waitFor();
                if (code != 0) {
                    msg = "ERR: su dd failed (exit " + code + ")";
                } else {
                    msg = nativeBakeDtbo(
                        stockPath, patchedPath, dtsiPath,
                        s(valsBottom, 0),
                        s(valsBottom, 1), s(valsBottom, 2), s(valsBottom, 3), s(valsBottom, 4),
                        s(valsBottom, 5), s(valsBottom, 6), s(valsBottom, 7), s(valsBottom, 8),
                        s(valsBottom, 9), s(valsBottom, 10), s(valsBottom, 11), s(valsBottom, 12)
                    );
                }
            } catch (Exception e) {
                msg = "ERR: " + e.getMessage();
            }
            final String fMsg = msg;
            runOnUiThread(() -> {
                statusText.setText(fMsg);
                new AlertDialog.Builder(this)
                    .setTitle("Bake DTBO (Not Flashed)")
                    .setMessage(fMsg + "\n\nBackup: " + stockPath + "\nDTSI: " + dtsiPath)
                    .setPositiveButton("OK", null)
                    .show();
            });
        }).start();
    }

    private boolean isValidDtboMagic(File f) {
        if (!f.exists()) return false;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] hdr = new byte[4];
            return fis.read(hdr) == 4 && hdr[0] == (byte) 0xD7 && hdr[1] == (byte) 0xB7 && hdr[2] == (byte) 0xAB && hdr[3] == (byte) 0x1E;
        } catch (Exception e) {
            return false;
        }
    }

    private void confirmFlashDtbo() {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        final File stockFile = new File(dir, "dtbo_stock.img");
        final File patchedFile = new File(dir, "dtbo_patched.img");
        boolean hasStock = isValidDtboMagic(stockFile);
        boolean hasPatched = isValidDtboMagic(patchedFile);
        if (!hasStock && !hasPatched) {
            statusText.setText("Tap 'Bake DTBO' first before flashing.");
            return;
        }
        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
            .setTitle("WARNING: Flash DTBO?")
            .setMessage(
                "FLASHING A KERNEL/DTBO PARTITION CARRIES RISK:\n"
                + "• A bad or incompatible DTBO can cause a bootloop or blank screen (soft-brick).\n"
                + "• Only proceed if your bootloader is unlocked and you know how to recover via fastboot.\n"
                + "• Copy your backup off-device first so you can run: fastboot flash dtbo_<slot> dtbo_stock.img\n\n"
                + "Patched: " + (hasPatched ? patchedFile.length() + " bytes" : "not baked") + "\n"
                + "Stock backup: " + (hasStock ? stockFile.getAbsolutePath() : "missing") + "\n\n"
                + "Reboot required after flashing."
            )
            .setNegativeButton("Cancel", null);
        if (hasStock) {
            dlg.setNeutralButton("Reflash Stock", (d, w) ->
                flashDtbo(stockFile.getAbsolutePath(), "Reflashed dtbo_stock.img! Reboot to restore stock."));
        }
        if (hasPatched) {
            dlg.setPositiveButton("I Understand, Flash Now", (d, w) ->
                flashDtbo(patchedFile.getAbsolutePath(), "Flashed dtbo_patched.img! Reboot to apply."));
        }
        dlg.show();
    }

    private void flashDtbo(String imgPath, String okMsg) {
        String cmd = "SLOT=$(getprop ro.boot.slot_suffix); dd if='" + imgPath + "' of=/dev/block/bootdevice/by-name/dtbo${SLOT} && sync";
        runSu(cmd, okMsg);
    }
}
