package com.hayyan.sudavpn;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small programmatic UI helpers in the SudaVPN identity (Sudan flag colors on dark). */
final class Ui {
    static final int BG = Color.parseColor("#080E0A");
    static final int CARD = Color.parseColor("#101711");
    static final int CARD_BORDER = Color.parseColor("#2A3A2E");
    static final int RED = Color.parseColor("#D21034");
    static final int GREEN = Color.parseColor("#00963C");
    static final int GREEN_DARK = Color.parseColor("#007229");
    static final int WHITE = Color.WHITE;
    static final int MUTED = Color.parseColor("#B4BEB6");

    private Ui() {}

    static int dp(Activity a, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics()));
    }

    static ScrollView scroll(Activity a, LinearLayout content) {
        ScrollView s = new ScrollView(a);
        s.setBackgroundColor(BG);
        s.setFillViewport(true);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = dp(a, 20);
        content.setPadding(p, p, p, p);
        s.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    static LinearLayout card(Activity a) {
        LinearLayout l = column(a);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(a, 18));
        bg.setStroke(dp(a, 1), CARD_BORDER);
        l.setBackground(bg);
        int p = dp(a, 16);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 12);
        l.setLayoutParams(lp);
        return l;
    }

    static TextView text(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        t.setTextDirection(View.TEXT_DIRECTION_RTL);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static TextView centered(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = text(a, s, sp, color, bold);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    static Button button(Activity a, String s, int bgColor, int textColor) {
        Button b = new Button(a);
        b.setText(s);
        b.setTextSize(16);
        b.setTextColor(textColor);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(a, 14));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 54));
        lp.topMargin = dp(a, 12);
        b.setLayoutParams(lp);
        return b;
    }

    static void space(LinearLayout parent, Activity a, int heightDp) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(a, heightDp)));
        parent.addView(v);
    }
}
