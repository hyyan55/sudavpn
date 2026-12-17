package com.hayyan.sudavpn;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "الإعدادات", 24, Ui.INK, true));
        Ui.space(root, this, 16);

        root.addView(sectionLabel("الاتصال"));
        root.addView(settingRow(R.drawable.ic_lock, "إعداد WireGuard الخاص",
                ConfigStore.hasConfig(this) ? "يوجد إعداد محفوظ" : "لا يوجد إعداد بعد",
                v -> startActivity(new Intent(this, ImportActivity.class))));
        root.addView(Ui.divider(this));
        root.addView(settingRow(R.drawable.ic_server, "سيرفرات VPN Gate المجانية",
                "قائمة حية من مشروع جامعة تسوكوبا",
                v -> startActivity(new Intent(this, ServersActivity.class))));

        Ui.space(root, this, 24);
        root.addView(sectionLabel("الخصوصية"));
        root.addView(settingRow(R.drawable.ic_shield, "إفصاح الاتصال",
                "ما البيانات التي يراها مشغّل السيرفر",
                v -> startActivity(new Intent(this, DisclosureActivity.class))));

        Ui.space(root, this, 24);
        root.addView(sectionLabel("تشخيص آخر اتصال"));
        LinearLayout diag = Ui.card(this);
        String lastAttempt = DiagnosticsStore.load(this);
        TextView diagText = Ui.text(this,
                lastAttempt != null ? lastAttempt
                        : "لا توجد محاولة اتصال VPN Gate مسجلة بعد.",
                12.5f, Ui.MUTED, false);
        diagText.setTypeface(android.graphics.Typeface.MONOSPACE);
        diagText.setTextIsSelectable(true);
        diag.addView(diagText);
        root.addView(diag);
        Ui.space(root, this, 10);
        Button copyDiag = Ui.secondaryButton(this, "نسخ التشخيص");
        copyDiag.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));
        copyDiag.setOnClickListener(v -> {
            String text = DiagnosticsStore.load(this);
            if (text == null) {
                Toast.makeText(this,
                        "لا يوجد تشخيص محفوظ بعد", Toast.LENGTH_SHORT)
                        .show();
                return;
            }
            ClipboardManager clipboard = (ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(
                        ClipData.newPlainText("SudaVPN diagnostics", text));
                Toast.makeText(this, "تم نسخ التشخيص",
                        Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(copyDiag);

        Ui.space(root, this, 24);
        root.addView(sectionLabel("عن التطبيق"));
        LinearLayout about = Ui.card(this);
        about.addView(Ui.text(this, "SudaVPN", 17, Ui.INK, true));
        Ui.space(about, this, 4);
        about.addView(Ui.text(this,
                // Read from the package, never hardcoded: this
                // card said 0.3.1 while the app was 0.3.9.
                "الإصدار " + AppVersion.name(this) + " (نسخة اختبار)\n"
                        + "مفتوح المصدر بترخيص AGPLv3: github.com/hyyan55/sudavpn\n"
                        + "سيرفرات VPN Gate مصدرها القائمة العامة لمشروع VPN Gate الأكاديمي، "
                        + "جامعة تسوكوبا، اليابان، ويديرها متطوعون. "
                        + "أعلام الدول من Flagpedia (ملكية عامة).",
                14, Ui.MUTED, false));
        root.addView(about);

        setContentView(Ui.screen(this, "الإعدادات", false, Ui.NAV_SETTINGS, root));
    }

    private TextView sectionLabel(String s) {
        TextView t = Ui.text(this, s, 13, Ui.FAINT, true);
        return t;
    }

    private View settingRow(int iconRes, String title, String subtitle,
                            View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14));
        row.setBackground(Ui.ripple(this, Color.TRANSPARENT, 12));
        row.setOnClickListener(click);
        row.addView(Ui.icon(this, iconRes, Ui.MUTED, 24));
        Ui.spaceH(row, this, 14);
        LinearLayout texts = Ui.column(this);
        texts.addView(Ui.text(this, title, 16, Ui.INK, false));
        texts.addView(Ui.text(this, subtitle, 13, Ui.FAINT, false));
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.FAINT, 20));
        return row;
    }
}
