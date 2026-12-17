package com.hayyan.sudavpn;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class ImportActivity extends Activity {
    private EditText configInput;
    private TextView errorText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = Ui.column(this);

        root.addView(Ui.text(this, "إعداد WireGuard الخاص", 24, Ui.INK, true));
        Ui.space(root, this, 6);
        root.addView(Ui.text(this,
                "الصق نص إعداد WireGuard الخاص بك كاملاً. سيتم التحقق منه فعلياً قبل الحفظ، ويُحفظ محلياً على جهازك فقط.",
                15, Ui.MUTED, false));

        Ui.space(root, this, 14);
        configInput = new EditText(this);
        configInput.setHint("[Interface]\nPrivateKey = ...\nAddress = ...\n\n[Peer]\nPublicKey = ...\nEndpoint = ...");
        configInput.setHintTextColor(Ui.MUTED);
        configInput.setTextColor(Ui.INK);
        configInput.setTextSize(13);
        configInput.setTypeface(Typeface.MONOSPACE);
        configInput.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        configInput.setTextDirection(View.TEXT_DIRECTION_LTR);
        configInput.setGravity(Gravity.TOP | Gravity.START);
        configInput.setMinLines(10);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(Ui.CARD);
        inputBg.setCornerRadius(Ui.dp(this, 14));
        inputBg.setStroke(Ui.dp(this, 1), Ui.CARD_BORDER);
        configInput.setBackground(inputBg);
        int p = Ui.dp(this, 14);
        configInput.setPadding(p, p, p, p);
        configInput.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 280)));
        String saved = ConfigStore.savedText(this);
        if (saved != null) configInput.setText(saved);
        root.addView(configInput);

        errorText = Ui.text(this, "", 15, Ui.RED, true);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = Ui.dp(this, 10);
        errorText.setLayoutParams(errLp);
        errorText.setVisibility(View.GONE);
        root.addView(errorText);

        Button pasteButton = Ui.secondaryButton(this, "لصق من الحافظة");
        pasteButton.setOnClickListener(v -> pasteFromClipboard());
        root.addView(pasteButton);

        Button saveButton = Ui.primaryButton(this, "تحقق واحفظ");
        saveButton.setOnClickListener(v -> saveConfig());
        root.addView(saveButton);

        if (ConfigStore.hasConfig(this)) {
            Button deleteButton = Ui.button(this, "حذف الإعداد المحفوظ", Ui.RED_TINT, Ui.RED);
            deleteButton.setOnClickListener(v -> {
                if (VpnSessionManager.get(this).isConnected()) {
                    VpnSessionManager.get(this).disconnect(false);
                }
                ConfigStore.delete(this);
                configInput.setText("");
                Toast.makeText(this, "تم حذف الإعداد", Toast.LENGTH_SHORT).show();
                finish();
            });
            root.addView(deleteButton);
        }

        setContentView(Ui.screen(this, "إعداد WireGuard", true, -1, root));
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData clip = cm != null ? cm.getPrimaryClip() : null;
        if (clip != null && clip.getItemCount() > 0) {
            CharSequence text = clip.getItemAt(0).coerceToText(this);
            if (text != null && text.length() > 0) {
                configInput.setText(text);
                errorText.setVisibility(View.GONE);
                return;
            }
        }
        Toast.makeText(this, "الحافظة فارغة", Toast.LENGTH_SHORT).show();
    }

    private void saveConfig() {
        String text = configInput.getText().toString();
        try {
            // Real validation with the WireGuard parser before saving.
            ConfigStore.parseAndValidate(text);
        } catch (Exception e) {
            errorText.setText(e.getMessage());
            errorText.setVisibility(View.VISIBLE);
            return;
        }
        errorText.setVisibility(View.GONE);
        ConfigStore.save(this, text.trim());
        ConnectionSource.set(this, ConnectionSource.OWN);
        Toast.makeText(this, "تم حفظ الإعداد بنجاح", Toast.LENGTH_SHORT).show();
        finish();
    }
}
