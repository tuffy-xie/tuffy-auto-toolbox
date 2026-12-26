package com.tuffy.phonestub;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Words at known dp positions; a tapped word turns into another one. SENDAI closes the task but leaves the process. The number is new for every page. */
public class HomeActivity extends Activity {
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private void word(FrameLayout page, String text, String done, int gravity, int x, int y) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(24);
        v.setTextColor(Color.BLACK);
        v.setGravity(Gravity.CENTER);
        v.setOnClickListener(view -> { if (done.isEmpty()) finishAndRemoveTask(); else v.setText(done); });
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(140), dp(44), gravity);
        p.setMargins(dp(x), dp(y), dp(x), dp(y));
        page.addView(v, p);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        FrameLayout page = new FrameLayout(this);
        page.setMinimumHeight(dp(2400));
        word(page, "TOKYO", "APPLE", Gravity.TOP | Gravity.START, 12, 90);
        word(page, "OSAKA", "LEMON", Gravity.TOP | Gravity.END, 12, 250);
        word(page, "KOBE", "MELON", Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 430);
        word(page, "SENDAI", "", Gravity.TOP | Gravity.START, 12, 330);
        word(page, "SAPPORO", "GRAPE", Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 1000);
        scroll.addView(page);
        setContentView(scroll);
        page.setContentDescription("session " + android.os.Process.myPid() + "-" + System.nanoTime());
        page.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }
}
