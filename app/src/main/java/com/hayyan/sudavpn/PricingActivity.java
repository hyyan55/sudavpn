package com.hayyan.sudavpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class PricingActivity extends Activity {

    private static final class Plan {
        final String name;
        final String price;
        final String detail;
        final String badge;
        final boolean highlight;

        Plan(String name, String price, String detail, String badge, boolean highlight) {
            this.name = name;
            this.price = price;
            this.detail = detail;
            this.badge = badge;
            this.highlight = highlight;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.centered(this, "باقات SudaVPN", 28, Ui.WHITE, true));
        Ui.space(root, this, 6);
        root.addView(Ui.centered(this,
                "المدفوع: بيانات غير محدودة، سيرفرات ودول كتيرة، بدون إعلانات",
                15, Ui.MUTED, false));

        // Free tier
        LinearLayout free = Ui.card(this);
        free.addView(Ui.text(this, "المجاني", 20, Ui.WHITE, true));
        free.addView(Ui.text(this, "0 جنيه", 26, Ui.GREEN, true));
        free.addView(Ui.text(this,
                "100MB كل يوم تتجدد يومياً، و+30MB لكل إعلان تشاهده (حتى 10 إعلانات يومياً)",
                15, Ui.MUTED, false));
        root.addView(free);

        Plan[] plans = {
                new Plan("شهر واحد", "5,000 جنيه", "بيانات غير محدودة لشهر كامل", null, false),
                new Plan("3 شهور", "12,000 جنيه", "يعني 4,000 شهرياً، وفّر 3,000", "خصم 20٪", false),
                new Plan("6 شهور", "21,000 جنيه", "يعني 3,500 شهرياً، وفّر 9,000", "خصم 30٪", false),
                new Plan("سنة كاملة", "36,000 جنيه", "يعني 3,000 شهرياً، وفّر 24,000", "خصم 40٪ — الأكثر توفيراً", true),
        };

        for (Plan plan : plans) {
            LinearLayout card = Ui.card(this);
            if (plan.highlight) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Ui.CARD);
                bg.setCornerRadius(Ui.dp(this, 18));
                bg.setStroke(Ui.dp(this, 2), Ui.GREEN);
                card.setBackground(bg);
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
            TextView title = Ui.text(this, plan.name, 20, Ui.WHITE, true);
            row.addView(title, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (plan.badge != null) {
                TextView badge = Ui.text(this, plan.badge, 13, Ui.WHITE, true);
                GradientDrawable badgeBg = new GradientDrawable();
                badgeBg.setColor(plan.highlight ? Ui.RED : Ui.GREEN_DARK);
                badgeBg.setCornerRadius(Ui.dp(this, 10));
                badge.setBackground(badgeBg);
                badge.setPadding(Ui.dp(this, 10), Ui.dp(this, 2), Ui.dp(this, 10), Ui.dp(this, 2));
                row.addView(badge);
            }
            card.addView(row);
            card.addView(Ui.text(this, plan.price, 28, Ui.WHITE, true));
            card.addView(Ui.text(this, plan.detail, 15, Ui.MUTED, false));
            Button activate = Ui.button(this, "تفعيل الباقة", Ui.GREEN_DARK, Ui.WHITE);
            activate.setOnClickListener(v -> showActivationInfo());
            card.addView(activate);
            root.addView(card);
        }

        Ui.space(root, this, 14);
        root.addView(Ui.centered(this,
                "سيرفرات SudaVPN لم تُطلق بعد، والتفعيل المدفوع يبدأ مع إطلاقها",
                13, Ui.MUTED, false));

        setContentView(Ui.scroll(this, root));
    }

    private void showActivationInfo() {
        new AlertDialog.Builder(this)
                .setTitle("التفعيل قريباً")
                .setMessage("تفعيل الباقات المدفوعة يبدأ مع إطلاق سيرفرات SudaVPN. "
                        + "في هذه النسخة التجريبية يمكنك استخدام الحصة المجانية اليومية "
                        + "والاتصال بإعداد WireGuard الخاص بك.")
                .setPositiveButton("فهمت", null)
                .show();
    }
}
