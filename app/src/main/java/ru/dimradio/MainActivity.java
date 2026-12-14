package ru.dimradio;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Экран: заголовок, станции, статус, внизу «Пауза» и «Выход». */
public class MainActivity extends Activity implements RadioService.Listener {
    private RadioGroup stationGroup;
    private TextView statusView;
    private TextView detailsView;
    private Button retryButton;
    private Button playButton;
    private List<String> shownStations = new ArrayList<>();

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
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(16), dp(20), dp(16));

        TextView title = text(28, Color.WHITE);
        title.setText("DIMRADIO");
        title.setTypeface(Typeface.DEFAULT_BOLD);
        column.addView(title, matchWrap());

        stationGroup = new RadioGroup(this);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(stationGroup);
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        fill.topMargin = dp(12);
        column.addView(scroll, fill);

        statusView = text(16, Color.parseColor("#4DA3FF"));
        column.addView(statusView, matchWrap());
        detailsView = text(12, Color.parseColor("#8A94A6"));
        column.addView(detailsView, matchWrap());

        retryButton = new Button(this);
        retryButton.setText("🔄 Обновить");
        retryButton.setOnClickListener(v -> startService(command(RadioService.ACTION_RELOAD)));
        column.addView(retryButton, matchWrap());

        LinearLayout buttons = new LinearLayout(this);
        playButton = new Button(this);
        playButton.setOnClickListener(v -> startService(command(RadioService.ACTION_TOGGLE)));
        buttons.addView(playButton, half());

        Button exitButton = new Button(this);
        exitButton.setText("✕ Выход");
        exitButton.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#CC3333")));
        exitButton.setOnClickListener(v -> startService(command(RadioService.ACTION_EXIT)));
        buttons.addView(exitButton, half());
        column.addView(buttons, matchWrap());

        // Обёртка учитывает системные панели (Android 15 рисует под ними)
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.addView(column);
        setContentView(root);
    }

    @Override
    public void onState(RadioService.State state) {
        if (!shownStations.equals(state.stations)) showStations(state.stations);
        for (int i = 0; i < stationGroup.getChildCount(); i++) {
            RadioButton button = (RadioButton) stationGroup.getChildAt(i);
            button.setChecked(button.getText().toString().equals(state.station));
        }
        statusView.setText(state.status);
        detailsView.setText(state.details);
        retryButton.setVisibility(state.loadFailed ? View.VISIBLE : View.GONE);
        playButton.setText(state.playing ? "⏸ Пауза" : "▶ Играть");
        playButton.setEnabled(state.station != null);
    }

    @Override
    public void onExit() {
        finishAndRemoveTask();
    }

    private void showStations(List<String> stations) {
        shownStations = new ArrayList<>(stations);
        stationGroup.removeAllViews();
        for (String name : stations) {
            RadioButton button = new RadioButton(this);
            button.setId(View.generateViewId());
            button.setText(name);
            button.setTextSize(20);
            button.setPadding(dp(8), dp(14), dp(8), dp(14));
            button.setOnClickListener(v -> startService(
                    command(RadioService.ACTION_STATION).putExtra(RadioService.EXTRA_STATION, name)));
            stationGroup.addView(button, matchWrap());
        }
    }

    private TextView text(int size, int color) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams half() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(64), 1f);
        params.setMargins(dp(4), dp(8), dp(4), 0);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
