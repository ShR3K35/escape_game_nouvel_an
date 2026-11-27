package fr.nouvelan2027.montre;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Montre de l'escape du Nouvel An (Galaxy Watch SM-R800 sous Wear OS).
 *
 *  idle     le jeu n'a pas commencé (TV en direct BFM ou en introduction) : rien
 *  ringing  salle de crise affichée, montre pas encore trouvée : elle sonne
 *  morse    au poignet : vibre « SOUS CANAPE » en morse, en boucle
 *  silent   trouvée puis retirée : muette ; la remettre relance le morse
 *  done     clé USB de la mission 1 branchée sur le Pi : tout s'arrête
 */
public class WatchService extends Service implements SensorEventListener {
    static final String TAG = "montre";
    static final String HOST = "192.168.1.5";     // Pi de l'escape
    static final int PORT = 8082;
    static final int MISSION = 1;                 // clé USB qui fait taire la montre
    static final String MESSAGE = "SOUS CANAPE";
    static final int UNIT = 200;                  // durée d'un point en morse (ms)
    static final int LOOP_PAUSE = 3000;           // silence entre deux répétitions du message
    static final int WRIST_ON_READINGS = 2;       // mesures de pouls valides d'affilée pour « au poignet »
    static final long WRIST_OFF_MS = 4000;        // sans pouls valide pendant ce temps : « retirée »

    /** Test sans le Pi : extra « test » de MainActivity = ringing | morse | idle | auto. */
    static String forced = null;
    static WatchService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private JSONObject snap;
    private volatile double clockOffset;          // heure du Pi - heure de la montre (s)
    volatile boolean connected;
    String state = null;
    boolean onWrist;
    private Boolean offBody;                      // capteur « porté / retiré » de la montre (null : pas de mesure)
    private int goodReadings;
    private long lastPulseAt;
    private boolean hrmRunning;
    private long hrmStartedAt;
    private Integer battery;

    private SensorManager sensors;
    private Sensor offBodySensor, heartSensor;
    private Vibrator vibrator;
    private AudioManager audio;
    private MediaPlayer player;
    private PowerManager.WakeLock wakeLock;
    private PowerManager.WakeLock screenLock;
    private SharedPreferences prefs;
    private volatile MiniWebSocket ws;
    private volatile boolean running = true;
    private volatile android.net.Network wifi;     // réseau Wi-Fi demandé (le Pi n'est pas joignable par le Bluetooth)
    private android.net.ConnectivityManager.NetworkCallback wifiCallback;

    private static final AudioAttributes ALARM = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();

