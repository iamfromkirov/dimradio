package ru.dimradio;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Экран: шапка, список станций, внизу Prev / Play-Pause / Next и Refresh / Exit. */
public class MainActivity extends Activity implements RadioService.Listener {
    // Палитра
    private static final int BACKGROUND = 0xFF14171C;
    private static final int HEADER = 0xFF26374A;
    private static final int CARD = 0xFF1D222A;
    private static final int BUTTON = 0xFF272E38;
    private static final int SELECTED = 0xFF2C4156;
    private static final int ACCENT = 0xFF7FA7C9;
    private static final int TEXT = 0xFFE6E9ED;
    private static final int MUTED = 0xFF8D97A5;
    private static final int EXIT_TEXT = 0xFFD98C8C;
    private static final int HEART = 0xFFE05A5A;

    private LinearLayout stationList;
    private TextView statusView;
    private TextView detailsView;
    private ImageButton playButton;
    private View prevButton;
    private View nextButton;
    private List<String> shownStations = new ArrayList<>();
    private List<String> shownFavorites = new ArrayList<>();
    private String shownSelected;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        startForegroundService(command(RadioService.ACTION_START));
        RadioService.setListener(this);
    }

    @Override
    protected void onDestroy() {
        RadioService.setListener(null);
        super.onDestroy();
    }

    private Intent command(String action) {
        return new Intent(this, RadioService.class).setAction(action);
    }

    private void buildUi() {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(BACKGROUND);

        // ---------- шапка ----------
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable headerShape = shape(HEADER, 0);
        float r = dp(28);
        headerShape.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        header.setBackground(headerShape);

        TextView title = text(26, TEXT);
        title.setText("DIMRADIO");
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setLetterSpacing(0.18f);
        header.addView(title, matchWrap(0));
        statusView = text(15, ACCENT);
        header.addView(statusView, matchWrap(8));
        detailsView = text(12, MUTED);
        header.addView(detailsView, matchWrap(2));
        screen.addView(header, matchWrap(0));

        // ---------- окно со станциями ----------
        stationList = new LinearLayout(this);
        stationList.setOrientation(LinearLayout.VERTICAL);
        stationList.setPadding(dp(8), dp(8), dp(8), dp(8));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(stationList);
        scroll.setBackground(shape(CARD, 20));
        scroll.setClipToOutline(true);
        LinearLayout.LayoutParams listParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        listParams.setMargins(dp(16), dp(16), dp(16), 0);
        screen.addView(scroll, listParams);

        // ---------- управление ----------
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);

        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        prevButton = button("Prev", R.drawable.ic_prev, TEXT, RadioService.ACTION_PREV);
        transport.addView(prevButton, new LinearLayout.LayoutParams(0, dp(56), 1f));

        playButton = new ImageButton(this);
        GradientDrawable circle = shape(ACCENT, 0);
        circle.setShape(GradientDrawable.OVAL);
        playButton.setBackground(ripple(circle));
        playButton.setImageTintList(ColorStateList.valueOf(BACKGROUND));
        playButton.setScaleType(ImageView.ScaleType.FIT_CENTER);
        playButton.setPadding(dp(20), dp(20), dp(20), dp(20));
        playButton.setOnClickListener(v -> startService(command(RadioService.ACTION_TOGGLE)));
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(dp(80), dp(80));
        playParams.setMargins(dp(16), 0, dp(16), 0);
        transport.addView(playButton, playParams);

        nextButton = button("Next", R.drawable.ic_next, TEXT, RadioService.ACTION_NEXT);
        transport.addView(nextButton, new LinearLayout.LayoutParams(0, dp(56), 1f));
        controls.addView(transport, matchWrap(0));

        LinearLayout bottom = new LinearLayout(this);
        LinearLayout.LayoutParams refreshParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        refreshParams.rightMargin = dp(6);
        bottom.addView(button("Refresh", R.drawable.ic_refresh, TEXT,
                RadioService.ACTION_RELOAD), refreshParams);
        LinearLayout.LayoutParams exitParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        exitParams.leftMargin = dp(6);
        bottom.addView(button("Exit", R.drawable.ic_exit, EXIT_TEXT,
                RadioService.ACTION_EXIT), exitParams);
        controls.addView(bottom, matchWrap(16));
        screen.addView(controls, matchWrap(0));

        // Отступы под системные панели (Android 15 рисует приложение под ними)
        screen.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), 0,
                    insets.getSystemWindowInsetRight(), 0);
            header.setPadding(dp(20), insets.getSystemWindowInsetTop() + dp(18), dp(20), dp(18));
            controls.setPadding(dp(16), dp(20), dp(16),
                    insets.getSystemWindowInsetBottom() + dp(16));
            return insets;
        });
        header.setPadding(dp(20), dp(18), dp(20), dp(18));
        controls.setPadding(dp(16), dp(20), dp(16), dp(16));
        setContentView(screen);
    }

    /** Кнопка с закруглёнными краями: значок и подпись. */
    private View button(String label, int icon, int color, String action) {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER);
        view.setBackground(ripple(shape(BUTTON, 18)));
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> startService(command(action)));

        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(color));
        view.addView(image, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView caption = new TextView(this);
        caption.setText(label);
        caption.setTextSize(15);
        caption.setTextColor(color);
        caption.setPadding(dp(6), 0, 0, 0);
        view.addView(caption);
        return view;
    }

    @Override
    public void onState(RadioService.State state) {
        boolean listChanged = !shownStations.equals(state.stations)
                || !shownFavorites.equals(state.favorites);
        boolean selectionChanged = state.station != null && !state.station.equals(shownSelected);
        if (listChanged) showStations(state.stations, state.favorites);
        shownSelected = state.station;

        for (int i = 0; i < stationList.getChildCount(); i++) {
            LinearLayout row = (LinearLayout) stationList.getChildAt(i);
            TextView name = (TextView) row.getChildAt(1);
            boolean selected = name.getText().toString().equals(state.station);
            row.setBackground(ripple(shape(selected ? SELECTED : Color.TRANSPARENT, 14)));
            name.setTextColor(selected ? Color.WHITE : TEXT);
            // при Prev/Next подкручиваем список к выбранной станции
            if (selected && (selectionChanged || listChanged)) {
                row.post(() -> row.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, row.getWidth(), row.getHeight())));
            }
        }

        statusView.setText(state.status);
        detailsView.setText(state.details);
        playButton.setImageResource(state.playing ? R.drawable.ic_pause : R.drawable.ic_play);
        playButton.setContentDescription("Play/Pause");
        boolean ready = state.station != null;
        for (View view : new View[]{prevButton, playButton, nextButton}) {
            view.setEnabled(ready);
            view.setAlpha(ready ? 1f : 0.4f);
        }
    }

    @Override
    public void onExit() {
        finishAndRemoveTask();
    }

    private void showStations(List<String> stations, List<String> favorites) {
        shownStations = new ArrayList<>(stations);
        shownFavorites = new ArrayList<>(favorites);
        stationList.removeAllViews();
        for (String name : stations) {
            boolean favorite = favorites.contains(name);

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> startService(
                    command(RadioService.ACTION_STATION).putExtra(RadioService.EXTRA_STATION, name)));

            ImageView heart = new ImageView(this);
            heart.setImageResource(favorite ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
            heart.setImageTintList(ColorStateList.valueOf(favorite ? HEART : MUTED));
            heart.setPadding(dp(12), dp(14), dp(8), dp(14));
            heart.setContentDescription("Избранное");
            heart.setOnClickListener(v -> startService(
                    command(RadioService.ACTION_FAVORITE).putExtra(RadioService.EXTRA_STATION, name)));
            row.addView(heart, new LinearLayout.LayoutParams(dp(52), dp(52)));

            TextView label = new TextView(this);
            label.setText(name);
            label.setTextSize(18);
            label.setTextColor(TEXT);
            label.setPadding(dp(4), dp(16), dp(16), dp(16));
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            stationList.addView(row, matchWrap(2));
        }
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private RippleDrawable ripple(GradientDrawable content) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setShape(content.getShape() == GradientDrawable.OVAL
                ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        mask.setCornerRadius(dp(16));
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask);
    }

    private TextView text(int size, int color) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    private LinearLayout.LayoutParams matchWrap(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
