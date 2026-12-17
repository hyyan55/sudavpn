package com.hayyan.sudavpn;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * SudaVPN design system (v0.3.0 light redesign, user order 2026-12-17:
 * "make it light and more polished, add country flags").
 * Clean light background, white surfaces with thin borders and very
 * light shadows, dark readable text, Sudan green for the primary
 * action / connected state, red for warnings only. No loud gradients,
 * no glows, no emoji; vector icons and real flag images only.
 * Spacing on an 8dp grid, one corner radius family, ripple press states.
 */
final class Ui {
    static final int BG = Color.parseColor("#F5F7F5");
    static final int SURFACE = Color.parseColor("#FFFFFF");
    static final int SURFACE_2 = Color.parseColor("#EDF1ED");
    static final int BORDER = Color.parseColor("#DFE6DF");
    static final int GREEN = Color.parseColor("#007A3D");
    static final int GREEN_DARK = Color.parseColor("#006633");
    static final int GREEN_TINT = Color.parseColor("#E2F2E8");
    static final int RED = Color.parseColor("#C8102E");
    static final int RED_TINT = Color.parseColor("#FBE9ED");
    static final int INK = Color.parseColor("#14201A");
    static final int MUTED = Color.parseColor("#55665B");
    static final int FAINT = Color.parseColor("#84948A");

    static final int CARD = SURFACE;
    static final int CARD_BORDER = BORDER;

    static final int NAV_HOME = 0;
    static final int NAV_SERVERS = 1;
    static final int NAV_PRICING = 2;
    static final int NAV_SETTINGS = 3;

    private Ui() {}

