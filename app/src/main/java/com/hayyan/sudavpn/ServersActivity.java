package com.hayyan.sudavpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Free servers from VPN Gate's public list (volunteer relays).
 * Fetch, parse, search and selection are real. The OpenVPN engine is not
 * bundled yet (licensing decision pending), so connecting is honestly
 * disabled instead of faked — see SPEC.md.
 */
public class ServersActivity extends Activity {
    private LinearLayout listContainer;
    private LinearLayout stateContainer;
    private EditText searchInput;
    private List<VpnGateClient.Server> allServers = new ArrayList<>();
    private boolean loading;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "سيرفرات مجانية", 24, Ui.WHITE, true));
        Ui.space(root, this, 4);
        root.addView(Ui.text(this,
                "قائمة حية من مشروع VPN Gate الأكاديمي (جامعة تسوكوبا، اليابان). "
                        + "السيرفرات يديرها متطوعون حول العالم، والاستخدام مجاني بدون حد بيانات من SudaVPN.",
                14, Ui.MUTED, false));

        Ui.space(root, this, 16);
        LinearLayout searchRow = Ui.row(this);
        searchInput = new EditText(this);
        searchInput.setHint("ابحث بالدولة أو اسم السيرفر");
        searchInput.setHintTextColor(Ui.FAINT);
        searchInput.setTextColor(Ui.WHITE);
        searchInput.setTextSize(15);
        searchInput.setSingleLine(true);
        searchInput.setBackground(Ui.rounded(this, Ui.SURFACE, 14));
        int pad = Ui.dp(this, 14);
        searchInput.setPadding(pad, Ui.dp(this, 12), pad, Ui.dp(this, 12));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { renderList(); }
        });
        searchRow.addView(searchInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Ui.spaceH(searchRow, this, 8);
        searchRow.addView(Ui.iconButton(this, R.drawable.ic_refresh, Ui.MUTED,
                v -> loadServers()));
        root.addView(searchRow);

        stateContainer = Ui.column(this);
        root.addView(stateContainer);

        listContainer = Ui.column(this);
        root.addView(listContainer);

        setContentView(Ui.screen(this, "السيرفرات", false, Ui.NAV_SERVERS, root));
        loadServers();
    }

    private void loadServers() {
        if (loading) return;
        loading = true;
        showLoading();
        VpnGateClient.fetch(new VpnGateClient.Callback() {
            @Override
            public void onServers(List<VpnGateClient.Server> servers) {
                loading = false;
                if (isFinishing()) return;
                allServers = servers;
                stateContainer.removeAllViews();
                Ui.space(stateContainer, ServersActivity.this, 12);
                stateContainer.addView(Ui.text(ServersActivity.this,
                        servers.size() + " سيرفر متاح الآن، مرتبة بالأفضل",
                        13, Ui.FAINT, false));
                renderList();
            }

            @Override
            public void onError(String message) {
                loading = false;
                if (isFinishing()) return;
                showError(message);
            }
        });
    }

    private void showLoading() {
        stateContainer.removeAllViews();
        listContainer.removeAllViews();
        Ui.space(stateContainer, this, 40);
        ProgressBar spinner = new ProgressBar(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        spinner.setLayoutParams(lp);
        stateContainer.addView(spinner);
        Ui.space(stateContainer, this, 16);
        stateContainer.addView(Ui.centered(this,
                "جارٍ جلب قائمة السيرفرات من VPN Gate…", 15, Ui.MUTED, false));
        stateContainer.addView(Ui.centered(this,
                "القائمة كبيرة وقد تأخذ ثواني", 13, Ui.FAINT, false));
    }

    private void showError(String message) {
        stateContainer.removeAllViews();
        listContainer.removeAllViews();
        LinearLayout card = Ui.card(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(Ui.icon(this, R.drawable.ic_globe, Ui.FAINT, 36));
        Ui.space(card, this, 12);
        card.addView(Ui.centered(this, "تعذّر جلب قائمة السيرفرات", 17, Ui.WHITE, true));
        Ui.space(card, this, 6);
        card.addView(Ui.centered(this,
                "تحقق من اتصالك بالإنترنت ثم حاول مرة أخرى.\n" + message,
                14, Ui.MUTED, false));
        card.addView(Ui.primaryButton(this, "إعادة المحاولة"));
        ((View) card.getChildAt(card.getChildCount() - 1))
                .setOnClickListener(v -> loadServers());
        stateContainer.addView(card);
    }

    private void renderList() {
        listContainer.removeAllViews();
        if (allServers.isEmpty()) return;
        String query = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (VpnGateClient.Server s : allServers) {
            if (shown >= 60) break;
            if (!query.isEmpty()
                    && !s.country.toLowerCase(Locale.ROOT).contains(query)
                    && !s.countryCode.toLowerCase(Locale.ROOT).contains(query)
                    && !s.host.toLowerCase(Locale.ROOT).contains(query)) {
                continue;
            }
            listContainer.addView(serverRow(s, shown == 0));
            shown++;
        }
        if (shown == 0) {
            Ui.space(listContainer, this, 32);
            listContainer.addView(Ui.centered(this,
                    "لا توجد سيرفرات مطابقة لبحثك", 15, Ui.MUTED, false));
        }
    }

    private View serverRow(VpnGateClient.Server s, boolean first) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14));
        row.setBackground(Ui.ripple(this, Color.TRANSPARENT, 12));
        row.setOnClickListener(v -> onServerTapped(s));

        row.addView(Ui.badge(this, s.countryCode.isEmpty() ? "—" : s.countryCode,
                Ui.GREEN_TINT, Ui.GREEN));
        Ui.spaceH(row, this, 12);

        LinearLayout texts = Ui.column(this);
        texts.addView(Ui.text(this, s.country, 16, Ui.WHITE, true));
        texts.addView(Ui.number(this, s.host + " • " + s.sessions + " جلسة",
                12, Ui.FAINT, false));
        ((TextView) texts.getChildAt(1)).setGravity(Gravity.START);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout metrics = Ui.column(this);
        metrics.setGravity(Gravity.CENTER);
        metrics.addView(Ui.number(this, s.pingLabel(), 14, Ui.WHITE, true));
        metrics.addView(Ui.number(this, s.speedLabel(), 12, Ui.MUTED, false));
        row.addView(metrics);
        Ui.spaceH(row, this, 4);
        row.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.FAINT, 20));

        LinearLayout wrap = Ui.column(this);
        if (!first) wrap.addView(Ui.divider(this));
        wrap.addView(row);
        return wrap;
    }

    private void onServerTapped(VpnGateClient.Server s) {
        if (!VpnGateClient.disclosureAccepted(this)) {
            showDisclosure(s);
        } else {
            selectServer(s);
        }
    }

    private void showDisclosure(VpnGateClient.Server s) {
        new AlertDialog.Builder(this)
                .setTitle("قبل الاتصال بسيرفرات VPN Gate")
                .setMessage("هذه السيرفرات مجانية ويديرها متطوعون، وليست سيرفرات SudaVPN.\n\n"
                        + "• مشروع VPN Gate يحتفظ بسجلات اتصال لثلاثة أشهر فأكثر، "
                        + "تشمل عنوان IP الحقيقي والوجهات، وكل سيرفر متطوع يحتفظ بسجلات حزم لأسبوعين.\n"
                        + "• لا نعدك بالخصوصية على هذه السيرفرات، فهي لتغيير IP وتجاوز الحجب فقط.\n"
                        + "• السرعة والاستمرار غير مضمونين، وقد يختفي أي سيرفر في أي وقت.\n"
                        + "• المصدر: قائمة VPN Gate العامة من جامعة تسوكوبا، اليابان.")
                .setPositiveButton("فهمت وأوافق", (d, w) -> {
                    VpnGateClient.setDisclosureAccepted(this, true);
                    selectServer(s);
                })
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void selectServer(VpnGateClient.Server s) {
        VpnGateClient.saveSelected(this, s);
        new AlertDialog.Builder(this)
                .setTitle("تم اختيار السيرفر")
                .setMessage(s.country + " (" + s.countryCode + ") • " + s.host + "\n\n"
                        + "الاتصال الفعلي بسيرفرات VPN Gate يحتاج محرك OpenVPN، "
                        + "وهو غير مضمّن في هذه النسخة بعد بسبب قرار ترخيص لم يُحسم. "
                        + "لن ندّعي اتصالاً غير حقيقي.\n\n"
                        + "حتى يُفعَّل، يمكنك الاتصال بإعداد WireGuard الخاص بك من الشاشة الرئيسية.")
                .setPositiveButton("حسناً", null)
                .show();
    }
}
