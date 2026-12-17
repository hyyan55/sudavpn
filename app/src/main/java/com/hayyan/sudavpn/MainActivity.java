package com.hayyan.sudavpn;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.wireguard.config.Config;

public class MainActivity extends Activity {
    private static final int REQ_VPN_PERMISSION = 1001;
    private static final int REQ_DISCLOSURE = 1002;
    private static final int REQ_AD = 1003;

    private VpnSessionManager session;
    private TextView statusText;
    private Button connectButton;
    private TextView quotaText;
    private TextView quotaSubText;
    private ProgressBar quotaBar;
    private TextView configStatusText;
    private Button adButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = VpnSessionManager.get(this);
        QuotaManager.ensureToday(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        session.setListener(this::refresh);
        refresh();
    }

    @Override
    protected void onPause() {
        session.setListener(null);
        super.onPause();
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);

        // Header: icon + SudaVPN wordmark
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        header.setGravity(Gravity.CENTER);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        int logoSize = Ui.dp(this, 56);
        header.addView(logo, new LinearLayout.LayoutParams(logoSize, logoSize));
        TextView wordmark = new TextView(this);
        SpannableString name = new SpannableString("SudaVPN");
        name.setSpan(new ForegroundColorSpan(Ui.WHITE), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        name.setSpan(new ForegroundColorSpan(Ui.RED), 4, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        wordmark.setText(name);
        wordmark.setTextSize(34);
        wordmark.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.leftMargin = Ui.dp(this, 12);
        header.addView(wordmark, wp);
        root.addView(header);

        Ui.space(root, this, 10);
        statusText = Ui.centered(this, "غير متصل", 20, Ui.MUTED, true);
        root.addView(statusText);

        // Big connect button
        Ui.space(root, this, 18);
        connectButton = new Button(this);
        connectButton.setText("اتصال");
        connectButton.setTextSize(24);
        connectButton.setTextColor(Ui.WHITE);
        connectButton.setTypeface(Typeface.DEFAULT_BOLD);
        connectButton.setAllCaps(false);
        int btnSize = Ui.dp(this, 168);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(btnSize, btnSize);
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        connectButton.setLayoutParams(bp);
        connectButton.setOnClickListener(v -> onConnectClicked());
        root.addView(connectButton);

        // Quota card
        LinearLayout quotaCard = Ui.card(this);
        quotaCard.addView(Ui.text(this, "حصتك المجانية اليوم", 16, Ui.MUTED, true));
        quotaText = Ui.text(this, "", 30, Ui.WHITE, true);
        quotaCard.addView(quotaText);
        quotaBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        quotaBar.setMax(1000);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 10));
        barLp.topMargin = Ui.dp(this, 8);
        quotaBar.setLayoutParams(barLp);
        quotaCard.addView(quotaBar);
        quotaSubText = Ui.text(this, "", 14, Ui.MUTED, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 8);
        quotaSubText.setLayoutParams(subLp);
        quotaCard.addView(quotaSubText);
        root.addView(quotaCard);

        adButton = Ui.button(this, "شاهد إعلان +30MB", Ui.GREEN_DARK, Ui.WHITE);
        adButton.setOnClickListener(v -> onWatchAdClicked());
        root.addView(adButton);

        // Connection source
        Ui.space(root, this, 6);
        root.addView(Ui.text(this, "مصدر الاتصال", 16, Ui.MUTED, true));

        LinearLayout ownCard = Ui.card(this);
        ownCard.addView(Ui.text(this, "إعدادي الخاص (WireGuard)", 18, Ui.WHITE, true));
        configStatusText = Ui.text(this, "", 14, Ui.MUTED, false);
        ownCard.addView(configStatusText);
        Button importButton = Ui.button(this, "استيراد / تعديل الإعداد", Ui.CARD_BORDER, Ui.WHITE);
        importButton.setOnClickListener(v ->
                startActivity(new Intent(this, ImportActivity.class)));
        ownCard.addView(importButton);
        root.addView(ownCard);

