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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.KeyEvent;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Фоновое воспроизведение: плеер, переподключение, уведомление. */
public class RadioService extends Service implements Player.Listener {
    static final String ACTION_START = "ru.dimradio.START";
    static final String ACTION_STATION = "ru.dimradio.STATION";
    static final String ACTION_TOGGLE = "ru.dimradio.TOGGLE";
    static final String ACTION_PREV = "ru.dimradio.PREV";
    static final String ACTION_NEXT = "ru.dimradio.NEXT";
    static final String ACTION_FAVORITE = "ru.dimradio.FAVORITE";
    static final String ACTION_RELOAD = "ru.dimradio.RELOAD";
    static final String ACTION_EXIT = "ru.dimradio.EXIT";
    static final String EXTRA_STATION = "station";

    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 1;
    private static final long CONNECT_TIMEOUT_MS = 12000;
    private static final long RETRY_DELAY_MS = 1000;

    /** Состояние для экрана. Меняется только в главном потоке. */
    static final class State {
        List<String> stations = new ArrayList<>(); // в порядке показа: сначала любимые
        List<String> favorites = new ArrayList<>();
        String station;
        String status = "Загрузка станций...";
        String details = "";
        boolean playing;       // пользователь хочет слушать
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

    private Map<String, List<String>> stations = new LinkedHashMap<>();
    private final List<String> favorites = new ArrayList<>(); // первая — добавлена последней
    private ExoPlayer player;
    private MediaSession session;
    private int streamIndex;
    private boolean loading;
    private boolean destroyed;

    @Override
    public void onCreate() {
        super.onCreate();
        state.stations = new ArrayList<>();
        state.favorites = new ArrayList<>();
        loadFavorites();
        state.station = null;
        state.status = "Загрузка станций...";
        state.details = "";
        state.playing = false;

        NotificationChannel channel = new NotificationChannel(
                CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);

        session = new MediaSession(this, "DIMRADIO");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            // Кнопки «вперёд/назад» на гарнитуре и в машине
            @Override public boolean onMediaButtonEvent(Intent intent) {
                KeyEvent key = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (key != null) {
                    int code = key.getKeyCode();
                    if (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                        if (key.getAction() == KeyEvent.ACTION_DOWN && key.getRepeatCount() == 0) {
                            step(code == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                        }
                        return true;
                    }
                }
                return super.onMediaButtonEvent(intent);
            }
            @Override public void onCustomAction(String action, android.os.Bundle extras) {
                if (ACTION_PREV.equals(action)) step(-1);
                else if (ACTION_NEXT.equals(action)) step(1);
                else if (ACTION_EXIT.equals(action)) exit();
            }
        });
        session.setActive(true);

        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("DIMRADIO/1.0")
                .setAllowCrossProtocolRedirects(true);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http))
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
        } else if (ACTION_TOGGLE.equals(action)) {
            if (state.playing) pause(); else play();
        } else if (ACTION_STATION.equals(action)) {
            select(intent.getStringExtra(EXTRA_STATION));
        } else if (ACTION_FAVORITE.equals(action)) {
            toggleFavorite(intent.getStringExtra(EXTRA_STATION));
        } else if (ACTION_PREV.equals(action)) {
            step(-1);
        } else if (ACTION_NEXT.equals(action)) {
            step(1);
        } else if (ACTION_RELOAD.equals(action) || stations.isEmpty()) {
            loadPlaylist();
        }
        return START_NOT_STICKY;
    }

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

        if (first) {
            select(state.stations.get(0));
        } else if (!stations.containsKey(state.station)) {
            // текущую станцию убрали из плейлиста
            state.station = state.stations.get(0);
            streamIndex = 0;
            if (state.playing) connect(); else setStatus("⏸ Пауза", state.details);
        } else if (state.playing && !stations.get(state.station).equals(oldUrls)) {
            streamIndex = 0;
            connect();
        } else {
            // поток не менялся — не прерываем
            String status = !state.playing ? "⏸ Пауза"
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
        if (name == null || !stations.containsKey(name)) return;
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
        setStatus(state.status, state.details); // обновить экран
    }

    private void step(int delta) {
        int size = state.stations.size();
        int current = state.stations.indexOf(state.station);
        if (size == 0 || current < 0) return;
        select(state.stations.get((current + delta + size) % size));
    }

    private void play() {
        if (state.station == null) return;
        state.playing = true;
        connect();
    }

    /** Эфир не копим: при паузе поток закрывается, при старте подключаемся заново. */
    private void pause() {
        if (!state.playing) return;
        state.playing = false;
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        player.stop();
        setStatus("⏸ Пауза", state.details);
    }

    private void connect() {
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        List<String> urls = stations.get(state.station);
        if (!state.playing || urls == null) return;
        streamIndex %= urls.size();
        setStatus("⏳ Подключение " + (streamIndex + 1) + "/" + urls.size() + "...", state.details);
        player.stop();
        player.setMediaItem(MediaItem.fromUri(urls.get(streamIndex)));
        player.prepare();
        player.play();
        handler.postDelayed(timeout, CONNECT_TIMEOUT_MS);
    }

    /** Поток не отвечает, оборвался или завис — пробуем следующий по кругу. */
    private void nextStream() {
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(retry);
        if (!state.playing) return;
        streamIndex++;
        player.stop();
        setStatus("⏳ Поиск потока...", state.details);
        handler.postDelayed(retry, RETRY_DELAY_MS);
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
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
        nextStream();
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

    private void setStatus(String status, String details) {
        state.status = status;
        state.details = details;
        updateSession();
        getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, buildNotification());
        if (listener != null) listener.onState(state);
    }

    private String title() {
        return state.station != null ? state.station : "DIMRADIO";
    }

    private void updateSession() {
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title())
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.status)
                .build());
        // На Android 13+ кнопки плеера в шторке берутся отсюда, а не из уведомления
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(state.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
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
                .setContentText(state.status)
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
        state.playing = false;
        handler.removeCallbacksAndMessages(null);
        player.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (listener != null) listener.onExit();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        player.release();
        session.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
