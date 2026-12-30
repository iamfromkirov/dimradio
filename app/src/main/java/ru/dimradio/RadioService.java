package ru.dimradio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.KeyEvent;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Фоновое воспроизведение: радио (DIMRADIO) и аудиофайлы (DIMAUDIO), уведомление. */
public class RadioService extends Service implements Player.Listener {
    static final String ACTION_START = "ru.dimradio.START";
    static final String ACTION_STATION = "ru.dimradio.STATION";
    static final String ACTION_TOGGLE = "ru.dimradio.TOGGLE";
    static final String ACTION_PREV = "ru.dimradio.PREV";
    static final String ACTION_NEXT = "ru.dimradio.NEXT";
    static final String ACTION_FAVORITE = "ru.dimradio.FAVORITE";
    static final String ACTION_RELOAD = "ru.dimradio.RELOAD";
    static final String ACTION_EXIT = "ru.dimradio.EXIT";
    static final String ACTION_MODE = "ru.dimradio.MODE";
    static final String ACTION_FILE = "ru.dimradio.FILE";
    static final String ACTION_SEEK = "ru.dimradio.SEEK";
    static final String EXTRA_STATION = "station";
    static final String EXTRA_MODE = "mode";
    static final String EXTRA_PATH = "path";
    static final String EXTRA_DELTA = "delta";

    static final int MODE_RADIO = 0;
    static final int MODE_AUDIO = 1;

    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final long CONNECT_TIMEOUT_MS = 12000;
    private static final long RETRY_DELAY_MS = 1000;
    private static final long RESTART_THRESHOLD_MS = 3000; // «Назад» после 3 с перезапускает файл
    private static final int MAX_POSITIONS = 300;

    /** Состояние для экрана. Меняется только в главном потоке. */
    static final class State {
        int mode = MODE_RADIO;
        boolean playing;       // пользователь хочет слушать (в любом режиме)

        // радио
        List<String> stations = new ArrayList<>(); // в порядке показа: сначала любимые
        List<String> favorites = new ArrayList<>();
        String station;
        String status = "Загрузка станций...";
        String details = "";

        // аудиофайлы
        String audioFile;      // полный путь последнего выбранного файла
        String audioMessage = ""; // ошибка или «конец», иначе пусто
        long positionMs;
        long durationMs;
    }

    interface Listener {
        void onState(State state);
        void onExit();
    }

    static final State state = new State();
    private static Listener listener;

