package com.hayyan.sudavpn;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.PowerManager;
import android.provider.Settings;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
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

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_VPN_PERMISSION = 1001;
    private static final int REQ_DISCLOSURE = 1002;
    private static final int REQ_AD = 1003;
    /** Selected server + up to 7 same-country alternatives. */
    private static final int MAX_ATTEMPTS = 8;

    private VpnSessionManager session;
    private OpenVpnSessionManager ovpn;
    private TorSessionManager tor;
    private boolean pendingOvpnConnect;
    private boolean pendingTorConnect;
    private boolean preparingServers;
    private String preparingLabel = "جارٍ تجهيز قائمة السيرفرات…";
    private TextView statusText;
    private TextView statusSubText;
    private LinearLayout exitRow;
    private String shownExitCode;
    private FrameLayout powerButton;
    private ImageView powerIcon;
    private TextView powerLabel;
    private ObjectAnimator pulse;
    private TextView quotaText;
    private TextView quotaSubText;
    private ProgressBar quotaBar;
    private TextView sourceText;
    private TextView freeServerText;
    private TextView torText;
    private LinearLayout freeCard;
    private LinearLayout torCard;
    private LinearLayout ownCard;
    private LinearLayout freeFlagSlot;
    private LinearLayout torFlagSlot;
    private TextView freeCheck;
    private TextView torCheck;
    private TextView ownCheck;
    private Button adButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = VpnSessionManager.get(this);
        ovpn = OpenVpnSessionManager.get(this);
        tor = TorSessionManager.get(this);
        QuotaManager.ensureToday(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        session.setListener(this::refresh);
        ovpn.setListener(new OpenVpnSessionManager.Listener() {
            @Override public void onStateChanged() { refresh(); }
            @Override public void onFailure(String reason, String technical) {
                SpannableString message = new SpannableString(
                        reason + "\n\n" + technical
                                + "\nالسجل الكامل في الإعدادات ← تشخيص آخر اتصال.");
                message.setSpan(new RelativeSizeSpan(0.78f),
                        reason.length(), message.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("تعذّر الاتصال")
                        .setMessage(message)
                        .setPositiveButton("حسناً", null)
                        .show();
                refresh();
            }
        });
        tor.setListener(new TorSessionManager.Listener() {
            @Override public void onStateChanged() { refresh(); }
            @Override public void onFailure(String reason, String technical) {
                SpannableString message = new SpannableString(
                        reason + "\n\n" + technical
                                + "\nالسجل الكامل في الإعدادات ← تشخيص آخر اتصال.");
                message.setSpan(new RelativeSizeSpan(0.78f),
                        reason.length(), message.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("تعذّر اتصال Tor")
                        .setMessage(message)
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
        tor.setListener(null);
        super.onPause();
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);

        Ui.space(root, this, 2);
        statusText = Ui.centered(this, "غير متصل", 25, Ui.INK, true);
        root.addView(statusText);
        Ui.space(root, this, 2);
        statusSubText = Ui.centered(this, "اتصالك غير محمي الآن", 13.5f, Ui.MUTED, false);
        statusSubText.setSingleLine(true);
        statusSubText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        root.addView(statusSubText);
        // Actual exit country (v0.3.6): VPN Gate classifies servers
        // by operator, so the exit IP may sit in another country
        // (Romania server, Tokyo exit — user report 2026-12-17).
        exitRow = Ui.row(this);
        exitRow.setGravity(Gravity.CENTER);
        exitRow.setVisibility(View.GONE);
        root.addView(exitRow);

        // Power button: the hero of the screen, compact enough that the
        // whole home fits one phone screen without scrolling.
        Ui.space(root, this, 6);
        powerButton = new FrameLayout(this);
        // 92dp since v0.5.0 added the Tor card: four cards below
        // must still leave the ad button fully above the bottom nav
        // (112dp with three cards already filled the phone screen,
        // screenshot 2026-12-17).
        int size = Ui.dp(this, 92);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(size, size);
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        powerButton.setLayoutParams(bp);
        powerIcon = new ImageView(this);
        powerIcon.setImageResource(R.drawable.ic_power);
        int iconSize = Ui.dp(this, 40);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(iconSize, iconSize);
        ip.gravity = Gravity.CENTER;
        powerIcon.setLayoutParams(ip);
        powerButton.addView(powerIcon);
        powerButton.setOnClickListener(v -> onConnectClicked());
        root.addView(powerButton);
        Ui.space(root, this, 6);
        powerLabel = Ui.centered(this, "اضغط للاتصال", 14.5f, Ui.MUTED, false);
        root.addView(powerLabel);

        // Free servers source (VPN Gate). Tapping the card makes it the
        // current source; the change button opens the server list.
        freeCard = Ui.card(this);
        LinearLayout freeRow = Ui.row(this);
        freeFlagSlot = Ui.column(this);
        freeFlagSlot.setGravity(Gravity.CENTER);
        freeFlagSlot.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 56), ViewGroup.LayoutParams.WRAP_CONTENT));
        freeRow.addView(freeFlagSlot);
        Ui.spaceH(freeRow, this, 12);
        LinearLayout freeTexts = Ui.column(this);
        LinearLayout freeTitleRow = Ui.row(this);
        TextView freeTitle = Ui.text(this, "سيرفرات مجانية", 15.5f, Ui.INK, true);
        freeTitle.setSingleLine(true);
        freeTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        freeTitleRow.addView(freeTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.spaceH(freeTitleRow, this, 6);
        freeCheck = Ui.badge(this, "الحالي", Ui.GREEN_TINT, Ui.GREEN);
        freeTitleRow.addView(freeCheck);
        freeTexts.addView(freeTitleRow);
        freeServerText = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        freeServerText.setMaxLines(2);
        freeServerText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        freeTexts.addView(freeServerText);
        freeRow.addView(freeTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        freeRow.addView(changeButton(v ->
                startActivity(new Intent(this, ServersActivity.class))));
        freeCard.addView(freeRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        freeCard.setOnClickListener(v -> {
            if (VpnGateClient.hasSelected(this)) {
                ConnectionSource.set(this, ConnectionSource.VPN_GATE);
                refresh();
            } else {
                startActivity(new Intent(this, ServersActivity.class));
            }
        });
        Ui.space(root, this, 4);
        root.addView(freeCard);

        // Embedded free Tor source (v0.5.0). Tapping makes it the
        // current source; change opens exit-country choice.
        torCard = Ui.card(this);
        LinearLayout torRow = Ui.row(this);
        torFlagSlot = Ui.column(this);
        torFlagSlot.setGravity(Gravity.CENTER);
        torFlagSlot.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 56), ViewGroup.LayoutParams.WRAP_CONTENT));
        torRow.addView(torFlagSlot);
        Ui.spaceH(torRow, this, 12);
        LinearLayout torTexts = Ui.column(this);
        LinearLayout torTitleRow = Ui.row(this);
        TextView torTitle = Ui.text(this, "Tor المجاني", 15.5f, Ui.INK, true);
        torTitle.setSingleLine(true);
        torTitleRow.addView(torTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.spaceH(torTitleRow, this, 6);
        torCheck = Ui.badge(this, "الحالي", Ui.GREEN_TINT, Ui.GREEN);
        torTitleRow.addView(torCheck);
        torTexts.addView(torTitleRow);
        torText = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        torText.setMaxLines(2);
        torText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        torTexts.addView(torText);
        torRow.addView(torTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        torRow.addView(changeButton(v ->
                startActivity(new Intent(this, TorActivity.class))));
        torCard.addView(torRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        torCard.setOnClickListener(v -> {
            ConnectionSource.set(this, ConnectionSource.TOR);
            refresh();
        });
        root.addView(torCard);

        // Own WireGuard config source.
        ownCard = Ui.card(this);
        LinearLayout ownRow = Ui.row(this);
        LinearLayout ownIconSlot = Ui.column(this);
        ownIconSlot.setGravity(Gravity.CENTER);
        ownIconSlot.setLayoutParams(new LinearLayout.LayoutParams(
                Ui.dp(this, 56), ViewGroup.LayoutParams.WRAP_CONTENT));
        ownIconSlot.addView(Ui.icon(this, R.drawable.ic_lock, Ui.MUTED, 26));
        ownRow.addView(ownIconSlot);
        Ui.spaceH(ownRow, this, 12);
        LinearLayout ownTexts = Ui.column(this);
        LinearLayout ownTitleRow = Ui.row(this);
        TextView ownTitle = Ui.text(this, "إعدادي الخاص", 15.5f, Ui.INK, true);
        ownTitle.setSingleLine(true);
        ownTitleRow.addView(ownTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.spaceH(ownTitleRow, this, 6);
        ownCheck = Ui.badge(this, "الحالي", Ui.GREEN_TINT, Ui.GREEN);
        ownTitleRow.addView(ownCheck);
        ownTexts.addView(ownTitleRow);
        sourceText = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        sourceText.setMaxLines(2);
        sourceText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ownTexts.addView(sourceText);
        ownRow.addView(ownTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ownRow.addView(changeButton(v ->
                startActivity(new Intent(this, ImportActivity.class))));
        ownCard.addView(ownRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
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
        quotaRow.addView(Ui.text(this, "حصتك المجانية اليوم", 13.5f, Ui.MUTED, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quotaText = Ui.number(this, "", 15.5f, Ui.INK, true);
        quotaRow.addView(quotaText);
        quotaCard.addView(quotaRow);
        quotaBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        quotaBar.setMax(1000);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 6));
        barLp.topMargin = Ui.dp(this, 10);
        quotaBar.setLayoutParams(barLp);
        quotaCard.addView(quotaBar);
        quotaSubText = Ui.text(this, "", 12f, Ui.FAINT, false);
        quotaSubText.setSingleLine(true);
        quotaSubText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 8);
        quotaSubText.setLayoutParams(subLp);
        quotaCard.addView(quotaSubText);
        root.addView(quotaCard);

        // Flexible spacer absorbs extra height; cards never stretch.
        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(
                1, Ui.dp(this, 4), 1f));

        adButton = Ui.secondaryButton(this, "شاهد إعلان واحصل على +30MB");
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48));
        adLp.topMargin = Ui.dp(this, 8);
        adButton.setLayoutParams(adLp);
        adButton.setOnClickListener(v -> onWatchAdClicked());
        root.addView(adButton);

        setContentView(Ui.screenFixed(this, "SudaVPN", Ui.NAV_HOME, root));
    }

    private TextView changeButton(View.OnClickListener click) {
        TextView change = Ui.text(this, "تغيير", 14, Ui.GREEN, true);
        change.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        change.setOnClickListener(click);
        return change;
    }

    private void refresh() {
        boolean connected = session.isConnected() || ovpn.isConnected()
                || tor.isConnected();
        boolean connecting = session.isConnecting() || ovpn.isConnecting()
                || tor.isConnecting() || preparingServers;

        boolean vpnGateSource = ConnectionSource.isVpnGate(this);
        boolean torSource = ConnectionSource.isTor(this);
        boolean ownSource = ConnectionSource.isOwn(this);
        String selected = VpnGateClient.selectedLabel(this);
        String torCode = TorSessionManager.selectedCode(this);
        boolean dropped = (ovpn.isDropped() || tor.isDropped()) && !connected;
        statusText.setText(connecting ? "جارٍ الاتصال" : connected ? "متصل" : "غير متصل");
        statusText.setTextColor(connected ? Ui.GREEN
                : dropped ? Ui.RED : Ui.INK);
        statusSubText.setText(preparingServers ? preparingLabel
                : tor.isConnecting() ? tor.connectingLabel()
                : ovpn.isConnecting() ? ovpn.connectingLabel()
                : connecting ? "يتم إنشاء النفق المشفر…"
                : tor.isConnected()
                        ? "متصل عبر Tor المجاني — مخرج "
                                + TorConfig.arabicName(tor.chosenCode())
                : connected ? "اتصالك يمر عبر النفق المشفر"
                : torSource
                        ? "جاهز للاتصال عبر Tor — مخرج "
                                + TorConfig.arabicName(torCode)
                        : vpnGateSource
                        ? (selected != null
                                ? "جاهز للاتصال — " + selected
                                : "اختر سيرفراً مجانياً أولاً")
                        : (ConfigStore.hasConfig(this)
                                ? "جاهز للاتصال بإعدادك الخاص"
                                : "استورد إعدادك الخاص أولاً"));
        ExitCountryChecker.Result exit = tor.exitResult() != null
                ? tor.exitResult() : ovpn.exitResult();
        boolean exitMismatch = tor.exitResult() == null
                && ovpn.exitMismatch();
        if (exit != null) {
            String exitKey = exit.countryCode + (exitMismatch ? "!" : "");
            if (!exitKey.equals(shownExitCode)) {
                shownExitCode = exitKey;
                exitRow.removeAllViews();
                exitRow.addView(FlagLoader.flagView(
                        this, exit.countryCode, 36));
                Ui.spaceH(exitRow, this, 8);
                exitRow.addView(Ui.text(this,
                        ExitCountryChecker.displayLine(exit)
                                + (exitMismatch
                                        ? " — دولة المخرج تختلف عن دولة السيرفر"
                                        : ""),
                        13, exitMismatch ? Ui.RED : Ui.GREEN,
                        true));
            }
            exitRow.setVisibility(View.VISIBLE);
        } else {
            shownExitCode = null;
            exitRow.setVisibility(View.GONE);
        }
        powerLabel.setText(connecting ? "اضغط للإلغاء"
                : connected ? "اضغط لقطع الاتصال" : "اضغط للاتصال");

        // State colours (user request): white = normal/ready,
        // filled Sudan green = connected, filled red = dropped,
        // white with green ring (pulsing) = connecting/reconnecting.
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (connected) {
            bg.setColor(Ui.GREEN);
            bg.setStroke(Ui.dp(this, 2), Ui.GREEN);
            powerIcon.setColorFilter(0xFFFFFFFF);
        } else if (dropped && !connecting) {
            bg.setColor(Ui.RED);
            bg.setStroke(Ui.dp(this, 2), Ui.RED);
            powerIcon.setColorFilter(0xFFFFFFFF);
        } else if (connecting) {
            bg.setColor(0xFFFFFFFF);
            bg.setStroke(Ui.dp(this, 3), dropped ? Ui.RED : Ui.GREEN);
            powerIcon.setColorFilter(dropped ? Ui.RED : Ui.GREEN);
        } else {
            bg.setColor(0xFFFFFFFF);
            bg.setStroke(Ui.dp(this, 2), Ui.BORDER);
            powerIcon.setColorFilter(Ui.INK);
        }
        powerButton.setBackground(bg);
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
                + QuotaManager.formatMb(total) + " MB • إعلانات اليوم: "
                + QuotaManager.adsToday(this) + "/" + QuotaManager.MAX_ADS_PER_DAY);

        sourceText.setText(ConfigStore.hasConfig(this)
                ? "إعداد WireGuard محفوظ وجاهز للاتصال"
                : "استورد إعداد WireGuard الخاص بك");
        freeServerText.setText(selected != null
                ? "VPN Gate • " + selected
                : "VPN Gate • بدون حد بيانات، اختر دولة واتصل");
        torText.setText("Tor • مخرج " + TorConfig.arabicName(torCode)
                + " (" + torCode + ") • مجاني، أبطأ، بلا مكالمات");
        freeCard.setBackground(Ui.sourceCardBg(this, vpnGateSource));
        torCard.setBackground(Ui.sourceCardBg(this, torSource));
        ownCard.setBackground(Ui.sourceCardBg(this, ownSource));
        freeCheck.setVisibility(vpnGateSource ? View.VISIBLE : View.GONE);
        torCheck.setVisibility(torSource ? View.VISIBLE : View.GONE);
        ownCheck.setVisibility(ownSource ? View.VISIBLE : View.GONE);
        torFlagSlot.removeAllViews();
        torFlagSlot.addView(FlagLoader.flagView(this, torCode, 52));
        freeFlagSlot.removeAllViews();
        if (VpnGateClient.selectedCode(this) != null) {
            freeFlagSlot.addView(FlagLoader.flagView(
                    this, VpnGateClient.selectedCode(this), 52));
        } else {
            freeFlagSlot.addView(Ui.icon(this, R.drawable.ic_globe, Ui.GREEN, 26));
        }

        boolean canAd = QuotaManager.canWatchAd(this);
        adButton.setEnabled(canAd);
        adButton.setAlpha(canAd ? 1f : 0.5f);
        adButton.setText(canAd ? "شاهد إعلان واحصل على +30MB" : "وصلت حد إعلانات اليوم (10)");
    }

    private void onConnectClicked() {
        if (preparingServers) {
            preparingServers = false;
            refresh();
            return;
        }
        if (session.isConnected() || ovpn.isActive() || tor.isActive()) {
            if (session.isConnected()) session.disconnect(false);
            if (ovpn.isActive()) ovpn.disconnect();
            if (tor.isActive()) tor.disconnect();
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
                                + "• السرعة والاستمرار غير مضمونين، وقد يجرّب التطبيق سيرفرات بديلة من نفس الدولة فقط عند فشل المختار، ولن يبدّل الدولة دون علمك.\n"
                                + "• دولة السيرفر حسب تصنيف VPN Gate، وقد يختلف مخرج IP الفعلي عند بعض المتطوعين؛ قبل الاتصال يفحص التطبيق دولة مخرج كل سيرفر مرشح عبر ipwho.is (تُرسل عناوين السيرفرات فقط، دون أي بيانات عنك) ولا يتصل تلقائياً إلا بسيرفر مخرجه يطابق الدولة المختارة، وبعد الاتصال يعيد فحص المخرج الفعلي ويعرضه في الرئيسية.")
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
        if (ConnectionSource.isTor(this)) {
            if (!TorSessionManager.disclosureAccepted(this)) {
                new AlertDialog.Builder(this)
                        .setTitle("قبل الاتصال عبر Tor المجاني")
                        .setMessage("Tor شبكة محطات متطوعة مدمجة في التطبيق، "
                                + "ووصولها مجاني ولا يُباع أبداً.\n\n"
                                + "• أبطأ من VPN العادي، وقد يأخذ الاتصال دقيقة.\n"
                                + "• المكالمات الصوتية والمرئية لن تعمل: UDP يُسقط داخل النفق لمنع التسريب، وDNS يمر عبر Tor.\n"
                                + "• بعض المواقع تحجب مخارج Tor أو تطلب تحققاً إضافياً.\n"
                                + "• دولة الخروج مثبّتة على اختيارك؛ إن لم تتوفر سيفشل الاتصال صراحة ولن نبدّل الدولة دون علمك، وبعد الاتصال يتحقق التطبيق من دولة IP الفعلية ويقطع عند أي اختلاف.")
                        .setPositiveButton("فهمت وأوافق", (d, w) -> {
                            TorSessionManager.setDisclosureAccepted(this, true);
                            connectTor();
                        })
                        .setNegativeButton("إلغاء", null)
                        .show();
                return;
            }
            connectTor();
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

    /**
     * Ask once, politely, to exempt SudaVPN from battery optimization:
     * aggressive OEM battery savers kill the VPN service and look like
     * a sudden disconnect. Declining is remembered and never re-asked.
     */
    private void maybeAskBatteryExemption() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) {
                return;
            }
            android.content.SharedPreferences prefs =
                    getSharedPreferences("sudavpn", MODE_PRIVATE);
            if (prefs.getBoolean("battery_asked", false)) return;
            prefs.edit().putBoolean("battery_asked", true).apply();
            new AlertDialog.Builder(this)
                    .setTitle("منع قطع الاتصال المفاجئ")
                    .setMessage("بعض الهواتف توقف التطبيقات في الخلفية لتوفير البطارية، "
                            + "فيُقطع الـVPN فجأة. اسمح لـSudaVPN بالعمل دون قيود بطارية "
                            + "ليبقى الاتصال ثابتاً. يمكنك الرفض، ولن نسألك مرة أخرى.")
                    .setPositiveButton("السماح", (d, w) -> {
                        try {
                            startActivity(new Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("لاحقاً", null)
                    .show();
        } catch (Exception ignored) {
        }
    }

    private void connectVpnGate() {
        if (VpnGateClient.selectedConfigText(this) == null) {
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
        maybeAskBatteryExemption();
        pendingOvpnConnect = true;
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN_PERMISSION);
        } else {
            startOvpnNow();
        }
    }

    private void connectTor() {
        maybeAskBatteryExemption();
        pendingTorConnect = true;
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN_PERMISSION);
        } else {
            startTorNow();
        }
    }

    private void startTorNow() {
        pendingTorConnect = false;
        if (session.isConnected()) session.disconnect(false);
        if (ovpn.isActive()) ovpn.disconnect();
        tor.connect();
        refresh();
    }

    /**
     * Fresh server list at connect time (v0.3.5): volunteer servers
     * churn fast — the user's three US servers had left the list
     * within the hour, and connecting from the cached list kept
     * trying dead ones. Always fetch fresh first (v0.3.7: up to 3
     * attempts on reset/timeout). Only when every attempt fails do
     * we fall back — to the last saved full list (selected server
     * first, then same-country alternatives up to 8, list age named
     * in diagnostics and the failure message), never to one saved
     * server alone while a saved list exists, and never to another
     * country. Phone failure 2026-12-17 17:44: one reset fetch +
     * dead saved Romania volunteer = total failure.
     */
    private void startOvpnNow() {
        pendingOvpnConnect = false;
        if (session.isConnected()) session.disconnect(false);
        if (tor.isActive()) tor.disconnect();
        preparingServers = true;
        refresh();
        VpnGateClient.fetchFresh(this, new VpnGateClient.Callback() {
            @Override
            public void onServers(List<VpnGateClient.Server> servers) {
                if (!preparingServers) return;
                verifyExitThenConnect(buildPending(servers),
                        listNote(servers), null);
            }

            @Override
            public void onError(String message) {
                if (!preparingServers) return;
                VpnGateClient.SavedList saved =
                        VpnGateClient.savedList(MainActivity.this);
                if (saved != null) {
                    String age = VpnGateClient.ageLabel(
                            saved.savedAtMs, System.currentTimeMillis());
                    String note = "تعذّر تحديث قائمة السيرفرات بعد "
                            + VpnGateClient.MAX_FETCH_ATTEMPTS
                            + " محاولات (" + message
                            + ")؛ استعمال قائمة محفوظة " + age + ": "
                            + saved.servers.size() + " سيرفراً، منها "
                            + sameCountryCount(saved.servers)
                            + " من دولة الاختيار ("
                            + VpnGateClient.selectedCode(MainActivity.this)
                            + ")";
                    verifyExitThenConnect(buildPending(saved.servers),
                            note,
                            "استُعملت قائمة محفوظة " + age
                                    + " لأن تحديث القائمة تعذّر.");
                } else {
                    verifyExitThenConnect(buildPending(null),
                            "تعذّر تحديث قائمة السيرفرات بعد "
                                    + VpnGateClient.MAX_FETCH_ATTEMPTS
                                    + " محاولات (" + message
                                    + ") ولا توجد قائمة محفوظة؛ "
                                    + "تجربة السيرفر المحفوظ وحده",
                            "لا توجد قائمة محفوظة بعد؛ جُرّب السيرفر "
                                    + "المحفوظ وحده.");
                }
            }
        });
    }

    private int sameCountryCount(List<VpnGateClient.Server> servers) {
        String code = VpnGateClient.selectedCode(this);
        int same = 0;
        if (servers != null && code != null) {
            for (VpnGateClient.Server s : servers) {
                if (code.equalsIgnoreCase(s.countryCode)) same++;
            }
        }
        return same;
    }

    /** Diagnostics line: how fresh the list was and country supply. */
    private String listNote(List<VpnGateClient.Server> servers) {
        String code = VpnGateClient.selectedCode(this);
        return "قائمة سيرفرات محدّثة لحظة الاتصال: "
                + (servers == null ? 0 : servers.size()) + " سيرفراً، منها "
                + sameCountryCount(servers) + " من دولة الاختيار (" + code + ")";
    }

    /** One same-country candidate awaiting exit verification. */
    private static final class Pending {
        final VpnGateClient.Server server;
        final String label;
        final String config;
        final String ip;

        Pending(VpnGateClient.Server server, String label,
                String config, String ip) {
            this.server = server;
            this.label = label;
            this.config = config;
            this.ip = ip;
        }
    }

    /**
     * Same-country candidates from the FRESH list, ALL of them in
     * attempt order (v0.4.0: UDP first, then 443/tcp, then other
     * TCP; selected host first within its rank) — v0.4.2 verifies
     * the exit country of every one before choosing, so the cap
     * of MAX_ATTEMPTS applies after verification, not before.
     * Never another country. When the list has no server from
     * the chosen country (or the fetch failed), only the saved
     * selected server is a candidate.
     */
    private List<Pending> buildPending(
            List<VpnGateClient.Server> servers) {
        List<Pending> pending = new ArrayList<>();
        String selectedHost = VpnGateClient.selectedHost(this);
        String selectedCode = VpnGateClient.selectedCode(this);
        if (servers != null && selectedCode != null) {
            List<ServerSelection.Entry> pool = new ArrayList<>();
            for (int i = 0; i < servers.size(); i++) {
                VpnGateClient.Server srv = servers.get(i);
                if (!selectedCode.equalsIgnoreCase(srv.countryCode)) continue;
                String config = VpnGateClient.configText(srv);
                if (config == null) continue;
                int[] portProto = remotePortProto(config);
                pool.add(new ServerSelection.Entry(srv.host, srv.countryCode,
                        srv.score, srv.pingMs, portProto[0],
                        portProto[1] == 1 ? "udp" : "tcp", i));
            }
            for (ServerSelection.Entry e : ServerSelection.ordered(
                    selectedCode, selectedHost, pool, pool.size())) {
                VpnGateClient.Server srv = servers.get(e.index);
                String config = VpnGateClient.configText(srv);
                if (config == null) continue;
                pending.add(new Pending(srv, VpnGateClient.label(srv),
                        config, srv.ip));
            }
            if (!pending.isEmpty()) return pending;
        }
        String savedConfig = VpnGateClient.selectedConfigText(this);
        String ip = VpnGateClient.selectedIp(this);
        if (ip == null || ip.isEmpty()) ip = remoteHost(savedConfig);
        pending.add(new Pending(null, VpnGateClient.selectedLabel(this),
                savedConfig, ip));
        return pending;
    }

    /**
     * Exit verification before connecting (v0.4.2, user order:
     * «عايز رومانيا ما عايز اليابان» — opengw is classified
     * Romania but exits in Japan and must not be presented as
     * Romania). Every same-country candidate's server IP is
     * geolocated (ipwho.is, cached 24h); automatic connection
     * uses ONLY true-exit matches. With no match the app says so
     * plainly, never switches country, and connects to a
     * mismatched/unverified server only after an explicit
     * warning and the user's own tap.
     */
    private void verifyExitThenConnect(List<Pending> pending,
                                       String listNote,
                                       String failureNote) {
        String targetCode = VpnGateClient.selectedCode(this);
        preparingLabel = "جارٍ التحقق من دولة المخرج الفعلية…";
        refresh();
        List<String> ips = new ArrayList<>();
        for (Pending cand : pending) ips.add(cand.ip);
        ServerExitGeo.lookupAsync(this, ips, results -> {
            if (!preparingServers) return; // user cancelled
            List<ServerExitGeo.Result> ordered = new ArrayList<>();
            int match = 0;
            int mismatch = 0;
            int unknown = 0;
            java.util.LinkedHashSet<String> exitNames =
                    new java.util.LinkedHashSet<>();
            for (Pending cand : pending) {
                ServerExitGeo.Result r = cand.ip != null
                        ? results.get(cand.ip) : null;
                ordered.add(r);
                switch (ServerExitGeo.classify(targetCode, r)) {
                    case MATCH: match++; break;
                    case MISMATCH:
                        mismatch++;
                        exitNames.add(ExitCountryChecker.arabicName(
                                r.countryCode, r.countryName));
                        break;
                    default: unknown++; break;
                }
            }
            String geoNote = "فحص دولة المخرج قبل الاتصال (ipwho.is): "
                    + pending.size() + " مرشحاً من دولة الاختيار ("
                    + targetCode + ")، مطابق " + match
                    + "، مختلف المخرج " + mismatch
                    + "، غير مؤكد " + unknown;
            List<Integer> auto = ServerExitGeo.autoConnectIndexes(
                    targetCode, ordered, MAX_ATTEMPTS);
            if (!auto.isEmpty()) {
                preparingServers = false;
                List<OpenVpnSessionManager.Candidate> candidates =
                        new ArrayList<>();
                for (int i : auto) {
                    Pending cand = pending.get(i);
                    candidates.add(new OpenVpnSessionManager.Candidate(
                            cand.label, cand.config, cand.server,
                            targetCode));
                }
                ovpn.connect(candidates, countryLabel(),
                        listNote + "\n" + geoNote, failureNote);
                refresh();
                return;
            }
            // No true-exit server: say it plainly, ask explicitly.
            String country = countryLabel();
            StringBuilder message = new StringBuilder();
            message.append("لا يوجد الآن سيرفر مخرجه الحقيقي ")
                    .append(country)
                    .append(" في قائمة VPN Gate المجانية.\n\n");
            if (mismatch > 0) {
                message.append("السيرفرات المصنّفة ").append(country)
                        .append(" مخرجها الفعلي: ")
                        .append(String.join("، ", exitNames))
                        .append(". لن نقدّمها لك على أنها ")
                        .append(country).append(".\n");
            }
            if (unknown > 0) {
                message.append("وتعذّر التحقق من مخرج ")
                        .append(unknown).append(" سيرفراً الآن.\n");
            }
            message.append("\nلن نبدّل الدولة تلقائياً. يمكنك اختيار دولة "
                    + "أخرى من القائمة، أو الاتصال رغم ذلك باختيارك.");
            new AlertDialog.Builder(this)
                    .setTitle("لا يوجد مخرج " + country + " حقيقي الآن")
                    .setMessage(message.toString())
                    .setPositiveButton(mismatch > 0
                                    ? "الاتصال رغم اختلاف المخرج"
                                    : "الاتصال رغم تعذّر التحقق",
                            (d, w) -> {
                                preparingServers = false;
                                // Unknown first (may still match),
                                // then known mismatches, labelled.
                                List<OpenVpnSessionManager.Candidate>
                                        candidates = new ArrayList<>();
                                for (int pass = 0; pass < 2
                                        && candidates.size()
                                                < MAX_ATTEMPTS; pass++) {
                                    for (int i = 0; i < pending.size()
                                            && candidates.size()
                                                    < MAX_ATTEMPTS; i++) {
                                        ServerExitGeo.Status st =
                                                ServerExitGeo.classify(
                                                        targetCode,
                                                        ordered.get(i));
                                        boolean want = pass == 0
                                                ? st == ServerExitGeo.Status.UNKNOWN
                                                : st == ServerExitGeo.Status.MISMATCH;
                                        if (!want) continue;
                                        Pending cand = pending.get(i);
                                        String label = cand.label
                                                + (st == ServerExitGeo.Status.MISMATCH
                                                        ? " — المخرج الفعلي: "
                                                                + ExitCountryChecker.arabicName(
                                                                        ordered.get(i).countryCode,
                                                                        ordered.get(i).countryName)
                                                        : " — المخرج غير مؤكد");
                                        candidates.add(
                                                new OpenVpnSessionManager.Candidate(
                                                        label, cand.config,
                                                        cand.server,
                                                        targetCode));
                                    }
                                }
                                ovpn.connect(candidates, countryLabel(),
                                        listNote + "\n" + geoNote
                                                + "\nاتصال باختيار المستخدم"
                                                + " رغم التحذير",
                                        failureNote);
                                refresh();
                            })
                    .setNegativeButton("إلغاء", (d, w) -> {
                        preparingServers = false;
                        refresh();
                    })
                    .setOnCancelListener(d -> {
                        preparingServers = false;
                        refresh();
                    })
                    .show();
            refresh();
        });
    }

    /** Remote host literal from a config's first remote line. */
    private static String remoteHost(String config) {
        if (config == null) return null;
        for (String raw : config.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("remote ")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2) return parts[1];
            }
        }
        return null;
    }

    /** {port, isUdp?1:0} from the first remote/proto lines of a config. */
    private static int[] remotePortProto(String config) {
        int port = 0;
        int udp = 0;
        for (String raw : config.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("remote ")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 3) {
                    try {
                        port = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (parts.length >= 4
                        && parts[3].toLowerCase(java.util.Locale.ROOT)
                                .startsWith("udp")) {
                    udp = 1;
                }
            } else if (line.startsWith("proto ")
                    && line.substring(6).trim().toLowerCase(
                            java.util.Locale.ROOT).startsWith("udp")) {
                udp = 1;
            }
        }
        return new int[]{port, udp};
    }

    /** Arabic name of the chosen country for status/failure text. */
    private String countryLabel() {
        String code = VpnGateClient.selectedCode(this);
        String country = VpnGateClient.selectedCountry(this);
        if (code == null) return country != null ? country : "";
        switch (code.toUpperCase(java.util.Locale.ROOT)) {
            case "US": return "الولايات المتحدة";
            case "JP": return "اليابان";
            case "KR": return "كوريا الجنوبية";
            case "DE": return "ألمانيا";
            case "GB": return "بريطانيا";
            case "FR": return "فرنسا";
            case "NL": return "هولندا";
            case "CA": return "كندا";
            case "AU": return "أستراليا";
            case "SG": return "سنغافورة";
            case "IN": return "الهند";
            case "BR": return "البرازيل";
            case "RU": return "روسيا";
            case "TR": return "تركيا";
            case "AE": return "الإمارات";
            case "SA": return "السعودية";
            case "EG": return "مصر";
            default: return ExitCountryChecker.arabicName(code, country);
        }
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
            if (tor.isActive()) tor.disconnect();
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
                if (pendingTorConnect) {
                    startTorNow();
                } else if (pendingOvpnConnect) {
                    startOvpnNow();
                } else {
                    connectNow();
                }
            } else {
                pendingOvpnConnect = false;
                pendingTorConnect = false;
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
