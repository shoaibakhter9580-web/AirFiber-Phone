package org.airfiber.phone;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.TextView;

abstract class PhoneActivity extends Activity {
    private static final int LIGHT = 0xfff1f8f5;
    private static final int DARK = 0xff102220;
    boolean dark;
    int background;
    int surface;
    int ink;
    int secondary;
    int accent;
    int soft;
    final int red = 0xffc63847;

    LinearLayout screen() {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? DARK : LIGHT;
        surface = dark ? 0xff1a302d : Color.WHITE;
        ink = dark ? 0xffe3f3ef : 0xff142e2a;
        secondary = dark ? 0xffa4bdb6 : 0xff4a645e;
        accent = dark ? 0xff8fe0d0 : 0xff14695f;
        soft = dark ? 0xff284c44 : 0xffdcf1e9;
        LinearLayout root = column();
        root.setBackgroundColor(background);
        root.setFocusableInTouchMode(true);
        root.setPadding(dp(18), 0, dp(18), 0);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                root.setPadding(dp(18) + bars.left, bars.top, dp(18) + bars.right, bars.bottom);
                return insets;
            });
        }
        setContentView(root);
        return root;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    TextView text(CharSequence value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL);
        return text;
    }

    TextView action(String label, int fill, int color, Runnable click) {
        TextView control = text(label, 15, color);
        control.setGravity(Gravity.CENTER);
        control.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        control.setMinHeight(dp(48));
        control.setPadding(dp(12), dp(8), dp(12), dp(8));
        control.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x227abcad), shape(fill, 18), null));
        control.setOnClickListener((view) -> click.run());
        control.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        return control;
    }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    void heading(LinearLayout parent, String value) {
        TextView label = text(value, 18, ink);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setPadding(0, dp(20), 0, dp(10));
        parent.addView(label);
    }

    void space(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void weighted(LinearLayout row, View child) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMargins(dp(3), dp(3), dp(3), dp(3));
        row.addView(child, params);
    }
}
