package ru.dimradio;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Два окна: DIMRADIO и DIMAUDIO. Переключаются свайпом по шапке:
 * влево — DIMAUDIO, вправо — DIMRADIO.
 */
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

    private static final int PAGE_RADIO = 0;
    private static final int PAGE_AUDIO = 1;

    /** Шапка окна: название, две строки статуса и точки-индикатор страницы. */
    private final class Header {
        final LinearLayout view = new LinearLayout(MainActivity.this);
        final TextView status;
        final TextView details;

        Header(String name, int activePage, int ellipsize) {
            view.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable shape = shape(HEADER, 0);
            float r = dp(28);
            shape.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
            view.setBackground(shape);
            view.setOnTouchListener(swipe);

            TextView title = text(26, TEXT);
            title.setText(name);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setLetterSpacing(0.18f);
            view.addView(title, matchWrap(0));

            status = text(15, ACCENT);
            status.setSingleLine(true);
            status.setEllipsize(ellipsize == 0 ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.MIDDLE);
            view.addView(status, matchWrap(8));

            details = text(12, MUTED);
            details.setSingleLine(true);
            details.setEllipsize(TextUtils.TruncateAt.END);
            view.addView(details, matchWrap(2));

            LinearLayout dots = new LinearLayout(MainActivity.this);
            dots.setGravity(Gravity.CENTER);
            for (int i = 0; i < 2; i++) {
                View dot = new View(MainActivity.this);
                GradientDrawable circle = shape(i == activePage ? ACCENT : 0x553E5368, 0);
                circle.setShape(GradientDrawable.OVAL);
                dot.setBackground(circle);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(7), dp(7));
                p.setMargins(dp(3), 0, dp(3), 0);
                dots.addView(dot, p);
            }
            view.addView(dots, matchWrap(10));
        }
    }

    private final File root = Environment.getExternalStorageDirectory();

    private FrameLayout rootView;
    private View radioScreen;
    private View audioScreen;
    private Header radioHeader;
    private Header audioHeader;
    private LinearLayout radioControls;
    private LinearLayout audioControls;
    private int insetLeft, insetTop, insetRight, insetBottom;
    private int page = PAGE_RADIO;
    private boolean animating;

    // радио
    private LinearLayout stationList;
    private ImageButton radioPlay;
    private View radioPrev;
    private View radioNext;
    private List<String> shownStations = new ArrayList<>();
    private List<String> shownFavorites = new ArrayList<>();
    private String shownSelected;

    // аудио
    private LinearLayout audioList;
    private ScrollView audioScroll;
    private TextView pathView;
    private ImageButton audioPlay;
    private View audioPrev;
    private View audioNext;
    private View audioRewind;
    private View audioForward;
    private File browseDir;
    private String followedDir; // папка, где сейчас играет файл: за ней список следует сам
    private String highlighted; // какой файл сейчас подсвечен в списке

    private final View.OnTouchListener swipe = new View.OnTouchListener() {
        private float downX;
        private float downY;

        @Override
        public boolean onTouch(View v, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    break;
                case MotionEvent.ACTION_UP:
                    float dx = event.getRawX() - downX;
                    float dy = event.getRawY() - downY;
                    if (Math.abs(dx) > dp(60) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        showPage(dx < 0 ? PAGE_AUDIO : PAGE_RADIO);
                    }
                    break;
                default:
                    break;
            }
            return true;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        page = RadioService.state.mode; // после пересоздания окна остаёмся на своей вкладке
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
    protected void onResume() {
        super.onResume();
        // вернулись из настроек, где могли выдать доступ к файлам
        if (page == PAGE_AUDIO && browseDir != null) showDir(browseDir);
    }

    @Override
    protected void onDestroy() {
        RadioService.setListener(null);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (page == PAGE_AUDIO && browseDir != null && !browseDir.equals(root)
                && browseDir.getParentFile() != null) {
            showDir(browseDir.getParentFile());
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (browseDir != null) showDir(browseDir);
    }

    private Intent command(String action) {
        return new Intent(this, RadioService.class).setAction(action);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("dimradio", MODE_PRIVATE);
    }

    // ================= каркас =================

    private void buildUi() {
        rootView = new FrameLayout(this);
        rootView.setBackgroundColor(BACKGROUND);
        radioScreen = buildRadioScreen();
        audioScreen = buildAudioScreen();
        rootView.addView(radioScreen, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootView.addView(audioScreen, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        (page == PAGE_AUDIO ? radioScreen : audioScreen).setVisibility(View.GONE);

        // Отступы под системные панели (Android 15 рисует приложение под ними)
        rootView.setOnApplyWindowInsetsListener((v, insets) -> {
            insetLeft = insets.getSystemWindowInsetLeft();
            insetTop = insets.getSystemWindowInsetTop();
            insetRight = insets.getSystemWindowInsetRight();
            insetBottom = insets.getSystemWindowInsetBottom();
            applyInsets();
            return insets;
        });
        applyInsets();
        setContentView(rootView);

        // Последняя папка: где остановились в прошлый раз, иначе папка последнего файла
        String lastFile = prefs().getString("audio_file", null);
        File lastFileDir = lastFile == null ? null : new File(lastFile).getParentFile();
        followedDir = lastFileDir == null ? null : lastFileDir.getPath();
        File start = null;
        String savedDir = prefs().getString("audio_dir", null);
        if (savedDir != null && new File(savedDir).isDirectory()) start = new File(savedDir);
        else if (lastFileDir != null && lastFileDir.isDirectory()) start = lastFileDir;
        showDir(start != null ? start : root);
    }

    private void applyInsets() {
        radioScreen.setPadding(insetLeft, 0, insetRight, 0);
        audioScreen.setPadding(insetLeft, 0, insetRight, 0);
        for (Header header : new Header[]{radioHeader, audioHeader}) {
            header.view.setPadding(dp(20), insetTop + dp(18), dp(20), dp(18));
        }
        for (LinearLayout controls : new LinearLayout[]{radioControls, audioControls}) {
            controls.setPadding(dp(16), dp(20), dp(16), insetBottom + dp(16));
        }
    }

    private void showPage(int target) {
        if (target == page || animating) return;
        View from = page == PAGE_RADIO ? radioScreen : audioScreen;
        View to = target == PAGE_RADIO ? radioScreen : audioScreen;
        int direction = target > page ? 1 : -1;
        int width = rootView.getWidth();

        animating = true;
        to.setTranslationX(direction * width);
        to.setVisibility(View.VISIBLE);
        to.animate().translationX(0).setDuration(220).withEndAction(() -> animating = false);
        from.animate().translationX(-direction * width).setDuration(220).withEndAction(() -> {
            from.setVisibility(View.GONE);
            from.setTranslationX(0);
        });
        page = target;

        // Сервис останавливает воспроизведение и переключает уведомление
        startService(command(RadioService.ACTION_MODE).putExtra(RadioService.EXTRA_MODE, target));
        if (target == PAGE_AUDIO && browseDir != null) showDir(browseDir);
    }

    // ================= окно DIMRADIO =================

    private View buildRadioScreen() {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);

        radioHeader = new Header("DIMRADIO", PAGE_RADIO, 0);
        screen.addView(radioHeader.view, matchWrap(0));

        stationList = new LinearLayout(this);
        stationList.setOrientation(LinearLayout.VERTICAL);
        stationList.setPadding(dp(8), dp(8), dp(8), dp(8));
        ScrollView stationScroll = new ScrollView(this);
        stationScroll.addView(stationList);
        screen.addView(card(stationScroll), listParams());

        radioControls = new LinearLayout(this);
        radioControls.setOrientation(LinearLayout.VERTICAL);

        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        radioPrev = button("Prev", R.drawable.ic_prev, TEXT,
                () -> startService(command(RadioService.ACTION_PREV)));
        transport.addView(radioPrev, new LinearLayout.LayoutParams(0, dp(56), 1f));
        radioPlay = circleButton();
        transport.addView(radioPlay, playParams());
        radioNext = button("Next", R.drawable.ic_next, TEXT,
                () -> startService(command(RadioService.ACTION_NEXT)));
        transport.addView(radioNext, new LinearLayout.LayoutParams(0, dp(56), 1f));
        radioControls.addView(transport, matchWrap(0));

        radioControls.addView(pair(
                button("Refresh", R.drawable.ic_refresh, TEXT,
                        () -> startService(command(RadioService.ACTION_RELOAD))),
                button("Exit", R.drawable.ic_exit, EXIT_TEXT,
                        () -> startService(command(RadioService.ACTION_EXIT)))), matchWrap(16));
        screen.addView(radioControls, matchWrap(0));
        return screen;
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

    // ================= окно DIMAUDIO =================

    private View buildAudioScreen() {
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);

        audioHeader = new Header("DIMAUDIO", PAGE_AUDIO, 1);
        screen.addView(audioHeader.view, matchWrap(0));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        pathView = new TextView(this);
        pathView.setTextSize(12);
        pathView.setTextColor(MUTED);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathView.setPadding(dp(16), dp(12), dp(16), dp(4));
        body.addView(pathView, matchWrap(0));

        audioList = new LinearLayout(this);
        audioList.setOrientation(LinearLayout.VERTICAL);
        audioList.setPadding(dp(8), dp(4), dp(8), dp(8));
        audioScroll = new ScrollView(this);
        audioScroll.addView(audioList);
        body.addView(audioScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        screen.addView(card(body), listParams());

        audioControls = new LinearLayout(this);
        audioControls.setOrientation(LinearLayout.VERTICAL);

        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        audioPrev = button("Prev", R.drawable.ic_prev, TEXT,
                () -> startService(command(RadioService.ACTION_PREV)));
        transport.addView(audioPrev, new LinearLayout.LayoutParams(0, dp(56), 1f));
        audioPlay = circleButton();
        transport.addView(audioPlay, playParams());
        audioNext = button("Next", R.drawable.ic_next, TEXT,
                () -> startService(command(RadioService.ACTION_NEXT)));
        transport.addView(audioNext, new LinearLayout.LayoutParams(0, dp(56), 1f));
        audioControls.addView(transport, matchWrap(0));

        audioRewind = button("-30 sec", R.drawable.ic_rewind, TEXT, () -> startService(
                command(RadioService.ACTION_SEEK).putExtra(RadioService.EXTRA_DELTA, -30000L)));
        audioForward = button("+30 sec", R.drawable.ic_forward, TEXT, () -> startService(
                command(RadioService.ACTION_SEEK).putExtra(RadioService.EXTRA_DELTA, 30000L)));
        audioControls.addView(pair(audioRewind, audioForward), matchWrap(16));
        screen.addView(audioControls, matchWrap(0));
        return screen;
    }

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 2);
        }
    }

    /** Показывает содержимое папки: сверху «..», затем папки и аудиофайлы. */
    private void showDir(File dir) {
        browseDir = dir;
        prefs().edit().putString("audio_dir", dir.getPath()).apply();
        audioList.removeAllViews();
        String relative = dir.getPath().startsWith(root.getPath())
                ? dir.getPath().substring(root.getPath().length()) : dir.getPath();
        pathView.setText(relative.isEmpty() ? "/" : relative);

        if (!hasStorageAccess()) {
            TextView hint = text(15, MUTED);
            hint.setText("Для списка файлов нужен доступ к памяти телефона");
            hint.setPadding(dp(12), dp(24), dp(12), dp(12));
            audioList.addView(hint, matchWrap(0));
            Button grant = new Button(this);
            grant.setText("Разрешить доступ");
            grant.setOnClickListener(v -> requestStorageAccess());
            audioList.addView(grant, matchWrap(8));
            return;
        }

        if (!dir.equals(root) && dir.getParentFile() != null) {
            File parent = dir.getParentFile();
            audioList.addView(listRow(R.drawable.ic_up, ACCENT, "..", null, v -> showDir(parent)),
                    matchWrap(2));
        }
        List<File> folders = AudioLibrary.folders(dir);
        List<File> files = AudioLibrary.files(dir);
        for (File folder : folders) {
            audioList.addView(listRow(R.drawable.ic_folder, ACCENT, folder.getName(), null,
                    v -> showDir(folder)), matchWrap(2));
        }
        for (File file : files) {
            audioList.addView(listRow(R.drawable.ic_note, MUTED,
                    AudioLibrary.displayName(file.getPath()), file.getPath(),
                    v -> startService(command(RadioService.ACTION_FILE)
                            .putExtra(RadioService.EXTRA_PATH, file.getPath()))), matchWrap(2));
        }
        if (folders.isEmpty() && files.isEmpty()) {
            TextView empty = text(14, MUTED);
            empty.setText(dir.listFiles() == null ? "Нет доступа к папке"
                    : "Здесь нет аудиофайлов и папок");
            empty.setPadding(dp(12), dp(16), dp(12), dp(16));
            audioList.addView(empty, matchWrap(0));
        }
        audioScroll.scrollTo(0, 0);
        highlighted = null; // список построен заново — подсветку расставляем с нуля
        highlightPlaying(RadioService.state.audioFile);
    }

    private LinearLayout listRow(int icon, int tint, String label, String path,
                                 View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setTag(path);
        row.setBackground(ripple(shape(Color.TRANSPARENT, 14)));
        row.setOnClickListener(click);

        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setImageTintList(ColorStateList.valueOf(tint));
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(dp(24), dp(24));
        imageParams.setMargins(dp(12), 0, dp(8), 0);
        row.addView(image, imageParams);

        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(17);
        name.setTextColor(TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(4), dp(15), dp(12), dp(15));
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    /** Подсвечивает играющий файл среди показанных. */
    private void highlightPlaying(String playing) {
        if (Objects.equals(playing, highlighted)) return;
        highlighted = playing;
        for (int i = 0; i < audioList.getChildCount(); i++) {
            View child = audioList.getChildAt(i);
            if (!(child.getTag() instanceof String)) continue;
            boolean selected = child.getTag().equals(playing);
            child.setBackground(ripple(shape(selected ? SELECTED : Color.TRANSPARENT, 14)));
            ((TextView) ((LinearLayout) child).getChildAt(1))
                    .setTextColor(selected ? Color.WHITE : TEXT);
        }
    }

    // ================= состояние =================

    @Override
    public void onState(RadioService.State state) {
        showRadio(state);
        showAudio(state);
    }

    private void showRadio(RadioService.State state) {
        boolean listChanged = !shownStations.equals(state.stations)
                || !shownFavorites.equals(state.favorites);
        boolean selectionChanged = state.station != null && !state.station.equals(shownSelected);
        if (listChanged) showStations(state.stations, state.favorites);
        shownSelected = state.station;

        for (int i = 0; (listChanged || selectionChanged) && i < stationList.getChildCount(); i++) {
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

        radioHeader.status.setText(state.status);
        radioHeader.details.setText(state.details);
        radioPlay.setImageResource(state.playing && state.mode == RadioService.MODE_RADIO
                ? R.drawable.ic_pause : R.drawable.ic_play);
        enable(state.station != null, radioPrev, radioPlay, radioNext);
    }

    private void showAudio(RadioService.State state) {
        String file = state.audioFile;
        audioHeader.status.setText(file == null ? "Выберите файл" : AudioLibrary.displayName(file));
        String info;
        if (!state.audioMessage.isEmpty()) {
            info = state.audioMessage;
        } else if (file == null) {
            info = "";
        } else {
            boolean playing = state.playing && state.mode == RadioService.MODE_AUDIO;
            info = (playing ? "▶ " : "⏸ ") + time(state.positionMs)
                    + (state.durationMs > 0 ? " / " + time(state.durationMs) : "");
        }
        audioHeader.details.setText(info);
        audioPlay.setImageResource(state.playing && state.mode == RadioService.MODE_AUDIO
                ? R.drawable.ic_pause : R.drawable.ic_play);
        enable(file != null, audioPrev, audioPlay, audioNext, audioRewind, audioForward);

        // Файл заиграл в другой папке — список переходит туда же
        File parent = file == null ? null : new File(file).getParentFile();
        if (parent != null && !parent.getPath().equals(followedDir)) {
            followedDir = parent.getPath();
            if (parent.isDirectory() && !parent.equals(browseDir)) showDir(parent);
        }
        highlightPlaying(file);
    }

    @Override
    public void onExit() {
        finishAndRemoveTask();
    }

    private void enable(boolean on, View... views) {
        for (View view : views) {
            view.setEnabled(on);
            view.setAlpha(on ? 1f : 0.4f);
        }
    }

    private static String time(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                : String.format(Locale.US, "%d:%02d", m, s);
    }

    // ================= элементы =================

    /** Кнопка с закруглёнными краями: значок и подпись. */
    private View button(String label, int icon, int color, Runnable onClick) {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER);
        view.setBackground(ripple(shape(BUTTON, 18)));
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> onClick.run());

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

    private ImageButton circleButton() {
        ImageButton button = new ImageButton(this);
        GradientDrawable circle = shape(ACCENT, 0);
        circle.setShape(GradientDrawable.OVAL);
        button.setBackground(ripple(circle));
        button.setImageTintList(ColorStateList.valueOf(BACKGROUND));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(20), dp(20), dp(20), dp(20));
        button.setContentDescription("Play/Pause");
        button.setOnClickListener(v -> startService(command(RadioService.ACTION_TOGGLE)));
        return button;
    }

    private LinearLayout.LayoutParams playParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(80), dp(80));
        params.setMargins(dp(16), 0, dp(16), 0);
        return params;
    }

    /** Две кнопки в ряд. */
    private LinearLayout pair(View left, View right) {
        LinearLayout row = new LinearLayout(this);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        leftParams.rightMargin = dp(6);
        row.addView(left, leftParams);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, dp(52), 1f);
        rightParams.leftMargin = dp(6);
        row.addView(right, rightParams);
        return row;
    }

    /** Окно со скруглёнными краями для списка. */
    private View card(View content) {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(shape(CARD, 20));
        card.setClipToOutline(true);
        card.addView(content);
        return card;
    }

    private LinearLayout.LayoutParams listParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        params.setMargins(dp(16), dp(16), dp(16), 0);
        return params;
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