    static void setListener(Listener l) {
        listener = l;
        if (l != null) l.onState(state);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::nextStream;
    private final Runnable retry = this::connect;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (state.mode == MODE_AUDIO) {
                if (loadedAudio != null) updatePosition();
                if (state.playing && ++ticks % 5 == 0) rememberPosition();
                if (listener != null) listener.onState(state);
                handler.postDelayed(this, 1000);
            }
        }
    };
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Map<String, List<String>> stations = new LinkedHashMap<>();
    private final List<String> favorites = new ArrayList<>(); // первая — добавлена последней
    private final LinkedHashMap<String, Long> positions = new LinkedHashMap<>(); // путь -> мс
    private ExoPlayer player;
    private MediaSession session;
    private int streamIndex;
    private int ticks;
    private String loadedAudio; // файл, который сейчас загружен в плеер
    private boolean loading;
    private boolean destroyed;

    @Override
    public void onCreate() {
        super.onCreate();
        state.mode = MODE_RADIO;
        state.stations = new ArrayList<>();
        state.favorites = new ArrayList<>();
        loadFavorites();
        loadAudioMemory();
        state.station = null;
        state.status = "Загрузка станций...";
        state.details = "";
        state.playing = false;
        state.audioMessage = "";

        NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);

        session = new MediaSession(this, "DIMRADIO");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            @Override public void onSeekTo(long pos) { seekTo(pos); }
            // Кнопки «вперёд/назад» на гарнитуре и в машине
            @Override public boolean onMediaButtonEvent(Intent intent) {
                KeyEvent key = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (key != null) {
                    int code = key.getKeyCode();
                    if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                        if (key.getAction() == KeyEvent.ACTION_DOWN && key.getRepeatCount() == 0) {
                            skip(code == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                        }
                        return true;
                    }
                }
                return super.onMediaButtonEvent(intent);
            }
            @Override public void onCustomAction(String action, android.os.Bundle extras) {
                if (ACTION_PREV.equals(action)) skip(-1);
                else if (ACTION_NEXT.equals(action)) skip(1);
                else if (ACTION_EXIT.equals(action)) exit();
            }
        });
        session.setActive(true);

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("DIMRADIO/1.0")
                .setAllowCrossProtocolRedirects(true);
        // DefaultDataSource понимает и http (радио), и file (аудиофайлы)
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this)
                        .setDataSourceFactory(new DefaultDataSource.Factory(this, http)))
                .build();
        // true — пауза на время звонка и других приложений со звуком
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(), true);
        player.setHandleAudioBecomingNoisy(true); // выдернули наушники — пауза
        player.setWakeMode(C.WAKE_MODE_NETWORK);  // не засыпать при выключенном экране
        player.addListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        goForeground();
        String action = intent == null ? null : intent.getAction();
        if (ACTION_EXIT.equals(action)) {
            exit();
        } else if (ACTION_MODE.equals(action)) {
            setMode(intent.getIntExtra(EXTRA_MODE, MODE_RADIO));
        } else if (ACTION_TOGGLE.equals(action)) {
            if (state.playing) pause(); else play();
        } else if (ACTION_STATION.equals(action)) {
            select(intent.getStringExtra(EXTRA_STATION));
        } else if (ACTION_FAVORITE.equals(action)) {
            toggleFavorite(intent.getStringExtra(EXTRA_STATION));
        } else if (ACTION_FILE.equals(action)) {
            openFile(intent.getStringExtra(EXTRA_PATH));
        } else if (ACTION_SEEK.equals(action)) {
            seekBy(intent.getLongExtra(EXTRA_DELTA, 0));
        } else if (ACTION_PREV.equals(action)) {
            skip(-1);
        } else if (ACTION_NEXT.equals(action)) {
            skip(1);
        } else if (ACTION_RELOAD.equals(action) || stations.isEmpty()) {
            loadPlaylist();
        }
        return START_NOT_STICKY;
    }

    // ================= режимы =================

    /** Переход между вкладками: воспроизведение останавливается, новая вкладка сама не стартует. */
    private void setMode(int mode) {
        if (state.mode == mode) return;
        if (state.mode == MODE_AUDIO) rememberPosition();
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        handler.removeCallbacks(tick);
        state.playing = false;
        player.stop();
        loadedAudio = null;
        state.mode = mode;
        if (mode == MODE_AUDIO) {
            player.setWakeMode(C.WAKE_MODE_LOCAL);
            state.audioMessage = "";
            state.positionMs = positions.containsKey(state.audioFile)
                    ? positions.get(state.audioFile) : 0;
            state.durationMs = 0;
            ticks = 0;
            handler.post(tick);
            refresh();
        } else {
            player.setWakeMode(C.WAKE_MODE_NETWORK);
            setStatus("⏸ Пауза", state.details);
        }
    }

    private void play() {
        if (state.mode == MODE_AUDIO) {
            if (loadedAudio != null) {
                state.playing = true;
                state.audioMessage = "";
                player.play();
                refresh();
            } else if (state.audioFile != null) {
                playAudio(state.audioFile, true);
            }
            return;
        }
        if (state.station == null) return;
        state.playing = true;
        connect();
    }

    private void pause() {
        if (!state.playing) return;
        if (state.mode == MODE_AUDIO) {
            state.playing = false;
            if (loadedAudio != null) {
                updatePosition();
                player.pause();
                rememberPosition();
            }
            refresh();
            return;
        }
        // Эфир не копим: при паузе поток закрывается, при старте подключаемся заново
        state.playing = false;
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        player.stop();
        setStatus("⏸ Пауза", state.details);
    }

    private void skip(int delta) {
        if (state.mode == MODE_AUDIO) skipAudio(delta); else step(delta);
    }

    // ================= радио =================

    private void loadPlaylist() {
        if (loading) return;
        loading = true;
        setStatus("⏳ Загрузка станций...", "");
        new Thread(() -> {
            try {
                Playlist playlist = Playlist.load(getFilesDir());
                handler.post(() -> onPlaylist(playlist));
            } catch (Exception e) {
                handler.post(() -> onPlaylistError(e));
            }
        }).start();
    }

    private void onPlaylist(Playlist playlist) {
        if (destroyed) return;
        loading = false;
        boolean first = state.station == null;
        List<String> oldUrls = first ? null : stations.get(state.station);
        stations = playlist.stations;
        // станции, которых нет в загруженном плейлисте, из любимых убираем
        if (favorites.retainAll(stations.keySet())) saveFavorites();
        rebuildOrder();
        state.details = (playlist.fromCache ? "Сохранённый плейлист" : "Плейлист обновлён")
                + ", станций: " + stations.size();
        boolean radio = state.mode == MODE_RADIO;

        if (first) {
            state.station = state.stations.get(0);
            streamIndex = 0;
            if (radio) play(); else setStatus("⏸ Пауза", state.details);
        } else if (!stations.containsKey(state.station)) {
            // текущую станцию убрали из плейлиста
            state.station = state.stations.get(0);
            streamIndex = 0;
            if (radio && state.playing) connect(); else setStatus("⏸ Пауза", state.details);
        } else if (radio && state.playing && !stations.get(state.station).equals(oldUrls)) {
            streamIndex = 0;
            connect();
        } else {
            // поток не менялся — не прерываем
            String status = !state.playing || !radio ? "⏸ Пауза"
                    : player.getPlaybackState() == Player.STATE_READY ? "▶ В эфире" : "⏳ Подключение...";
            setStatus(status, state.details);
        }
    }

    private void onPlaylistError(Exception e) {
        if (destroyed) return;
        loading = false;
        setStatus("⛔ Ошибка загрузки", "Нажмите Refresh. " + e.getMessage());
    }

    private void select(String name) {
        if (state.mode != MODE_RADIO || name == null || !stations.containsKey(name)) return;
        state.station = name;
        streamIndex = 0;
        play();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("dimradio", MODE_PRIVATE);
    }

    private void loadFavorites() {
        favorites.clear();
        try {
            JSONArray array = new JSONArray(prefs().getString("favorites", "[]"));
            for (int i = 0; i < array.length(); i++) {
                String name = array.getString(i);
                if (!favorites.contains(name)) favorites.add(name);
            }
        } catch (Exception ignored) {
            favorites.clear();
        }
    }

    private void saveFavorites() {
        prefs().edit().putString("favorites", new JSONArray(favorites).toString()).apply();
    }

    /** Любимые сверху (новая — самая верхняя), остальные в порядке плейлиста. */
    private void rebuildOrder() {
        List<String> order = new ArrayList<>();
        for (String name : favorites) if (stations.containsKey(name)) order.add(name);
        for (String name : stations.keySet()) if (!favorites.contains(name)) order.add(name);
        state.stations = order;
        state.favorites = new ArrayList<>(favorites);
    }

    private void toggleFavorite(String name) {
        if (name == null || !stations.containsKey(name)) return;
        if (!favorites.remove(name)) favorites.add(0, name);
        saveFavorites();
        rebuildOrder();
        refresh(); // обновить экран
    }

    private void step(int delta) {
        int size = state.stations.size();
        int current = state.stations.indexOf(state.station);
        if (size == 0 || current < 0) return;
        select(state.stations.get((current + delta + size) % size));
    }

    private void connect() {
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        List<String> urls = stations.get(state.station);
        if (!state.playing || urls == null) return;
        streamIndex %= urls.size();
        setStatus("⏳ Подключение " + (streamIndex + 1) + "/" + urls.size() + "...", state.details);
        player.stop();
        loadedAudio = null;
        player.setMediaItem(MediaItem.fromUri(urls.get(streamIndex)));
        player.prepare();
        player.play();
        handler.postDelayed(timeout, CONNECT_TIMEOUT_MS);
    }

    /** Поток не отвечает, оборвался или завис — пробуем следующий по кругу. */
    private void nextStream() {
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        if (state.mode != MODE_RADIO || !state.playing) return;
        streamIndex++;
        player.stop();
        setStatus("⏳ Поиск потока...", state.details);
        handler.postDelayed(retry, RETRY_DELAY_MS);
    }

    // ================= аудиофайлы =================

    private File root() {
        return Environment.getExternalStorageDirectory();
    }

    private void loadAudioMemory() {
        state.audioFile = prefs().getString("audio_file", null);
        state.positionMs = 0;
        state.durationMs = 0;
        positions.clear();
        try {
            JSONObject object = new JSONObject(prefs().getString("positions", "{}"));
            for (Iterator<String> it = object.keys(); it.hasNext(); ) {
                String path = it.next();
                positions.put(path, object.getLong(path));
            }
        } catch (Exception ignored) {
            positions.clear();
        }
        Long saved = state.audioFile == null ? null : positions.get(state.audioFile);
        state.positionMs = saved == null ? 0 : saved;
    }

    private void savePositions() {
        while (positions.size() > MAX_POSITIONS) {
            positions.remove(positions.keySet().iterator().next()); // самые старые
        }
        JSONObject object = new JSONObject();
        try {
            for (Map.Entry<String, Long> e : positions.entrySet()) object.put(e.getKey(), e.getValue());
        } catch (Exception ignored) {
        }
        prefs().edit().putString("positions", object.toString()).apply();
    }

    private void updatePosition() {
        state.positionMs = Math.max(0, player.getCurrentPosition());
        long duration = player.getDuration();
        state.durationMs = duration == C.TIME_UNSET ? 0 : duration;
    }

    /** Запоминает, где остановились в загруженном файле. Совсем начало не запоминаем. */
    private void rememberPosition() {
        if (loadedAudio == null) return;
        long position = Math.max(0, player.getCurrentPosition());
        positions.remove(loadedAudio); // чтобы файл стал «самым свежим»
        if (position >= RESTART_THRESHOLD_MS) positions.put(loadedAudio, position);
        savePositions();
    }

    /** Нажали на файл в списке: тот же файл — продолжить, другой — с запомненного места. */
    private void openFile(String path) {
        if (state.mode != MODE_AUDIO || path == null) return;
        if (path.equals(state.audioFile) && loadedAudio != null) {
            if (!state.playing) play();
            return;
        }
        playAudio(path, true);
    }

    private void playAudio(String path, boolean resume) {
        if (!new File(path).isFile()) {
            state.playing = false;
            state.audioMessage = "⛔ Файл не найден";
            refresh();
            return;
        }
        rememberPosition(); // предыдущий файл
        long start = 0;
        if (resume) {
            Long saved = positions.get(path);
            if (saved != null) start = saved;
        }
        state.audioFile = path;
        prefs().edit().putString("audio_file", path).apply();
        state.audioMessage = "";
        state.playing = true;
        state.positionMs = start;
        state.durationMs = 0;
        loadedAudio = path;
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(new File(path))), start);
        player.prepare();
        player.play();
        refresh();
    }

    /** Следующий/предыдущий файл по порядку папок. */
    private void skipAudio(int delta) {
        final String current = state.audioFile;
        if (current == null) return;
        if (delta < 0 && loadedAudio != null && player.getCurrentPosition() > RESTART_THRESHOLD_MS) {
            seekTo(0); // как в обычных плеерах: «Назад» сначала возвращает в начало файла
            return;
        }
        final File root = root();
        io.execute(() -> {
            File target = delta > 0
                    ? AudioLibrary.next(new File(current), root)
                    : AudioLibrary.prev(new File(current), root);
            handler.post(() -> {
                if (destroyed || state.mode != MODE_AUDIO || !current.equals(state.audioFile)) return;
                if (target == null) {
                    state.audioMessage = delta > 0 ? "Конец списка" : "Это первый файл";
                    if (delta > 0) {
                        state.playing = false;
                        if (loadedAudio != null) player.pause();
                    }
                    refresh();
                } else {
                    playAudio(target.getPath(), false);
                }
            });
        });
    }

    /** Файл доигран: забываем место и идём дальше — в папке, потом уровнем выше. */
    private void onAudioEnded() {
        final String ended = loadedAudio;
        if (ended == null) return;
        positions.remove(ended);
        savePositions();
        loadedAudio = null;
        final File root = root();
        io.execute(() -> {
            File target = AudioLibrary.next(new File(ended), root);
            handler.post(() -> {
                if (destroyed || state.mode != MODE_AUDIO || !state.playing
                        || !ended.equals(state.audioFile)) return;
                if (target == null) {
                    state.playing = false;
                    state.audioMessage = "Воспроизведение закончено";
                    state.positionMs = 0;
                    refresh();
                } else {
                    playAudio(target.getPath(), false);
                }
            });
        });
    }

    private void onAudioError() {
        // Файл не открылся (удалён, битый): пропускаем его и играем следующий
        final String bad = loadedAudio;
        loadedAudio = null;
        if (bad == null || !state.playing) return;
        final File root = root();
        io.execute(() -> {
            File target = AudioLibrary.next(new File(bad), root);
            handler.post(() -> {
                if (destroyed || state.mode != MODE_AUDIO || !state.playing
                        || !bad.equals(state.audioFile)) return;
                if (target == null) {
                    state.playing = false;
                    state.audioMessage = "⛔ Не удалось воспроизвести";
                    refresh();
                } else {
                    playAudio(target.getPath(), false);
                }
            });
        });
    }

    private void seekBy(long delta) {
        if (state.mode != MODE_AUDIO || state.audioFile == null) return;
        long base = loadedAudio != null ? player.getCurrentPosition() : state.positionMs;
        seekTo(base + delta);
    }

    private void seekTo(long position) {
        if (state.mode != MODE_AUDIO || state.audioFile == null) return;
        position = Math.max(0, position);
        if (loadedAudio != null) {
            player.seekTo(position);
            updatePosition();
            state.positionMs = position;
            rememberPosition();
        } else {
            // файл не загружен (пауза после запуска) — сдвигаем сохранённое место
            state.positionMs = position;
            positions.remove(state.audioFile);
            positions.put(state.audioFile, position);
            savePositions();
        }
        refresh();
    }

    // ================= события плеера =================

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (state.mode == MODE_AUDIO) {
            if (playbackState == Player.STATE_ENDED && state.playing) onAudioEnded();
            else if (playbackState == Player.STATE_READY && loadedAudio != null) {
                updatePosition();
                refresh();
            }
            return;
        }
        if (!state.playing) return;
        if (playbackState == Player.STATE_READY) {
            handler.removeCallbacks(timeout);
            List<String> urls = stations.get(state.station);
            int total = urls == null ? 1 : urls.size();
            setStatus("▶ В эфире", "Поток " + (streamIndex % total + 1) + "/" + total);
        } else if (playbackState == Player.STATE_BUFFERING) {
            handler.removeCallbacks(timeout);
            handler.postDelayed(timeout, CONNECT_TIMEOUT_MS);
        } else if (playbackState == Player.STATE_ENDED) {
            nextStream();
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        if (state.mode == MODE_AUDIO) onAudioError(); else nextStream();
    }

    @Override
    public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
        // Паузу поставила система: другой плеер забрал звук или отключили наушники
        if (!playWhenReady
                && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) {
            pause();
        }
    }

    // ================= уведомление и экран =================

    private void setStatus(String status, String details) {
        state.status = status;
        state.details = details;
        refresh();
    }

    /** Обновляет сессию, уведомление и экран. */
    private void refresh() {
        updateSession();
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
        if (listener != null) listener.onState(state);
    }

    private boolean audio() {
        return state.mode == MODE_AUDIO;
    }

    private String title() {
        if (audio()) {
            return state.audioFile != null ? AudioLibrary.displayName(state.audioFile) : "DIMAUDIO";
        }
        return state.station != null ? state.station : "DIMRADIO";
    }

    private String subtitle() {
        if (!audio()) return state.status;
        if (!state.audioMessage.isEmpty()) return state.audioMessage;
        String folder = state.audioFile == null ? null : new File(state.audioFile).getParentFile() == null
                ? null : new File(state.audioFile).getParentFile().getName();
        String mark = state.playing ? "▶ " : "⏸ ";
        return folder == null ? mark + "DIMAUDIO" : mark + folder;
    }

    private void updateSession() {
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title())
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle());
        if (audio() && state.durationMs > 0) {
            meta.putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs);
        }
        session.setMetadata(meta.build());

        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP;
        if (audio()) actions |= PlaybackState.ACTION_SEEK_TO;
        // На Android 13+ кнопки плеера в шторке берутся отсюда, а не из уведомления
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(state.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        audio() ? state.positionMs : PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                // без ACTION_SKIP_* эти кнопки занимают места prev/next со своими значками
                .addCustomAction(ACTION_PREV, "Назад", R.drawable.ic_n_prev)
                .addCustomAction(ACTION_NEXT, "Вперёд", R.drawable.ic_n_next)
                .addCustomAction(ACTION_EXIT, "Выход", R.drawable.ic_n_exit)
                .build());
    }

    private Notification buildNotification() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_radio)
                .setContentTitle(title())
                .setContentText(subtitle())
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(R.drawable.ic_n_prev, "Назад", ACTION_PREV, 3))
                .addAction(action(state.playing ? R.drawable.ic_n_pause : R.drawable.ic_n_play,
                        state.playing ? "Пауза" : "Играть", ACTION_TOGGLE, 1))
                .addAction(action(R.drawable.ic_n_next, "Вперёд", ACTION_NEXT, 4))
                .addAction(action(R.drawable.ic_n_exit, "Выход", ACTION_EXIT, 2))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    private Notification.Action action(int icon, String label, String action, int requestCode) {
        PendingIntent intent = PendingIntent.getService(this, requestCode,
                new Intent(this, RadioService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, intent).build();
    }

    private void goForeground() {
        updateSession();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, buildNotification());
        }
    }

    private void exit() {
        if (audio()) rememberPosition();
        state.playing = false;
        handler.removeCallbacksAndMessages(null);
        player.stop();
        loadedAudio = null;
        state.mode = MODE_RADIO; // следующий запуск начнётся с радио
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (listener != null) listener.onExit();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (audio()) rememberPosition();
        state.mode = MODE_RADIO;
        handler.removeCallbacksAndMessages(null);
        io.shutdownNow();
        player.release();
        session.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
