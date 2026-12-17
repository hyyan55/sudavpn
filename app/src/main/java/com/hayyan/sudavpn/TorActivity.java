package com.hayyan.sudavpn;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * «Tor المجاني» section (v0.5.0): choose the Tor exit country.
 * The exit is pinned with ExitNodes {cc} + StrictNodes 1 and the
 * real exit IP country is verified after connecting; if the chosen
 * country is unavailable the connection fails explicitly and the
 * app never switches country silently. Tor access is free and is
 * never sold.
 */
public class TorActivity extends Activity {
    private LinearLayout listContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "Tor المجاني", 24, Ui.INK, true));
        Ui.space(root, this, 4);
        root.addView(Ui.text(this,
                "شبكة Tor المدمجة في التطبيق: اتصالك يمر عبر ثلاث محطات "
                        + "متطوعة ويخرج من الدولة التي تختارها. مجاني دائماً، "
                        + "ولا يُباع أبداً.",
                14, Ui.MUTED, false));
        Ui.space(root, this, 8);
        root.addView(Ui.text(this,
                "تنبيه: Tor أبطأ من VPN العادي، والمكالمات الصوتية والمرئية "
                        + "لن تعمل (UDP يُسقط لمنع التسريب)، وبعض المواقع تحجب "
                        + "مخارج Tor أو تطلب تحققاً إضافياً.",
                13.5f, Ui.RED, true));
        Ui.space(root, this, 6);
        root.addView(Ui.text(this,
                "دولة الخروج مثبّتة: إن لم تتوفر محطة خروج في الدولة "
                        + "المختارة سيفشل الاتصال صراحة ولن نبدّل الدولة دون علمك، "
                        + "وبعد الاتصال يتحقق التطبيق من دولة IP الفعلية.",
                13.5f, Ui.MUTED, false));
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Ui.space(root, this, 6);
            root.addView(Ui.text(this,
                    "جهازك أقدم من Android 10: قد لا يعمل محرك نفق Tor عليه، "
                            + "وسيظهر فشل صريح إن حدث ذلك.",
                    13.5f, Ui.RED, true));
        }

        Ui.space(root, this, 14);
        root.addView(Ui.text(this, "دولة الخروج", 16, Ui.INK, true));
        listContainer = Ui.column(this);
        root.addView(listContainer);
        renderList();

        Button use = Ui.primaryButton(this, "استخدام Tor المجاني");
        use.setOnClickListener(v -> {
            ConnectionSource.set(this, ConnectionSource.TOR);
            finish();
        });
        root.addView(use);

        setContentView(Ui.screen(this, "Tor المجاني", true, Ui.NAV_SERVERS, root));
    }

    private void renderList() {
        listContainer.removeAllViews();
        String selected = TorSessionManager.selectedCode(this);
        for (String[] country : TorConfig.COUNTRIES) {
            String code = country[0];
            boolean isSelected = code.equalsIgnoreCase(selected);
            LinearLayout card = Ui.card(this);
            card.setBackground(Ui.sourceCardBg(this, isSelected));
            LinearLayout row = Ui.row(this);
            LinearLayout flagSlot = Ui.column(this);
            flagSlot.setGravity(Gravity.CENTER);
            flagSlot.setLayoutParams(new LinearLayout.LayoutParams(
                    Ui.dp(this, 56), ViewGroup.LayoutParams.WRAP_CONTENT));
            flagSlot.addView(FlagLoader.flagView(this, code, 52));
            row.addView(flagSlot);
            Ui.spaceH(row, this, 12);
            LinearLayout texts = Ui.column(this);
            LinearLayout titleRow = Ui.row(this);
            TextView title = Ui.text(this, country[1], 15.5f, Ui.INK, true);
            title.setSingleLine(true);
            titleRow.addView(title, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Ui.spaceH(titleRow, this, 6);
            titleRow.addView(Ui.badge(this, code, Ui.SURFACE_2, Ui.MUTED));
            if (isSelected) {
                Ui.spaceH(titleRow, this, 6);
                titleRow.addView(Ui.badge(this, "المختارة",
                        Ui.GREEN_TINT, Ui.GREEN));
            }
            texts.addView(titleRow);
            texts.addView(Ui.text(this,
                    "مخرج Tor من " + country[1] + " فقط",
                    12.5f, Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (isSelected) {
                row.addView(Ui.icon(this, R.drawable.ic_check, Ui.GREEN, 24));
            }
            card.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            card.setOnClickListener(v -> {
                TorSessionManager.setSelectedCode(this, code);
                ConnectionSource.set(this, ConnectionSource.TOR);
                renderList();
            });
            listContainer.addView(card);
        }
    }
}
