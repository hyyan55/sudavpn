package com.hayyan.sudavpn;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Internal house ad (no external ad network in v0.1.0).
 * 20-second countdown; closing early grants nothing. The +30MB reward is
 * granted exactly once, only after the countdown completes, and the
 * daily cap of 10 rewarded ads is enforced by QuotaManager.
 */
public class AdActivity extends Activity {
    private static final int AD_SECONDS = 20;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView countdownText;
    private ProgressBar progress;
    private Button claimButton;
    private int secondsLeft = AD_SECONDS;
    private boolean finished;
    private boolean rewarded;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (finished) return;
            secondsLeft--;
            if (secondsLeft <= 0) {
                onAdCompleted();
            } else {
                updateCountdown();
                handler.postDelayed(this, 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView adLabel = Ui.text(this, "إعلان", 14, Ui.WHITE, true);
        GradientDrawable labelBg = new GradientDrawable();
        labelBg.setColor(Ui.SURFACE_2);
        labelBg.setCornerRadius(Ui.dp(this, 10));
        adLabel.setBackground(labelBg);
        adLabel.setPadding(Ui.dp(this, 12), Ui.dp(this, 3), Ui.dp(this, 12), Ui.dp(this, 3));
        topRow.addView(adLabel);
        TextView spacer = new TextView(this);
        topRow.addView(spacer, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeButton = new Button(this);
        closeButton.setText("إغلاق");
        closeButton.setTextSize(18);
        closeButton.setTextColor(Ui.WHITE);
        closeButton.setAllCaps(false);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setCornerRadius(Ui.dp(this, 22));
        closeBg.setColor(Ui.SURFACE_2);
        closeButton.setBackground(closeBg);
        int closeSize = Ui.dp(this, 44);
        closeButton.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 76), closeSize));
        closeButton.setOnClickListener(v -> closeEarly());
        topRow.addView(closeButton);
        root.addView(topRow);

        // House creative: BOSLA AI Academy
        LinearLayout creative = Ui.card(this);
        creative.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.space(creative, this, 26);
        creative.addView(Ui.centered(this, "أكاديمية بوصلة", 30, Ui.WHITE, true));
        creative.addView(Ui.centered(this, "للذكاء الاصطناعي", 20, Ui.MUTED, false));
        Ui.space(creative, this, 12);
        creative.addView(Ui.centered(this, "وجّه فكرتك نحو المستقبل", 19, Ui.MUTED, false));
        Ui.space(creative, this, 12);
        creative.addView(Ui.centered(this,
                "تعلم بناء المواقع والتطبيقات بالذكاء الاصطناعي بتطبيق عملي",
                15, Ui.MUTED, false));
        Ui.space(creative, this, 26);
        root.addView(creative);

        Ui.space(root, this, 18);
        countdownText = Ui.centered(this, "", 17, Ui.WHITE, true);
        root.addView(countdownText);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(AD_SECONDS);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 10));
        barLp.topMargin = Ui.dp(this, 10);
        progress.setLayoutParams(barLp);
        root.addView(progress);

        claimButton = Ui.primaryButton(this, "استلم +30MB");
        claimButton.setEnabled(false);
        claimButton.setAlpha(0.5f);
        claimButton.setOnClickListener(v -> claimReward());
        root.addView(claimButton);

        Ui.space(root, this, 10);
        root.addView(Ui.centered(this,
                "إغلاق الإعلان قبل انتهاء العداد يعني عدم الحصول على المكافأة",
                13, Ui.MUTED, false));

        setContentView(Ui.screen(this, "إعلان", false, -1, root));
        updateCountdown();
        handler.postDelayed(tick, 1000L);
    }

    private void updateCountdown() {
        countdownText.setText("المكافأة بعد " + secondsLeft + " ثانية");
        progress.setProgress(AD_SECONDS - secondsLeft);
    }

    private void onAdCompleted() {
        countdownText.setText("اكتمل الإعلان، يمكنك استلام المكافأة");
        progress.setProgress(AD_SECONDS);
        claimButton.setEnabled(true);
        claimButton.setAlpha(1f);
    }

    private void claimReward() {
        if (rewarded || secondsLeft > 0) return;
        rewarded = true;
        claimButton.setEnabled(false);
        finished = true;
        handler.removeCallbacks(tick);
        setResult(RESULT_OK);
        finish();
    }

    private void closeEarly() {
        finished = true;
        handler.removeCallbacks(tick);
        setResult(RESULT_CANCELED);
        finish();
    }

    @Override
    public void onBackPressed() {
        closeEarly();
    }

    @Override
    protected void onDestroy() {
        finished = true;
        handler.removeCallbacks(tick);
        super.onDestroy();
    }
}
