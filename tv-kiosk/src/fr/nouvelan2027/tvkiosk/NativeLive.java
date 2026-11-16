package fr.nouvelan2027.tvkiosk;

import android.content.Context;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.VideoView;

/**
 * Lecteur natif Android pour le direct BFM (HLS relayé par le Pi).
 *
 * La TNT est en H.264 entrelacé (1080i / 576i) : le lecteur MSE de la WebView ne le décode pas,
 * le MediaPlayer d'Android le lit avec le décodeur matériel de la box.
 * La page pilote ce lecteur par l'objet JavaScript « NouvelAnTv » (playLive / stopLive) ;
 * elle est prévenue par window.nativeLiveState('loading' | 'playing' | 'error').
 */
final class NativeLive {

    private static final long RETRY_MS = 3000;
    private static final long CHECK_MS = 5000;
    private static final long FROZEN_MS = 15000;
    private static final long START_TIMEOUT_MS = 30000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WebView webView;
    private final FrameLayout container;
    private final VideoView video;

    private String url;            // non nul = le direct est demandé par la page
    private boolean foreground = true;
    private boolean playing;
    private long startedAt;
    private int lastPosition = -1;
    private long frozenSince;

    NativeLive(Context context, FrameLayout root, WebView webView) {
        this.webView = webView;
        container = new FrameLayout(context);
        container.setBackgroundColor(Color.BLACK);
        container.setVisibility(View.GONE);
        video = new VideoView(context);
        container.addView(video, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        root.addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        video.setOnPreparedListener(mp -> {
            mp.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) { playing = true; notifyPage("playing"); }
                return false;
            });
            video.start();
        });
        video.setOnErrorListener((mp, what, extra) -> {
            notifyPage("error");
            scheduleRestart();
            return true; // pas de boîte de dialogue « Impossible de lire la vidéo »
        });
        // Un direct HLS ne « se termine » que si la playlist n'avance plus : on recharge.
        video.setOnCompletionListener(mp -> scheduleRestart());
    }

    Bridge bridge() { return new Bridge(); }

    /** Objet JavaScript « NouvelAnTv » (appelé sur un fil du WebView : on repasse sur le fil principal). */
    public final class Bridge {
        @JavascriptInterface public void playLive(String newUrl) { handler.post(() -> play(newUrl)); }
        @JavascriptInterface public void stopLive() { handler.post(NativeLive.this::stop); }
    }

    void onPause() {
        foreground = false;
        handler.removeCallbacksAndMessages(null);
        video.stopPlayback();
    }

    void onResume() {
        foreground = true;
        if (url != null) start();
    }

    void release() {
        handler.removeCallbacksAndMessages(null);
        video.stopPlayback();
    }

    private void play(String newUrl) {
        if (newUrl == null || newUrl.isEmpty()) return;
        if (newUrl.equals(url) && container.getVisibility() == View.VISIBLE) return;
        url = newUrl;
        start();
    }

    private void stop() {
        url = null;
        playing = false;
        handler.removeCallbacksAndMessages(null);
        video.stopPlayback();
        container.setVisibility(View.GONE);
        webView.requestFocus();
    }

    private void start() {
        if (url == null || !foreground) return;
        handler.removeCallbacksAndMessages(null);
        playing = false;
        lastPosition = -1;
        frozenSince = 0;
        startedAt = System.currentTimeMillis();
        container.setVisibility(View.VISIBLE);
        video.stopPlayback();
        video.setVideoURI(Uri.parse(url));
        notifyPage("loading");
        handler.postDelayed(watchdog, CHECK_MS);
    }

    private void scheduleRestart() {
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(this::start, RETRY_MS);
    }

    /** Relance le direct s'il ne démarre pas ou s'il se fige (Wi-Fi, ffmpeg relancé sur le Pi…). */
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (url == null || !foreground) return;
            long now = System.currentTimeMillis();
            int position = video.getCurrentPosition();
            if (!playing) {
                if (now - startedAt > START_TIMEOUT_MS) { start(); return; }
            } else if (position != lastPosition) {
                lastPosition = position;
                frozenSince = 0;
            } else if (frozenSince == 0) {
                frozenSince = now;
            } else if (now - frozenSince > FROZEN_MS) {
                start();
                return;
            }
            handler.postDelayed(this, CHECK_MS);
        }
    };

    private void notifyPage(String state) {
        webView.evaluateJavascript("window.nativeLiveState && window.nativeLiveState('" + state + "')", null);
    }
}
