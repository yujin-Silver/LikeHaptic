package com.lcs.likehaptic;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {

    private static final String SELF = "com.lcs.likehaptic";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView logs;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 800);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        float d = getResources().getDisplayMetrics().density;
        int p = (int) (16 * d);
        int sbRes = getResources().getIdentifier("status_bar_height", "dimen", "android");
        int sb = sbRes > 0 ? getResources().getDimensionPixelSize(sbRes) : (int) (24 * d);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p, sb + (int) (10 * d), p, p);
        root.setBackgroundColor(Color.WHITE);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, 0, 0, (int) (8 * d));
        status.setTextColor(Color.parseColor("#111111"));
        status.setLineSpacing(3 * d, 1f);
        root.addView(status);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        Button open = new Button(this);
        open.setText("无障碍设置");
        open.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Throwable ignored) {
                }
            }
        });
        Button clear = new Button(this);
        clear.setText("清空日志");
        clear.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                Diag.clear();
                refresh();
            }
        });
        row.addView(open, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(clear, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        final TextView ampLabel = new TextView(this);
        ampLabel.setTextSize(15);
        ampLabel.setTypeface(Typeface.DEFAULT_BOLD);
        ampLabel.setTextColor(Color.parseColor("#111111"));
        ampLabel.setPadding(0, (int) (14 * d), 0, 0);
        ampLabel.setText("震动强度（左右拖动）：" + currentAmp() + " / 255");
        root.addView(ampLabel);

        final android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(254);
        bar.setProgress(currentAmp() - 1);
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                int amp = progress + 1;
                ampLabel.setText("震动强度（左右拖动）：" + amp + " / 255"
                        + (amp <= 40 ? "（很轻）" : amp <= 100 ? "（轻）" : amp <= 180 ? "（中）" : "（重）"));
                if (fromUser) {
                    setAmp(amp);
                }
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar sb) {
                preview();
            }
        });
        root.addView(bar);

        final TextView durLabel = new TextView(this);
        durLabel.setTextSize(15);
        durLabel.setTypeface(Typeface.DEFAULT_BOLD);
        durLabel.setTextColor(Color.parseColor("#111111"));
        durLabel.setPadding(0, (int) (16 * d), 0, 0);
        durLabel.setText("震动时长（左右拖动）：" + currentDur() + " ms");
        root.addView(durLabel);

        final android.widget.SeekBar durBar = new android.widget.SeekBar(this);
        durBar.setMax(76);
        durBar.setProgress((int) (currentDur() - 4));
        durBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                int ms = progress + 4;
                durLabel.setText("震动时长（左右拖动）：" + ms + " ms"
                        + (ms <= 10 ? "（极短）" : ms <= 20 ? "（短）" : ms <= 40 ? "（中）" : "（长）"));
                if (fromUser) {
                    setDur(ms);
                }
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar sb) {
                preview();
            }
        });
        root.addView(durBar);

        Button test = new Button(this);
        test.setText("试震（当前强度 / 时长）");
        test.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                preview();
            }
        });
        root.addView(test);

        ScrollView sc = new ScrollView(this);
        logs = new TextView(this);
        logs.setTextSize(11);
        logs.setTypeface(Typeface.MONOSPACE);
        logs.setTextColor(Color.parseColor("#222222"));
        sc.addView(logs);
        root.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    private void setDur(int ms) {
        getSharedPreferences("state", MODE_PRIVATE).edit().putLong("dur", ms).apply();
    }

    private long currentDur() {
        long def = android.os.Build.VERSION.SDK_INT >= 26 ? 10L : 18L;
        return getSharedPreferences("state", MODE_PRIVATE).getLong("dur", def);
    }

    private void setAmp(int amp) {
        getSharedPreferences("state", MODE_PRIVATE).edit().putInt("amp", amp).apply();
    }

    private int currentAmp() {
        return getSharedPreferences("state", MODE_PRIVATE).getInt("amp", 45);
    }

    /** 用当前档位震一下，方便当场比较 */
    private void preview() {
        try {
            android.os.Vibrator v = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v == null) {
                return;
            }
            int amp = currentAmp();
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                Object effect = Class.forName("android.os.VibrationEffect")
                        .getMethod("createOneShot", long.class, int.class)
                        .invoke(null, currentDur(), amp);
                v.getClass().getMethod("vibrate", Class.forName("android.os.VibrationEffect"))
                        .invoke(v, effect);
            } else {
                v.vibrate(currentDur());
            }
        } catch (Throwable ignored) {
        }
    }

    private void refresh() {
        StringBuilder sb = new StringBuilder();
        boolean master = false;
        try {
            AccessibilityManager am =
                    (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            master = am != null && am.isEnabled();
        } catch (Throwable ignored) {
        }

        String enabled = "";
        try {
            enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Throwable ignored) {
        }
        boolean selfOn = enabled != null && enabled.contains(SELF);

        sb.append("无障碍总开关：").append(master ? "开" : "关").append('\n');
        sb.append("点赞震动服务：").append(selfOn ? "已启用" : "未启用").append('\n');
        sb.append("屏幕：").append(getResources().getDisplayMetrics().widthPixels)
                .append('x').append(getResources().getDisplayMetrics().heightPixels).append('\n');
        sb.append("震动强度：").append(currentAmp()).append("/255\n");
        status.setText(sb.toString());

        String body = Diag.dump();
        if (body.length() == 0) {
            body = "（还没有日志。打开抖音点一个赞，再回来看这里。）";
        }
        logs.setText(body);
    }
}