        LinearLayout serversCard = Ui.card(this);
        serversCard.setAlpha(0.55f);
        LinearLayout serversRow = new LinearLayout(this);
        serversRow.setOrientation(LinearLayout.HORIZONTAL);
        serversRow.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView serversTitle = Ui.text(this, "سيرفرات SudaVPN", 18, Ui.WHITE, true);
        serversRow.addView(serversTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView soon = Ui.text(this, "قريباً", 14, Ui.WHITE, true);
        GradientDrawable soonBg = new GradientDrawable();
        soonBg.setColor(Ui.RED);
        soonBg.setCornerRadius(Ui.dp(this, 10));
        soon.setBackground(soonBg);
        soon.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 10), Ui.dp(this, 2));
        serversRow.addView(soon);
        serversCard.addView(serversRow);
        serversCard.addView(Ui.text(this,
                "سيرفراتنا الخاصة لم تُطلق بعد. في هذه النسخة التجريبية الاتصال يكون بإعدادك الخاص فقط.",
                14, Ui.MUTED, false));
        root.addView(serversCard);

        Button pricingButton = Ui.button(this, "الباقات والأسعار", Ui.CARD_BORDER, Ui.WHITE);
        pricingButton.setOnClickListener(v ->
                startActivity(new Intent(this, PricingActivity.class)));
        root.addView(pricingButton);

        Ui.space(root, this, 16);
        root.addView(Ui.centered(this,
                "نسخة اختبار v0.1.0 — الحصة تُحسب محلياً في هذه النسخة، والإنفاذ النهائي سيكون من السيرفر",
                12, Ui.MUTED, false));

        setContentView(Ui.scroll(this, root));
    }

    private void refresh() {
        boolean connected = session.isConnected();
        boolean connecting = session.isConnecting();

        statusText.setText(connecting ? "جارٍ الاتصال…" : connected ? "متصل" : "غير متصل");
        statusText.setTextColor(connected ? Ui.GREEN : Ui.MUTED);

        connectButton.setText(connecting ? "…" : connected ? "قطع" : "اتصال");
        connectButton.setEnabled(!connecting);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(connected ? Ui.RED : Ui.GREEN_DARK);
        bg.setStroke(Ui.dp(this, 3), Ui.WHITE);
        connectButton.setBackground(bg);

        long remaining = QuotaManager.remainingBytes(this);
        long total = QuotaManager.totalBytes(this);
        long used = QuotaManager.usedBytes(this);
        quotaText.setText(QuotaManager.formatMb(remaining) + " MB متبقية");
        quotaBar.setProgress(total > 0 ? (int) (remaining * 1000 / total) : 0);
        quotaSubText.setText("استخدمت " + QuotaManager.formatMb(used) + " من "
                + QuotaManager.formatMb(total) + " MB اليوم • إعلانات اليوم: "
                + QuotaManager.adsToday(this) + " من " + QuotaManager.MAX_ADS_PER_DAY);

        configStatusText.setText(ConfigStore.hasConfig(this)
                ? "يوجد إعداد محفوظ وجاهز للاتصال"
                : "لا يوجد إعداد بعد — الصق إعداد WireGuard الخاص بك للاتصال");

        boolean canAd = QuotaManager.canWatchAd(this);
        adButton.setEnabled(canAd);
        adButton.setAlpha(canAd ? 1f : 0.5f);
        adButton.setText(canAd ? "شاهد إعلان +30MB" : "وصلت حد إعلانات اليوم (10)");
    }

    private void onConnectClicked() {
        if (session.isConnected()) {
            session.disconnect(false);
            refresh();
            return;
        }
        if (!ConfigStore.hasConfig(this)) {
            Toast.makeText(this, "استورد إعداد WireGuard الخاص بك أولاً", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, ImportActivity.class));
            return;
        }
        if (QuotaManager.remainingBytes(this) <= 0) {
            Toast.makeText(this,
                    "انتهت حصتك اليومية. شاهد إعلاناً لتحصل على +30MB أو انتظر تجدد الغد",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!ConfigStore.disclosureAccepted(this)) {
            startActivityForResult(new Intent(this, DisclosureActivity.class), REQ_DISCLOSURE);
            return;
        }
        requestVpnPermissionThenConnect();
    }

    private void requestVpnPermissionThenConnect() {
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN_PERMISSION);
        } else {
            connectNow();
        }
    }

    private void connectNow() {
        try {
            Config parsed = ConfigStore.parseAndValidate(ConfigStore.savedText(this));
            Config config = ConfigStore.withSelfExcluded(parsed, getPackageName());
            session.connect(config);
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    private void onWatchAdClicked() {
        if (!QuotaManager.canWatchAd(this)) {
            Toast.makeText(this, "وصلت حد إعلانات اليوم (10). تتجدد الحصة غداً",
                    Toast.LENGTH_LONG).show();
            return;
        }
        startActivityForResult(new Intent(this, AdActivity.class), REQ_AD);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DISCLOSURE && resultCode == RESULT_OK) {
            requestVpnPermissionThenConnect();
        } else if (requestCode == REQ_VPN_PERMISSION) {
            if (resultCode == RESULT_OK) {
                connectNow();
            } else {
                Toast.makeText(this, "بدون موافقة النظام على VPN لا يمكن الاتصال",
                        Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_AD) {
            if (resultCode == RESULT_OK) {
                if (QuotaManager.grantAdReward(this)) {
                    Toast.makeText(this, "تمت إضافة +30MB إلى حصتك اليوم", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "وصلت حد إعلانات اليوم (10)", Toast.LENGTH_LONG).show();
                }
            }
            refresh();
        }
    }
}
