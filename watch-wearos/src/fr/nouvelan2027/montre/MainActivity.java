package fr.nouvelan2027.montre;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Écran du jeu, en kiosque : l'appli remplace l'écran d'accueil de la montre.
 * Sortie : 5 appuis rapides sur le bouton du haut, puis le code 1664 → retour au cadran normal
 * jusqu'à la prochaine ouverture de l'appli (icône) ou au prochain redémarrage.
 */
public class MainActivity extends Activity {
    static final String CODE = "1664";
    static final int EXIT_PRESSES = 5;
    static final long EXIT_WINDOW_MS = 3000;
    static final String SYSTEM_HOME_PKG = "com.google.android.wearable.sysui";
    static final String SYSTEM_HOME_CLS = "com.google.android.wearable.sysui.mainui.activity.SysUiActivity";

    private static final int CYAN = 0xFF5BE7FF;
    private static final int AMBER = 0xFFFFB347;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private ImageView walrus;
    private TextView message;
    private View dot;
    private FrameLayout keypad;
    private TextView entered;
    private final StringBuilder code = new StringBuilder();
    private final long[] backPresses = new long[EXIT_PRESSES];
    private int backIndex;
    private String shown;
    private int px; // unité d'affichage = 1 % de la largeur de l'écran

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("kiosque", MODE_PRIVATE);
        px = Math.max(1, getResources().getDisplayMetrics().widthPixels / 100);
        setContentView(buildScreen());
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        String test = intent == null ? null : intent.getStringExtra("test");
        if (test != null) {
            WatchService.forced = test;
            WatchService.log("test : " + test);
        }
        startForegroundService(new Intent(this, WatchService.class));

