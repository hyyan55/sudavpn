package com.hayyan.sudavpn;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;

/**
 * Prominent disclosure shown before the first VPN connection, in addition
 * to Android's own VpnService consent dialog.
 */
public class DisclosureActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "قبل أول اتصال", 26, Ui.WHITE, true));
        Ui.space(root, this, 10);

        root.addView(Ui.text(this, "ماذا يفعل SudaVPN؟", 18, Ui.GREEN, true));
        root.addView(Ui.text(this,
                "ينشئ التطبيق نفقاً مشفراً (WireGuard) بين جهازك والسيرفر الذي تتصل به، "
                        + "فيمر اتصالك عبر ذلك السيرفر وترى المواقع عنوان IP الخاص بالسيرفر بدل عنوانك الحقيقي. "
                        + "التطبيق نفسه مستثنى من النفق، فلا تمر حركته عبر السيرفر ولا تُحسب من حصتك.",
                16, Ui.WHITE, false));
        Ui.space(root, this, 14);

        root.addView(Ui.text(this, "ما البيانات التي يراها مشغّل السيرفر؟", 18, Ui.GREEN, true));
        root.addView(Ui.text(this,
                "مشغّل السيرفر الذي تتصل به (صاحب الإعداد الذي استوردته) يمكنه رؤية عنوان IP الحقيقي لجهازك، "
                        + "ووقت الاتصال وحجم البيانات، والعناوين التي تتصل بها عبر النفق. "
                        + "المحتوى المشفر أصلاً (مثل HTTPS) يبقى مشفراً ولا يراه المشغّل. "
                        + "استخدم فقط إعدادات من جهة تثق بها.",
                16, Ui.WHITE, false));
        Ui.space(root, this, 14);

        root.addView(Ui.text(this, "في هذه النسخة التجريبية", 18, Ui.GREEN, true));
        root.addView(Ui.text(this,
                "سيرفرات SudaVPN لم تُطلق بعد، والاتصال يكون بإعدادك الخاص فقط. "
                        + "حصتك المجانية (100MB يومياً +30MB لكل إعلان مكتمل) تُحسب محلياً على جهازك في هذه النسخة، "
                        + "وإعدادك المحفوظ يبقى على جهازك ولا يُرسل لأي جهة.",
                16, Ui.WHITE, false));
        Ui.space(root, this, 14);

        root.addView(Ui.text(this,
                "بعد موافقتك هنا سيعرض أندرويد نافذة موافقته الخاصة على إنشاء اتصال VPN.",
                15, Ui.MUTED, false));

        Button accept = Ui.button(this, "فهمت وأوافق، تابع الاتصال", Ui.GREEN_DARK, Ui.WHITE);
        accept.setOnClickListener(v -> {
            ConfigStore.setDisclosureAccepted(this, true);
            setResult(RESULT_OK);
            finish();
        });
        root.addView(accept);

        Button decline = Ui.button(this, "إلغاء", Ui.CARD_BORDER, Ui.WHITE);
        decline.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        root.addView(decline);

        setContentView(Ui.scroll(this, root));
    }
}
