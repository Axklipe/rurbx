package com.rbxlauncher.ru;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.widget.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    // 0 = только по кнопке «RU»
    static final int[] STEPS = {0, 500, 1000, 1500, 2000, 3000, 5000, 8000};

    private SharedPreferences p;
    private TextView freqLabel;
    private Button toggle;
    private EditText deepl, claude, place;
    private RadioGroup eng;

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private TextView label(LinearLayout root, String t, int size, boolean bold) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(bold ? Color.WHITE : 0xFFB8C0CC);
        v.setTextSize(size);
        v.setPadding(0, dp(14), 0, dp(4));
        if (bold) v.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(v);
        return v;
    }

    private EditText field(LinearLayout root, String hint, String val, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(val);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF6B7482);
        if (secret) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(e);
        return e;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("cfg", 0);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF101418);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(36), dp(20), dp(30));
        sv.addView(root);
        setContentView(sv);

        label(root, "RU Roblox", 26, true);
        label(root, "Запуск Roblox и автоперевод текста поверх игры. Клиент игры не изменяется.", 14, false);

        // --- запуск ---
        label(root, "Запуск", 17, true);
        place = field(root, "ID или ссылка на плейс (необязательно)", p.getString("place", ""), false);
        Button launch = new Button(this);
        launch.setText("Запустить Roblox");
        launch.setOnClickListener(v -> launchRoblox());
        root.addView(launch);

        // --- частота ---
        label(root, "Частота обновления перевода", 17, true);
        freqLabel = label(root, "", 15, false);
        SeekBar sb = new SeekBar(this);
        sb.setMax(STEPS.length - 1);
        int cur = p.getInt("interval", 1500), idx = 3;
        for (int i = 0; i < STEPS.length; i++) if (STEPS[i] == cur) idx = i;
        sb.setProgress(idx);
        updateFreq(idx);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int i, boolean u) {
                p.edit().putInt("interval", STEPS[i]).apply();
                updateFreq(i);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(sb);
        label(root, "Чаще — быстрее реакция, но выше нагрузка на процессор и батарею. Если картинка не менялась, перевод не пересчитывается.", 12, false);

        // --- движок ---
        label(root, "Движок перевода", 17, true);
        eng = new RadioGroup(this);
        String[] names = {"Google (без ключа)", "DeepL (нужен ключ)", "Claude — лучшее качество (нужен ключ API)"};
        for (int i = 0; i < 3; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(i + 1);
            r.setText(names[i]);
            r.setTextColor(Color.WHITE);
            eng.addView(r);
        }
        eng.check(p.getInt("engine", 0) + 1);
        root.addView(eng);
        deepl = field(root, "Ключ DeepL", p.getString("deepl_key", ""), true);
        claude = field(root, "Ключ Anthropic API", p.getString("claude_key", ""), true);
        label(root, "Если выбранный движок не отвечает, строки автоматически переводятся через Google. Глоссарий терминов лежит в assets/glossary.txt (работает в режиме Claude).", 12, false);

        // --- включение ---
        toggle = new Button(this);
        toggle.setTextSize(16);
        toggle.setOnClickListener(v -> onToggle());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(20);
        root.addView(toggle, lp);
        label(root, "Кнопка «RU» поверх игры: тап — перевести сейчас, долгое нажатие — пауза/продолжить, можно перетаскивать.", 12, false);
    }

    private void updateFreq(int i) {
        int v = STEPS[i];
        freqLabel.setText(v == 0 ? "Только по кнопке «RU»" : "Каждые " + (v / 1000f) + " с");
    }

    private void save() {
        int id = eng.getCheckedRadioButtonId();
        p.edit().putInt("engine", Math.max(0, id - 1))
            .putString("deepl_key", deepl.getText().toString().trim())
            .putString("claude_key", claude.getText().toString().trim())
            .putString("place", place.getText().toString().trim()).apply();
    }

    @Override protected void onPause() { super.onPause(); save(); }

    @Override protected void onResume() {
        super.onResume();
        toggle.setText(TranslateService.running ? "Выключить перевод" : "Включить перевод");
    }

    private void launchRoblox() {
        save();
        String t = place.getText().toString().trim();
        Matcher m = Pattern.compile("(\\d{5,})").matcher(t);
        Intent i;
        if (m.find()) i = new Intent(Intent.ACTION_VIEW, Uri.parse("roblox://experiences/start?placeId=" + m.group(1)));
        else i = getPackageManager().getLaunchIntentForPackage("com.roblox.client");
        if (i == null) { Toast.makeText(this, "Roblox не установлен", Toast.LENGTH_LONG).show(); return; }
        try { startActivity(i); } catch (Exception e) { Toast.makeText(this, "Не удалось открыть Roblox", Toast.LENGTH_LONG).show(); }
    }

    private void onToggle() {
        if (TranslateService.running) {
            stopService(new Intent(this, TranslateService.class));
            toggle.setText("Включить перевод");
            return;
        }
        save();
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разреши показ поверх других окон и вернись назад", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
            return;
        }
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(m.createScreenCaptureIntent(), 1);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 1 && res == RESULT_OK && data != null) {
            Intent s = new Intent(this, TranslateService.class);
            s.putExtra("code", res);
            s.putExtra("data", data);
            startForegroundService(s);
            toggle.setText("Выключить перевод");
            Toast.makeText(this, "Перевод включён — открой Roblox", Toast.LENGTH_LONG).show();
        }
    }
}