        if (intent != null && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            setUnlocked(false); // ouverte depuis son icône : on repasse en kiosque
        } else if (intent != null && intent.hasCategory(Intent.CATEGORY_HOME) && isUnlocked()) {
            openSystemHome(); // kiosque levé : le bouton Accueil mène au cadran normal
        }
    }

    // ------------------------------------------------------------------ écran

    private View buildScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        walrus = new ImageView(this);
        walrus.setImageResource(R.drawable.morse);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(56 * px, 56 * px);
        wl.topMargin = 15 * px;
        column.addView(walrus, wl);
        message = new TextView(this);
        message.setGravity(Gravity.CENTER);
        message.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        message.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 5.2f * px);
        message.setLetterSpacing(0.05f);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(76 * px, -2);
        ml.topMargin = 3 * px;
        column.addView(message, ml);
        root.addView(column, new FrameLayout.LayoutParams(-1, -1));

        dot = new View(this);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(2 * px, 2 * px, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dl.topMargin = 3 * px;
        root.addView(dot, dl);

        keypad = buildKeypad();
        keypad.setVisibility(View.GONE);
        root.addView(keypad, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private void render(String state, boolean connected) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(connected ? 0xFF1E5E2A : 0xFF6A1A1A);
        dot.setBackground(d);

        String key = state + connected;
        if (key.equals(shown)) return;
        shown = key;
        walrus.animate().cancel();
        walrus.setAlpha(1f);
        switch (state) {
            case "morse":
                message.setText("TRANSMISSION\nEN COURS");
                message.setTextColor(CYAN);
                pulse(true);
                break;
            case "ringing":
            case "silent":
                message.setText("TRANSMISSION\nINTERROMPUE\nagent non détecté");
                message.setTextColor(AMBER);
                walrus.setAlpha(0.45f);
                break;
            case "done":
                message.setText("TRANSMISSION\nTERMINÉE");
                message.setTextColor(CYAN);
                walrus.setAlpha(0.6f);
                break;
            default: // idle
                message.setText(connected ? "EN ATTENTE" : "CONNEXION…");
                message.setTextColor(0xFF3A6A75);
                walrus.setAlpha(0.2f);
        }
    }

    /** Respiration lente du morse pendant la transmission (opacité seulement : léger pour la montre). */
    private void pulse(boolean dim) {
        if (!"morse".equals(currentState())) return;
        walrus.animate().alpha(dim ? 0.55f : 1f).setDuration(900).withEndAction(() -> pulse(!dim)).start();
    }

    private String currentState() {
        WatchService s = WatchService.instance;
        return s == null || s.state == null ? "idle" : s.state;
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            WatchService s = WatchService.instance;
            String state = currentState();
            render(state, s != null && s.connected);
            boolean playing = state.equals("ringing") || state.equals("morse");
            if (playing) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            handler.postDelayed(this, 500);
        }
    };

    // ------------------------------------------------------- sortie du kiosque

    /** Bouton du haut : ne ferme jamais l'appli ; 5 appuis en moins de 3 s ouvrent le clavier du code. */
    @Override public void onBackPressed() {
        if (keypad.getVisibility() == View.VISIBLE) { hideKeypad(); return; }
        long now = System.currentTimeMillis();
        backPresses[backIndex] = now;
        backIndex = (backIndex + 1) % EXIT_PRESSES;
        long oldest = backPresses[backIndex];
        if (oldest > 0 && now - oldest < EXIT_WINDOW_MS) {
            java.util.Arrays.fill(backPresses, 0);
            showKeypad();
        }
    }

    /** Toutes les touches passent ici : le bouton du haut (BACK) est géré sans laisser Android fermer l'appli. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        WatchService.log("touche " + KeyEvent.keyCodeToString(e.getKeyCode()) + " " + e.getAction());
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) onBackPressed();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private FrameLayout buildKeypad() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xF0000000);
        overlay.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        entered = new TextView(this);
        entered.setTextColor(CYAN);
        entered.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        entered.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 7 * px);
        entered.setGravity(Gravity.CENTER);
        col.addView(entered, new LinearLayout.LayoutParams(-1, 10 * px));

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "✕", "0", "⌫"};
        for (String k : keys) {
            TextView key = new TextView(this);
            key.setText(k);
            key.setGravity(Gravity.CENTER);
            key.setTextColor(Color.WHITE);
            key.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 6.5f * px);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(0xFF15333A);
            key.setBackground(bg);
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 17 * px;
            lp.height = 15 * px;
            lp.setMargins(px, px / 2, px, px / 2);
            key.setOnClickListener(v -> onKey(k));
            grid.addView(key, lp);
        }
        col.addView(grid, new LinearLayout.LayoutParams(-2, -2));
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        overlay.addView(col, cl);
        return overlay;
    }

    private void onKey(String k) {
        if (k.equals("✕")) { hideKeypad(); return; }
        if (k.equals("⌫")) { if (code.length() > 0) code.setLength(code.length() - 1); }
        else if (code.length() < CODE.length()) code.append(k);
        showCode();
        if (code.length() == CODE.length()) {
            if (code.toString().equals(CODE)) {
                hideKeypad();
                setUnlocked(true);
                WatchService.log("kiosque levé");
                openSystemHome();
            } else {
                entered.setText("CODE FAUX");
                code.setLength(0);
                handler.postDelayed(this::showCode, 900);
            }
        }
    }

    private void showKeypad() {
        code.setLength(0);
        showCode();
        keypad.setVisibility(View.VISIBLE);
    }

    private void hideKeypad() {
        keypad.setVisibility(View.GONE);
        code.setLength(0);
    }

    private void showCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < CODE.length(); i++) sb.append(i < code.length() ? "● " : "○ ");
        entered.setText(sb.toString().trim());
    }

    private boolean isUnlocked() { return prefs.getBoolean("unlocked", false); }

    private void setUnlocked(boolean v) { prefs.edit().putBoolean("unlocked", v).apply(); }

    static void relock(android.content.Context c) {
        c.getSharedPreferences("kiosque", MODE_PRIVATE).edit().putBoolean("unlocked", false).apply();
    }

    private void openSystemHome() {
        Intent home = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setClassName(SYSTEM_HOME_PKG, SYSTEM_HOME_CLS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(home); } catch (Exception e) { WatchService.log("cadran : " + e); }
    }
}