    // ------------------------------------------------------------------ cycle de vie

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        startInForeground();
        prefs = getSharedPreferences("montre", MODE_PRIVATE);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        offBodySensor = sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true);
        heartSensor = sensors.getDefaultSensor(Sensor.TYPE_HEART_RATE);
        log("capteurs : porté/retiré=" + (offBodySensor != null) + ", pouls=" + (heartSensor != null));

        // Processeur éveillé pendant tout le jeu : la vibration et la connexion continuent écran éteint.
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "montre:jeu");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
        // Android 11 annule toute vibration quand l'écran s'éteint : écran allumé (atténué) pendant sonnerie et morse.
        screenLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "montre:ecran");
        screenLock.setReferenceCounted(false);
        registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));

        registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)); // valeur initiale
        main.post(tick);
        requestWifi();
        new Thread(this::connectLoop, "ws").start();
        update();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        update();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        MiniWebSocket w = ws;
        if (w != null) w.close();
        stopRing();
        stopVibration();
        stopHrm();
        if (wifiCallback != null) ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(wifiCallback);
        if (offBodySensor != null) sensors.unregisterListener(this, offBodySensor);
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(screenOff);
        if (screenLock.isHeld()) screenLock.release();
        if (wakeLock.isHeld()) wakeLock.release();
        instance = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("jeu", "Escape Nouvel An", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "jeu")
                .setContentTitle("Nouvel An")
                .setContentText("Montre prête")
                .setSmallIcon(R.drawable.icon)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        startForeground(1, n);
    }

    static void log(String msg) { Log.i(TAG, msg); }

    // ------------------------------------------------------------------ morse

    private static final Map<Character, String> MORSE = new HashMap<>();
    static {
        String[] codes = {".-", "-...", "-.-.", "-..", ".", "..-.", "--.", "....", "..", ".---", "-.-", ".-..", "--",
                "-.", "---", ".--.", "--.-", ".-.", "...", "-", "..-", "...-", ".--", "-..-", "-.--", "--.."};
        for (int i = 0; i < 26; i++) MORSE.put((char) ('A' + i), codes[i]);
    }

    /** Forme d'onde [pause, vibre, pause, vibre, ...] : 800 ms d'attente, le message, puis LOOP_PAUSE. */
    static long[] morseTimings(String text) {
        List<Long> t = new ArrayList<>();
        t.add(800L);
        String[] words = text.split(" ");
        for (int w = 0; w < words.length; w++) {
            if (w > 0) t.set(t.size() - 1, 7L * UNIT);
            for (int l = 0; l < words[w].length(); l++) {
                if (l > 0) t.set(t.size() - 1, 3L * UNIT);
                for (char sign : MORSE.get(words[w].charAt(l)).toCharArray()) {
                    t.add(sign == '.' ? (long) UNIT : 3L * UNIT);
                    t.add((long) UNIT);
                }
            }
        }
        t.set(t.size() - 1, (long) LOOP_PAUSE);
        long[] out = new long[t.size()];
        for (int i = 0; i < out.length; i++) out[i] = t.get(i);
        return out;
    }

    // Chaque signal est une vibration à part, cadencée ici : Android coupe toute vibration quand l'écran
    // s'éteint, on ne perd ainsi que le signal en cours, aussitôt relancé (voir screenOff).
    private static final long[] MORSE_TIMINGS = morseTimings(MESSAGE);
    private static final long[] RING_TIMINGS = {0, 500, 1500};
    private long[] pattern;          // [pause, vibre, pause, vibre, ...], rejoué en boucle à partir de l'indice 1
    private int step;
    private long buzzEndsAt;         // fin du signal en cours (0 : silence)

    private final Runnable nextStep = new Runnable() {
        @Override public void run() {
            if (pattern == null) return;
            long t = pattern[step];
            if (step % 2 == 1) {
                vibrator.vibrate(VibrationEffect.createOneShot(t, VibrationEffect.DEFAULT_AMPLITUDE), ALARM);
                buzzEndsAt = System.currentTimeMillis() + t;
            } else {
                buzzEndsAt = 0;
            }
            step = step + 1 < pattern.length ? step + 1 : 1;
            main.postDelayed(this, t);
        }
    };

    private void play(long[] p) {
        stopVibration();
        pattern = p;
        step = 0;
        main.post(nextStep);
    }

    private void stopVibration() {
        pattern = null;
        buzzEndsAt = 0;
        main.removeCallbacks(nextStep);
        vibrator.cancel();
    }

    private void startMorse() { play(MORSE_TIMINGS); }

    private void stopMorse() { stopVibration(); }

    // --------------------------------------------------------------- sonnerie

    private void startRing() {
        if (player != null) return;
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            player = new MediaPlayer();
            player.setAudioAttributes(ALARM);
            AssetFileDescriptor afd = getResources().openRawResourceFd(R.raw.sonnerie);
            player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            player.setLooping(true);
            player.prepare();
            player.start();
        } catch (Exception e) {
            log("sonnerie : " + e);
        }
    }

    private void vibrateRing() { play(RING_TIMINGS); }

    /** L'écran s'éteint : Android vient de couper la vibration ; on relance la fin du signal en cours. */
    private final android.content.BroadcastReceiver screenOff = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            main.postDelayed(() -> {
                long left = buzzEndsAt - System.currentTimeMillis();
                if (pattern != null && left > 30) {
                    vibrator.vibrate(VibrationEffect.createOneShot(left, VibrationEffect.DEFAULT_AMPLITUDE), ALARM);
                }
            }, 150);
        }
    };

    private void stopRing() {
        if (player != null) {
            try { player.stop(); } catch (IllegalStateException e) { /* pas démarrée */ }
            player.release();
            player = null;
        }
    }

    // ------------------------------------------------------------------ poignet

    private void startHrm() {
        if (hrmRunning) return;
        if (offBodySensor != null) sensors.registerListener(this, offBodySensor, SensorManager.SENSOR_DELAY_NORMAL);
        if (heartSensor != null) sensors.registerListener(this, heartSensor, SensorManager.SENSOR_DELAY_NORMAL);
        hrmRunning = true;
        hrmStartedAt = System.currentTimeMillis();
        log("capteurs démarrés");
    }

    private void stopHrm() {
        if (!hrmRunning) return;
        sensors.unregisterListener(this);
        hrmRunning = false;
        offBody = null;
        goodReadings = 0;
        lastPulseAt = 0;
        setWrist(false);
    }

    @Override public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) {
            offBody = e.values[0] == 0f;
            log(offBody ? "capteur : retirée" : "capteur : portée");
        } else if (e.sensor.getType() == Sensor.TYPE_HEART_RATE) {
            if (e.values[0] > 0 && e.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                goodReadings++;
                lastPulseAt = System.currentTimeMillis();
            } else {
                goodReadings = 0;
            }
        }
        checkWrist();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    /** Au poignet : d'après le capteur « porté / retiré » (lecteur optique du pouls), sinon d'après le pouls mesuré. */
    private void checkWrist() {
        boolean pulse = goodReadings >= WRIST_ON_READINGS && System.currentTimeMillis() - lastPulseAt < WRIST_OFF_MS;
        setWrist(offBody != null ? !offBody : pulse);
    }

    private void setWrist(boolean v) {
        if (onWrist == v) return;
        onWrist = v;
        log(v ? "au poignet" : "retirée");
        update();
    }

    // ---------------------------------------------- « trouvée », par partie

    private String foundKey() { return "found:" + (snap == null ? "" : snap.opt("intro_started_at")) + ":" + override(); }
    private boolean isFound() { return prefs.getBoolean(foundKey(), false); }
    private void setFound() { prefs.edit().putBoolean(foundKey(), true).apply(); }
    private void clearFound() { if (!prefs.getAll().isEmpty()) prefs.edit().clear().apply(); }

    /** Secondes avant minuit (compte à rebours de la salle de crise), -1 si inconnu. */
    long remainingSeconds() {
        JSONObject s = snap;
        if (s == null || !s.has("countdown_target")) return -1;
        double now = System.currentTimeMillis() / 1000.0 + clockOffset;
        return Math.max(0, (long) Math.floor(s.optDouble("countdown_target") - now));
    }

    // ---------------------------------------------------------------- automate

    /** Forçage depuis l'admin : "ring", "stop" ou "" (jeu normal). */
    private String override() {
        JSONObject w = snap == null ? null : snap.optJSONObject("watch");
        return w == null || w.isNull("override") ? "" : w.optString("override");
    }

    private String compute() {
        if (forced != null && !forced.equals("auto")) return forced;
        if (snap == null) return "idle";
        String o = override();
        if (o.equals("stop")) return "idle";
        boolean ring = o.equals("ring"); // sonne comme au début du jeu, quelle que soit la phase
        JSONArray missions = snap.optJSONArray("missions");
        if (missions != null && missions.optBoolean(MISSION - 1)) return "done"; // la clé 1 l'emporte sur tout forçage
        if (!ring && !"ended".equals(snap.optString("phase"))) { clearFound(); return "idle"; } // nouvelle partie
        if (onWrist) { setFound(); return "morse"; }
        return isFound() ? "silent" : "ringing";
    }

    private boolean active(String next) {
        if (forced != null && !forced.equals("auto")) return true;
        if (snap == null || override().equals("stop")) return false;
        // Après la clé 1 aussi : le joueur doit garder la montre au poignet jusqu'à minuit.
        return override().equals("ring") || "ended".equals(snap.optString("phase")) || "done".equals(next);
    }

    void update() {
        String next = compute();
        if (active(next)) startHrm(); else stopHrm();
        next = compute(); // les capteurs ont pu changer l'état
        updateVibration(next);
        if (next.equals(state)) return;
        log("état : " + state + " -> " + next);
        state = next;
        if (state.equals("ringing")) startRing(); else stopRing();
        boolean playing = state.equals("ringing") || state.equals("morse");
        if (playing || state.equals("done")) wakeScreen();
        if (playing) { if (!screenLock.isHeld()) screenLock.acquire(); }
        else if (screenLock.isHeld()) screenLock.release();
        sendStatus();
    }

    /** Le capteur a répondu (ou 5 s sont passées) : évite une fausse alerte au démarrage. */
    private boolean wristKnown() {
        return offBody != null || (hrmRunning && System.currentTimeMillis() - hrmStartedAt > 5000);
    }

    private static final long[] ALERT_TIMINGS = {0, 700, 700};
    private String vibration = "none";

    /** Sonnerie, morse, ou alerte « agent non détecté » (clé 1 récupérée mais montre retirée). */
    private void updateVibration(String next) {
        String mode = next.equals("ringing") ? "ring" : next.equals("morse") ? "morse"
                : next.equals("done") && !onWrist && wristKnown() ? "alert" : "none";
        if (mode.equals(vibration)) return;
        log("vibration : " + vibration + " -> " + mode);
        vibration = mode;
        switch (mode) {
            case "ring": vibrateRing(); break;
            case "morse": startMorse(); break;
            case "alert": play(ALERT_TIMINGS); break;
            default: stopVibration();
        }
        if (mode.equals("alert")) { if (!screenLock.isHeld()) screenLock.acquire(); }
        if ("done".equals(state)) sendStatus(); // au poignet ou non, pour l'admin
    }

    /** Fait apparaître l'écran du jeu (la montre est cachée, écran éteint). */
    private void wakeScreen() {
        MainActivity.relock(this); // le jeu reprend la main sur un kiosque laissé ouvert
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(i); } catch (Exception e) { log("écran : " + e); }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (hrmRunning) checkWrist();
            if ("done".equals(state)) updateVibration(state);
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b != null) {
                int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
                if (battery == null || battery != level) { battery = level; sendStatus(); }
            }
            main.postDelayed(this, 500);
        }
    };

    // ------------------------------------------------------------- connexion

    /** Wear OS route les applis par le Bluetooth du téléphone et éteint le Wi-Fi s'il n'est pas demandé. */
    private void requestWifi() {
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        android.net.NetworkRequest req = new android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI).build();
        wifiCallback = new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(android.net.Network n) {
                log("Wi-Fi disponible");
                wifi = n;
                MiniWebSocket w = ws;
                if (w != null && !connected) w.close(); // retente tout de suite par le Wi-Fi
            }
            @Override public void onLost(android.net.Network n) {
                if (n.equals(wifi)) { log("Wi-Fi perdu"); wifi = null; }
            }
        };
        cm.requestNetwork(req, wifiCallback);
    }

    private void connectLoop() {
        int failures = 0;
        while (running) {
            MiniWebSocket w = new MiniWebSocket();
            ws = w;
            Thread pinger = new Thread(() -> {
                try {
                    while (running && ws == w) {
                        Thread.sleep(20000);
                        w.ping();
                        main.post(this::sendStatus);
                    }
                } catch (InterruptedException e) { /* fin */ }
            }, "ws-ping");
            try {
                w.run(wifi, HOST, PORT, "/api/nouvelan/ws?role=watch", new MiniWebSocket.Listener() {
                    @Override public void onOpen() {
                        connected = true;
                        log("connectée au Pi");
                        pinger.start();
                        main.post(WatchService.this::sendStatus);
                    }
                    @Override public void onText(String text) {
                        try {
                            JSONObject msg = new JSONObject(text);
                            if (!"state".equals(msg.optString("type"))) return;
                            double offset = msg.optDouble("server_time", System.currentTimeMillis() / 1000.0)
                                    - System.currentTimeMillis() / 1000.0;
                            main.post(() -> { snap = msg; clockOffset = offset; update(); });
                        } catch (Exception e) { /* pas du JSON */ }
                    }
                });
            } catch (Exception e) {
                if (connected) { log("connexion perdue : " + e.getMessage()); failures = 0; }
                else if (failures++ % 20 == 0) log("Pi injoignable (" + (wifi == null ? "pas de Wi-Fi" : "Wi-Fi") + ") : " + e.getMessage());
            }
            connected = false;
            ws = null;
            pinger.interrupt();
            w.close();
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
    }

    void sendStatus() {
        MiniWebSocket w = ws;
        if (w == null || !connected) return;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "watch");
            o.put("state", state == null ? "idle" : state);
            o.put("on_wrist", onWrist);
            o.put("battery", battery == null ? JSONObject.NULL : battery);
            String text = o.toString();
            new Thread(() -> w.sendText(text), "ws-send").start();
        } catch (Exception e) { /* ignoré */ }
    }
}
