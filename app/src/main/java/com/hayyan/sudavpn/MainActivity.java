package com.hayyan.sudavpn;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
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
    private OpenVpnSessionManager ovpn;
    private boolean pendingOvpnConnect;
    private TextView statusText;
    private TextView statusSubText;
    private FrameLayout powerButton;
    private ImageView powerIcon;
    private TextView powerLabel;
    private ObjectAnimator pulse;
    private TextView quotaText;
    private TextView quotaSubText;
    private ProgressBar quotaBar;
    private TextView sourceText;
    private TextView freeServerText;
    private LinearLayout freeCard;
    private LinearLayout ownCard;
    private LinearLayout freeFlagSlot;
    private TextView freeCheck;
    private TextView ownCheck;
    private Button adButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = VpnSessionManager.get(this);
        ovpn = OpenVpnSessionManager.get(this);
        QuotaManager.ensureToday(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        session.setListener(this::refresh);
        ovpn.setListener(new OpenVpnSessionManager.Listener() {
            @Override public void onStateChanged() { refresh(); }
            @Override public void onFailure(String reason) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("تعذّر الاتصال")
                        .setMessage(reason)
                        .setPositiveButton("حسناً", null)
                        .show();
                refresh();
            }
        });
        refresh();
    }

    @Override
    protected void onPause() {
        session.setListener(null);
        ovpn.setListener(null);
        super.onPause();
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);

        Ui.space(root, this, 16);
        statusText = Ui.centered(this, "غير متصل", 28, Ui.INK, true);
        root.addView(statusText);
        Ui.space(root, this, 4);
        statusSubText = Ui.centered(this, "اتصالك غير محمي الآن", 14, Ui.MUTED, false);
        root.addView(statusSubText);

        // Power button: the hero of the screen.
        Ui.space(root, this, 32);
        powerButton = new FrameLayout(this);
        int size = Ui.dp(this, 176);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(size, size);
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        powerButton.setLayoutParams(bp);
        powerIcon = new ImageView(this);
        powerIcon.setImageResource(R.drawable.ic_power);
        int iconSize = Ui.dp(this, 64);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(iconSize, iconSize);
        ip.gravity = Gravity.CENTER;
        powerIcon.setLayoutParams(ip);
        powerButton.addView(powerIcon);
        powerButton.setOnClickListener(v -> onConnectClicked());
        root.addView(powerButton);
        Ui.space(root, this, 14);
        powerLabel = Ui.centered(this, "اضغط للاتصال", 15, Ui.MUTED, false);
        root.addView(powerLabel);

        // Free servers source (VPN Gate). Tapping the card makes it the
        // current source; the change button opens the server list.
        freeCard = Ui.card(this);
        LinearLayout freeRow = Ui.row(this);
        freeFlagSlot = Ui.column(this);
        freeFlagSlot.setGravity(Gravity.CENTER);
        freeRow.addView(freeFlagSlot);
        Ui.spaceH(freeRow, this, 12);
        LinearLayout freeTexts = Ui.column(this);
        LinearLayout freeTitleRow = Ui.row(this);
        freeTitleRow.addView(Ui.text(this, "سيرفرات مجانية — VPN Gate", 16, Ui.INK, true));
        Ui.spaceH(freeTitleRow, this, 8);
        freeCheck = Ui.badge(this, "المصدر الحالي", Ui.GREEN_TINT, Ui.GREEN);
        freeTitleRow.addView(freeCheck);
        freeTexts.addView(freeTitleRow);
        freeServerText = Ui.text(this, "", 13, Ui.MUTED, false);
        freeTexts.addView(freeServerText);
        freeRow.addView(freeTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView freeChange = Ui.text(this, "تغيير", 14, Ui.GREEN, true);
        freeChange.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        freeChange.setOnClickListener(v ->
                startActivity(new Intent(this, ServersActivity.class)));
        freeRow.addView(freeChange);
        freeCard.addView(freeRow);
        freeCard.setOnClickListener(v -> {
            if (VpnGateClient.hasSelected(this)) {
                ConnectionSource.set(this, ConnectionSource.VPN_GATE);
                refresh();
            } else {
                startActivity(new Intent(this, ServersActivity.class));
            }
        });
        Ui.space(root, this, 20);
        root.addView(freeCard);

        // Own WireGuard config source. Tapping the card makes it the
        // current source; the change button opens the import screen.
        ownCard = Ui.card(this);
        LinearLayout ownRow = Ui.row(this);
        ownRow.addView(Ui.icon(this, R.drawable.ic_lock, Ui.MUTED, 26));
        Ui.spaceH(ownRow, this, 12);
        LinearLayout ownTexts = Ui.column(this);
        LinearLayout ownTitleRow = Ui.row(this);
        ownTitleRow.addView(Ui.text(this, "إعدادي الخاص (WireGuard)", 16, Ui.INK, true));
        Ui.spaceH(ownTitleRow, this, 8);
        ownCheck = Ui.badge(this, "المصدر الحالي", Ui.GREEN_TINT, Ui.GREEN);
        ownTitleRow.addView(ownCheck);
        ownTexts.addView(ownTitleRow);
        sourceText = Ui.text(this, "", 13, Ui.MUTED, false);
        ownTexts.addView(sourceText);
        ownRow.addView(ownTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ownChange = Ui.text(this, "تغيير", 14, Ui.GREEN, true);
        ownChange.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        ownChange.setOnClickListener(v ->
                startActivity(new Intent(this, ImportActivity.class)));
        ownRow.addView(ownChange);
        ownCard.addView(ownRow);
        ownCard.setOnClickListener(v -> {
            if (ConfigStore.hasConfig(this)) {
                ConnectionSource.set(this, ConnectionSource.OWN);
                refresh();
            } else {
                startActivity(new Intent(this, ImportActivity.class));
            }
        });
        root.addView(ownCard);

        // Quota.
        LinearLayout quotaCard = Ui.card(this);
        LinearLayout quotaRow = Ui.row(this);
        quotaRow.addView(Ui.text(this, "حصتك المجانية اليوم", 14, Ui.MUTED, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quotaText = Ui.number(this, "", 16, Ui.INK, true);
        quotaRow.addView(quotaText);
        quotaCard.addView(quotaRow);
        quotaBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        quotaBar.setMax(1000);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 6));
        barLp.topMargin = Ui.dp(this, 12);
        quotaBar.setLayoutParams(barLp);
        quotaCard.addView(quotaBar);
        quotaSubText = Ui.text(this, "", 13, Ui.FAINT, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 10);
        quotaSubText.setLayoutParams(subLp);
        quotaCard.addView(quotaSubText);
        root.addView(quotaCard);

        adButton = Ui.secondaryButton(this, "شاهد إعلان واحصل على +30MB");
        adButton.setOnClickListener(v -> onWatchAdClicked());
        root.addView(adButton);

        setContentView(Ui.screen(this, "SudaVPN", false, Ui.NAV_HOME, root));
    }

    private void refresh() {
        boolean connected = session.isConnected() || ovpn.isConnected();
        boolean connecting = session.isConnecting() || ovpn.isConnecting();

        boolean vpnGateSource = ConnectionSource.isVpnGate(this);
        String selected = VpnGateClient.selectedLabel(this);
        statusText.setText(connecting ? "جارٍ الاتصال" : connected ? "متصل" : "غير متصل");
        statusText.setTextColor(connected ? Ui.GREEN : Ui.INK);
        statusSubText.setText(connecting ? "يتم إنشاء النفق المشفر…"
                : connected ? "اتصالك يمر عبر النفق المشفر"
                : vpnGateSource
                        ? (selected != null
                                ? "جاهز للاتصال — " + selected
                                : "اختر سيرفراً مجانياً أولاً")
                        : (ConfigStore.hasConfig(this)
                                ? "جاهز للاتصال بإعدادك الخاص"
                                : "استورد إعدادك الخاص أولاً"));
        powerLabel.setText(connecting ? "جارٍ الاتصال…"
                : connected ? "اضغط لقطع الاتصال" : "اضغط للاتصال");

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(connected ? Ui.GREEN_TINT : Ui.SURFACE);
        bg.setStroke(Ui.dp(this, 2), connected ? Ui.GREEN : Ui.BORDER);
        powerButton.setBackground(bg);
        powerIcon.setColorFilter(connected ? Ui.GREEN : Ui.MUTED);
        powerButton.setEnabled(!connecting);
        if (connecting) {
            if (pulse == null) {
                pulse = ObjectAnimator.ofFloat(powerButton, "alpha", 1f, 0.45f);
                pulse.setDuration(700);
                pulse.setRepeatMode(ValueAnimator.REVERSE);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
            }
            if (!pulse.isRunning()) pulse.start();
        } else {
            if (pulse != null) pulse.cancel();
            powerButton.setAlpha(1f);
        }

        long remaining = QuotaManager.remainingBytes(this);
        long total = QuotaManager.totalBytes(this);
        long used = QuotaManager.usedBytes(this);
        quotaText.setText(QuotaManager.formatMb(remaining) + " MB");
        quotaBar.setProgress(total > 0 ? (int) (remaining * 1000 / total) : 0);
        quotaSubText.setText("استخدمت " + QuotaManager.formatMb(used) + " من "
                + QuotaManager.formatMb(total) + " MB اليوم • إعلانات اليوم: "
                + QuotaManager.adsToday(this) + " من " + QuotaManager.MAX_ADS_PER_DAY);

        sourceText.setText(ConfigStore.hasConfig(this)
                ? "يوجد إعداد محفوظ وجاهز للاتصال"
                : "استورد إعداد WireGuard الخاص بك");
        freeServerText.setText(selected != null
                ? "المختار: " + selected
                : "بدون حد بيانات، اختر دولة واتصل");
        freeCard.setBackground(Ui.sourceCardBg(this, vpnGateSource));
        ownCard.setBackground(Ui.sourceCardBg(this, !vpnGateSource));
        freeCheck.setVisibility(vpnGateSource ? View.VISIBLE : View.GONE);
        ownCheck.setVisibility(vpnGateSource ? View.GONE : View.VISIBLE);
        freeFlagSlot.removeAllViews();
        if (VpnGateClient.selectedCode(this) != null) {
            freeFlagSlot.addView(FlagLoader.flagView(
                    this, VpnGateClient.selectedCode(this), 46));
        } else {
            freeFlagSlot.addView(Ui.icon(this, R.drawable.ic_globe, Ui.GREEN, 26));
        }

        boolean canAd = QuotaManager.canWatchAd(this);
        adButton.setEnabled(canAd);
        adButton.setAlpha(canAd ? 1f : 0.5f);
        adButton.setText(canAd ? "شاهد إعلان واحصل على +30MB" : "وصلت حد إعلانات اليوم (10)");
    }

    private void onConnectClicked() {
        if (session.isConnected() || ovpn.isActive()) {
            if (session.isConnected()) session.disconnect(false);
            if (ovpn.isActive()) ovpn.disconnect();
            refresh();
            return;
        }
        // The power button acts only on the saved current source.
        if (ConnectionSource.isVpnGate(this)) {
            if (!VpnGateClient.hasSelected(this)) {
                startActivity(new Intent(this, ServersActivity.class));
                return;
            }
            if (!VpnGateClient.disclosureAccepted(this)) {
                new AlertDialog.Builder(this)
                        .setTitle("قبل الاتصال بسيرفرات VPN Gate")
                        .setMessage("هذه السيرفرات مجانية ويديرها متطوعون، وليست سيرفرات SudaVPN.\n\n"
                                + "• مشروع VPN Gate يحتفظ بسجلات اتصال لثلاثة أشهر فأكثر، "
                                + "تشمل عنوان IP الحقيقي والوجهات، وكل سيرفر متطوع يحتفظ بسجلات حزم لأسبوعين.\n"
                                + "• لا نعدك بالخصوصية على هذه السيرفرات، فهي لتغيير IP وتجاوز الحجب فقط.\n"
                                + "• السرعة والاستمرار غير مضمونين.")
                        .setPositiveButton("فهمت وأوافق", (d, w) -> {
                            VpnGateClient.setDisclosureAccepted(this, true);
                            connectVpnGate();
                        })
                        .setNegativeButton("إلغاء", null)
                        .show();
                return;
            }
            connectVpnGate();
            return;
        }
        if (!ConfigStore.hasConfig(this)) {
            startActivity(new Intent(this, ImportActivity.class));
            return;
        }
        if (QuotaManager.remainingBytes(this) <= 0) {
            new AlertDialog.Builder(this)
                    .setTitle("انتهت حصتك اليومية")
                    .setMessage("شاهد إعلاناً لتحصل على +30MB أو انتظر تجدد الغد.")
                    .setPositiveButton("حسناً", null)
                    .show();
            return;
        }
        if (!ConfigStore.disclosureAccepted(this)) {
            startActivityForResult(new Intent(this, DisclosureActivity.class), REQ_DISCLOSURE);
            return;
        }
        requestVpnPermissionThenConnect();
    }

    private void connectVpnGate() {
        String ovpnText = VpnGateClient.selectedConfigText(this);
        if (ovpnText == null) {
            // Selected before v0.3.0 stored configs: re-pick to store it.
            new AlertDialog.Builder(this)
                    .setTitle("اختر السيرفر مرة أخرى")
                    .setMessage("إعداد هذا السيرفر غير محفوظ في هذه النسخة بعد. "
                            + "اختره من القائمة مرة واحدة وسيُحفظ للاتصال المباشر.")
                    .setPositiveButton("فتح القائمة", (d, w) ->
                            startActivity(new Intent(this, ServersActivity.class)))
                    .setNegativeButton("إلغاء", null)
                    .show();
            return;
        }
        pendingOvpnConnect = true;
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN_PERMISSION);
        } else {
            startOvpnNow(ovpnText);
        }
    }

    private void startOvpnNow(String ovpnText) {
        pendingOvpnConnect = false;
        try {
            com.tim.openvpn.configuration.OpenVPNConfig config =
                    OpenVpnConfigFactory.fromOvpnText(
                            VpnGateClient.selectedLabel(this), ovpnText);
            if (session.isConnected()) session.disconnect(false);
            ovpn.connect(config);
        } catch (Exception e) {
            new AlertDialog.Builder(this)
                    .setTitle("تعذّر الاتصال")
                    .setMessage(e.getMessage())
                    .setPositiveButton("حسناً", null)
                    .show();
        }
        refresh();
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
            if (ovpn.isActive()) ovpn.disconnect();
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
                if (pendingOvpnConnect) {
                    String ovpnText = VpnGateClient.selectedConfigText(this);
                    if (ovpnText != null) startOvpnNow(ovpnText);
                } else {
                    connectNow();
                }
            } else {
                pendingOvpnConnect = false;
                Toast.makeText(this, "بدون موافقة النظام على VPN لا يمكن الاتصال",
                        Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_AD) {
            if (resultCode == RESULT_OK) {
                if (QuotaManager.grantAdReward(this)) {
                    Toast.makeText(this, "تمت إضافة +30MB إلى حصتك اليوم",
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "وصلت حد إعلانات اليوم (10)",
                            Toast.LENGTH_LONG).show();
                }
            }
            refresh();
        }
    }
}
