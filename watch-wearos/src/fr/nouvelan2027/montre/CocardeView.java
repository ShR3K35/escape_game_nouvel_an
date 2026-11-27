package fr.nouvelan2027.montre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/** Mission accomplie : cocarde tricolore plein écran, compte à rebours jusqu'à minuit au centre. */
final class CocardeView extends View {
    private static final int BLEU = 0xFF000091;   // « bleu France » de la charte de l'État
    private static final int ROUGE = 0xFFE1000F;
    private static final int BLANC = 0xFFFFFFFF;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint digits = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path top = new Path(), bottom = new Path();
    private long remaining = -1;   // secondes ; -1 : heure inconnue
    private boolean absent;        // montre retirée : « AGENT NON DÉTECTÉ » à la place du compte à rebours

    CocardeView(Context c) {
        super(c);
        Typeface bold = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        ringText.setTypeface(bold);
        ringText.setColor(BLEU);
        ringText.setTextAlign(Paint.Align.CENTER);
        ringText.setLetterSpacing(0.12f);
        label.setTypeface(bold);
        label.setColor(BLANC);
        label.setTextAlign(Paint.Align.CENTER);
        label.setLetterSpacing(0.15f);
        digits.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        digits.setColor(BLANC);
        digits.setTextAlign(Paint.Align.CENTER);
    }

    void setRemaining(long seconds, boolean agentAbsent) {
        if (seconds == remaining && agentAbsent == absent) return;
        remaining = seconds;
        absent = agentAbsent;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = Math.min(cx, cy);

        // Cocarde : rouge à l'extérieur, blanc, bleu au centre (agrandi pour le compte à rebours).
        fill.setColor(ROUGE);
        c.drawCircle(cx, cy, r, fill);
        fill.setColor(BLANC);
        c.drawCircle(cx, cy, r * 0.80f, fill);
        fill.setColor(BLEU);
        c.drawCircle(cx, cy, r * 0.63f, fill);

        // Inscriptions dans l'anneau blanc, en arc.
        float tr = r * 0.715f;
        ringText.setTextSize(r * 0.085f);
        float shift = ringText.getTextSize() * 0.35f;
        RectF arcTop = new RectF(cx - tr + shift, cy - tr + shift, cx + tr - shift, cy + tr - shift);
        top.reset();
        top.addArc(arcTop, 180, 180);
        c.drawTextOnPath("RÉPUBLIQUE FRANÇAISE", top, 0, 0, ringText);
        float br = tr + shift;
        RectF arcBottom = new RectF(cx - br, cy - br, cx + br, cy + br);
        bottom.reset();
        bottom.addArc(arcBottom, 180, -180);
        c.drawTextOnPath("SÉCURITÉ NATIONALE", bottom, 0, 0, ringText);
        fill.setColor(ROUGE);
        c.drawCircle(cx - tr, cy, r * 0.018f, fill);
        c.drawCircle(cx + tr, cy, r * 0.018f, fill);

        // Centre : compte à rebours, ou alerte si personne ne porte la montre.
        if (absent) {
            label.setTextSize(r * 0.115f);
            label.setColor(BLANC);
            c.drawText("AGENT", cx, cy - r * 0.04f, label);
            c.drawText("NON DÉTECTÉ", cx, cy + r * 0.12f, label);
        } else {
            digits.setTextSize(r * 0.205f);
            String time = remaining < 0 ? "--:--:--" : String.format(java.util.Locale.ROOT, "%02d:%02d:%02d",
                    remaining / 3600, remaining / 60 % 60, remaining % 60);
            c.drawText(time, cx, cy + r * 0.07f, digits);
        }
        // Filet tricolore sous les chiffres.
        float w = r * 0.42f, y = cy + r * 0.24f, h = r * 0.025f;
        fill.setColor(0xFF3B5BFF);
        c.drawRect(cx - w / 2, y, cx - w / 6, y + h, fill);
        fill.setColor(BLANC);
        c.drawRect(cx - w / 6, y, cx + w / 6, y + h, fill);
        fill.setColor(ROUGE);
        c.drawRect(cx + w / 6, y, cx + w / 2, y + h, fill);
    }
}
