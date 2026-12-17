package com.hayyan.sudavpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

public class PricingActivity extends Activity {

    private static final class Plan {
        final String name;
        final String price;
        final String detail;
        final String badge;

        Plan(String name, String price, String detail, String badge) {
            this.name = name;
            this.price = price;
            this.detail = detail;
            this.badge = badge;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "الباقات", 24, Ui.WHITE, true));
        Ui.space(root, this, 4);
        root.addView(Ui.text(this,
                "المدفوع: بيانات غير محدودة على سيرفرات SudaVPN، دول كثيرة، بدون إعلانات.",
                14, Ui.MUTED, false));
        Ui.space(root, this, 16);

        // Free tier summary
        LinearLayout free = Ui.card(this);
        LinearLayout freeRow = Ui.row(this);
        freeRow.addView(Ui.icon(this, R.drawable.ic_globe, Ui.GREEN, 26));
        Ui.spaceH(freeRow, this, 12);
        LinearLayout freeTexts = Ui.column(this);
        freeTexts.addView(Ui.text(this, "المجاني", 16, Ui.WHITE, true));
        freeTexts.addView(Ui.text(this,
                "سيرفرات VPN Gate بدون حد بيانات، وحصة 100MB يومياً "
                        + "على إعدادك الخاص مع +30MB لكل إعلان مكتمل",
                13, Ui.MUTED, false));
        freeRow.addView(freeTexts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        free.addView(freeRow);
        root.addView(free);

        Ui.space(root, this, 20);
        root.addView(Ui.text(this, "باقات SudaVPN المدفوعة", 13, Ui.FAINT, true));

        Plan[] plans = {
                new Plan("شهر واحد", "5,000", "بيانات غير محدودة لشهر كامل", null),
                new Plan("3 شهور", "12,000", "4,000 شهرياً، توفير 3,000", "خصم 20%"),
                new Plan("6 شهور", "21,000", "3,500 شهرياً، توفير 9,000", "خصم 30%"),
                new Plan("سنة كاملة", "36,000", "3,000 شهرياً، توفير 24,000", "خصم 40%"),
        };
        for (int i = 0; i < plans.length; i++) {
            root.addView(planRow(plans[i], i == 0));
        }

        Ui.space(root, this, 20);
        root.addView(Ui.text(this,
                "سيرفرات SudaVPN لم تُطلق بعد، والتفعيل المدفوع يبدأ مع إطلاقها. "
                        + "الدفع سيكون عبر بنكك / ساهل / ماي كاشي.",
                13, Ui.FAINT, false));

        setContentView(Ui.screen(this, "الباقات", false, Ui.NAV_PRICING, root));
    }

    private View planRow(Plan plan, boolean first) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16));
        row.setBackground(Ui.ripple(this, Color.TRANSPARENT, 12));
        row.setOnClickListener(v -> showActivationInfo());

        LinearLayout texts = Ui.column(this);
        LinearLayout titleRow = Ui.row(this);
        titleRow.addView(Ui.text(this, plan.name, 16, Ui.WHITE, true));
        if (plan.badge != null) {
            Ui.spaceH(titleRow, this, 8);
            titleRow.addView(Ui.badge(this, plan.badge, Ui.GREEN_TINT, Ui.GREEN));
        }
        texts.addView(titleRow);
        texts.addView(Ui.text(this, plan.detail, 13, Ui.MUTED, false));
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout priceCol = Ui.column(this);
        TextView price = Ui.number(this, plan.price, 20, Ui.WHITE, true);
        priceCol.addView(price);
        TextView currency = Ui.text(this, "جنيه", 12, Ui.FAINT, false);
        currency.setGravity(android.view.Gravity.CENTER);
        priceCol.addView(currency);
        row.addView(priceCol);

        LinearLayout wrap = Ui.column(this);
        if (!first) wrap.addView(Ui.divider(this));
        wrap.addView(row);
        return wrap;
    }

    private void showActivationInfo() {
        new AlertDialog.Builder(this)
                .setTitle("التفعيل قريباً")
                .setMessage("تفعيل الباقات المدفوعة يبدأ مع إطلاق سيرفرات SudaVPN. "
                        + "حتى ذلك الحين يمكنك استخدام سيرفرات VPN Gate المجانية "
                        + "وحصتك اليومية على إعدادك الخاص.")
                .setPositiveButton("حسناً", null)
                .show();
    }
}