    static int dp(Activity a, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics()));
    }

    static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    static LinearLayout row(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /**
     * targetSdk 35 enforces edge-to-edge, so without this the top bar is
     * drawn under the status bar and covers the clock/network/battery
     * icons (user report 2026-12-17). Pad the root by the real system
     * insets on every screen; the light root background still fills
     * behind the bars and the theme keeps bar icons dark.
     */
    static void applySystemInsets(Activity a, View root) {
        View decor = a.getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0,
                    insets.getSystemWindowInsetBottom());
            return insets;
        });
        root.requestApplyInsets();
    }

    /** Full screen: top bar, scrolling content, optional bottom navigation. */
    static View screen(Activity a, String title, boolean showBack, int navTab,
                       LinearLayout content) {
        LinearLayout root = column(a);
        root.setBackgroundColor(BG);
        applySystemInsets(a, root);
        root.addView(topBar(a, title, showBack));

        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        int p = dp(a, 20);
        content.setPadding(p, dp(a, 8), p, dp(a, 24));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (navTab >= 0) root.addView(bottomNav(a, navTab));
        return root;
    }

    /**
     * Fixed-height screen without scrolling (home): content gets the
     * exact space between top bar and bottom navigation, so cards keep
     * wrap_content height and a flexible spacer absorbs extra room
     * instead of a card stretching (phone screenshot 2026-12-17).
     */
    static View screenFixed(Activity a, String title, int navTab,
                            LinearLayout content) {
        LinearLayout root = column(a);
        root.setBackgroundColor(BG);
        applySystemInsets(a, root);
        root.addView(topBar(a, title, false));
        int p = dp(a, 20);
        content.setPadding(p, dp(a, 4), p, dp(a, 12));
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        if (navTab >= 0) root.addView(bottomNav(a, navTab));
        return root;
    }

    static View topBar(Activity a, String title, boolean showBack) {
        LinearLayout bar = row(a);
        bar.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 10));
        if (showBack) {
            bar.addView(iconButton(a, R.drawable.ic_back, INK, v -> a.finish()));
            spaceH(bar, a, 8);
        } else {
            bar.addView(circularLogo(a, 38));
            spaceH(bar, a, 10);
        }
        TextView t = text(a, title, 19, INK, true);
        bar.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    /**
     * Approved globe identity in a clean circular frame with a thin
     * border, instead of the sharp black square the raw launcher icon
     * showed in the top bar (user report 2026-12-17). Artwork and
     * colors unchanged; only the containing shape is circular.
     */
    static View circularLogo(Activity a, int sizeDp) {
        ImageView logo = new ImageView(a);
        logo.setImageResource(R.mipmap.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.parseColor("#080E0A"));
        ring.setStroke(Math.max(1, dp(a, 1)), BORDER);
        logo.setBackground(ring);
        logo.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        logo.setClipToOutline(true);
        logo.setElevation(dp(a, 2));
        int s = dp(a, sizeDp);
        logo.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return logo;
    }

    static View bottomNav(Activity a, int selected) {
        LinearLayout nav = row(a);
        nav.setBackgroundColor(SURFACE);
        nav.setPadding(dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 10));
        View line = new View(a);
        line.setBackgroundColor(BORDER);
        LinearLayout wrap = column(a);
        wrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(a, 1))));
        wrap.addView(nav);

        String[] labels = {"الرئيسية", "السيرفرات", "الباقات", "الإعدادات"};
        int[] icons = {R.drawable.ic_home, R.drawable.ic_server,
                R.drawable.ic_tag, R.drawable.ic_settings};
        Class<?>[] targets = {MainActivity.class, ServersActivity.class,
                PricingActivity.class, SettingsActivity.class};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean active = idx == selected;
            LinearLayout item = column(a);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, dp(a, 6), 0, dp(a, 2));
            ImageView icon = new ImageView(a);
            icon.setImageResource(icons[idx]);
            icon.setColorFilter(active ? GREEN : FAINT);
            int s = dp(a, 24);
            item.addView(icon, new LinearLayout.LayoutParams(s, s));
            TextView label = text(a, labels[idx], 12, active ? GREEN : FAINT, active);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(a, 3);
            item.addView(label, lp);
            if (!active) {
                item.setBackground(ripple(a, Color.TRANSPARENT, 12));
                item.setOnClickListener(v -> {
                    Intent intent = new Intent(a, targets[idx]);
                    intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    a.startActivity(intent);
                    if (!(a instanceof MainActivity)) a.finish();
                });
            }
            nav.addView(item, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return wrap;
    }

    static GradientDrawable rounded(Activity a, int color, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(a, radiusDp));
        return bg;
    }

    static RippleDrawable ripple(Activity a, int bgColor, int radiusDp) {
        return new RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#1A007A3D")),
                rounded(a, bgColor, radiusDp), null);
    }

    static LinearLayout card(Activity a) {
        LinearLayout l = column(a);
        GradientDrawable bg = rounded(a, SURFACE, 16);
        bg.setStroke(Math.max(1, dp(a, 1)), BORDER);
        l.setBackground(bg);
        l.setElevation(dp(a, 2));
        int p = dp(a, 14);
        l.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 10);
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
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static TextView centered(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = text(a, s, sp, color, bold);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** Latin digits, fixed alignment for ping/speed values. */
    static TextView number(Activity a, String s, float sp, int color, boolean bold) {
        TextView t = text(a, s, sp, color, bold);
        t.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        t.setTextDirection(View.TEXT_DIRECTION_LTR);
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
        b.setBackground(ripple(a, bgColor, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 52));
        lp.topMargin = dp(a, 12);
        b.setLayoutParams(lp);
        return b;
    }

    static Button primaryButton(Activity a, String s) {
        return button(a, s, GREEN_DARK, Color.WHITE);
    }

    static Button secondaryButton(Activity a, String s) {
        return button(a, s, SURFACE_2, INK);
    }

    static ImageView icon(Activity a, int res, int tint, int sizeDp) {
        ImageView iv = new ImageView(a);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        int s = dp(a, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return iv;
    }

    static View iconButton(Activity a, int res, int tint, View.OnClickListener click) {
        ImageView iv = icon(a, res, tint, 24);
        int pad = dp(a, 8);
        iv.setPadding(pad, pad, pad, pad);
        int s = dp(a, 40);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setBackground(ripple(a, Color.TRANSPARENT, 20));
        iv.setOnClickListener(click);
        return iv;
    }

    /** Card background that shows whether it is the current source. */
    static RippleDrawable sourceCardBg(Activity a, boolean selected) {
        GradientDrawable bg = rounded(a, SURFACE, 16);
        bg.setStroke(dp(a, selected ? 2 : 1), selected ? GREEN : BORDER);
        return new RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#1A007A3D")), bg, null);
    }

    /** Small clean badge, e.g. a country code. */
    static TextView badge(Activity a, String s, int bgColor, int textColor) {
        TextView t = number(a, s, 12, textColor, true);
        t.setBackground(rounded(a, bgColor, 8));
        t.setPadding(dp(a, 8), dp(a, 3), dp(a, 8), dp(a, 3));
        return t;
    }

    static View divider(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(a, 1))));
        return v;
    }

    static void space(LinearLayout parent, Activity a, int heightDp) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(a, heightDp)));
        parent.addView(v);
    }

    static void spaceH(LinearLayout parent, Activity a, int widthDp) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(a, widthDp), 1));
        parent.addView(v);
    }
}
