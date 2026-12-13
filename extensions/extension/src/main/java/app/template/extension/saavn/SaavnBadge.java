package app.template.extension.saavn;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * A "High Quality" pill after the artist name on the player page. Always there, so you
 * can tell the source at a glance: green while JioSaavn's 320 kbps copy is what you hear,
 * grey while it's YouTube's own audio.
 *
 * YouTube's layout (watch_while_layout) puts the artist in a horizontal row after the
 * subtitle badges. The pill is added at the end of that row. The row wraps its content,
 * so the pill sits right after a short artist name, and a long name is the one that
 * shrinks (it already ellipsizes) instead of pushing the pill off screen.
 */
public final class SaavnBadge {

    private SaavnBadge() {
    }

    private static final String TEXT = "High Quality";
    private static final String PILL_TAG = "ythq_saavn_pill";

    // Over the player page's dark background, whatever the app theme.
    private static final int HQ_BACKGROUND = 0xFF1E9E5A;
    private static final int HQ_TEXT = 0xFFFFFFFF;
    private static final int OFF_BACKGROUND = 0x1FFFFFFF; // White at 12%.
    private static final int OFF_TEXT = 0x80FFFFFF;       // White at 50%.

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static boolean hq;

    /** Injection point: MusicActivity.onCreate. */
    public static void onActivityCreated(Activity activity) {
        activityRef = new WeakReference<>(activity);
        // The player page is part of the activity's layout; add the pill once it's inflated.
        main.postDelayed(SaavnBadge::safeApply, 1000);
    }

    /** Green while JioSaavn plays, grey otherwise. Any thread. */
    static void setHq(boolean playingJioSaavn) {
        main.post(() -> {
            hq = playingJioSaavn;
            safeApply();
        });
    }

    private static void safeApply() {
        try {
            apply();
        } catch (Throwable ex) {
            SaavnLog.e("Badge update failed", ex);
        }
    }

    private static void apply() {
        Activity activity = activityRef.get();
        if (activity == null) return;
        View container = playerTitleContainer(activity);
        if (container == null) return;
        View artist = container.findViewById(id(activity, "artist"));
        if (artist == null || !(artist.getParent() instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) artist.getParent();

        View existing = row.findViewWithTag(PILL_TAG);
        TextView pill = existing instanceof TextView ? (TextView) existing : addPill(activity, row, artist);
        style(activity, pill);
    }

    /**
     * The player page view holding the title and the artist row.
     * 9.20.53: title_and_artist_container. 9.35.54: current_song_view (same artist row inside).
     */
    private static View playerTitleContainer(Activity activity) {
        for (String name : new String[]{"title_and_artist_container", "current_song_view"}) {
            int id = id(activity, name);
            if (id == 0) continue;
            View container = activity.findViewById(id);
            if (container != null) return container;
        }
        return null;
    }

    private static TextView addPill(Activity activity, LinearLayout row, View artist) {
        // Weight 1 in a wrap_content row: no extra space to share when everything fits,
        // so the artist keeps its width; when it does not fit, the artist gives way.
        ViewGroup.LayoutParams artistParams = artist.getLayoutParams();
        if (artistParams instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) artistParams).weight = 1f;
            artist.setLayoutParams(artistParams);
        }

        TextView pill = new TextView(activity);
        pill.setTag(PILL_TAG);
        pill.setText(TEXT);
        pill.setSingleLine(true);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pill.setPadding(dp(activity, 8), dp(activity, 2), dp(activity, 8), dp(activity, 2));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f);
        params.setMarginStart(dp(activity, 8));
        row.addView(pill, row.indexOfChild(artist) + 1, params);
        return pill;
    }

    private static void style(Activity activity, TextView pill) {
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(activity, 100));
        background.setColor(hq ? HQ_BACKGROUND : OFF_BACKGROUND);
        pill.setBackground(background);
        pill.setTextColor(hq ? HQ_TEXT : OFF_TEXT);
        pill.setContentDescription(hq
                ? "High Quality: playing JioSaavn 320 kbps audio"
                : "Playing YouTube audio");
        pill.setVisibility(View.VISIBLE);
    }

    private static int id(Activity activity, String name) {
        int id = activity.getResources().getIdentifier(name, "id", activity.getPackageName());
        if (id == 0) {
            // A renamed package keeps the original resource package name.
            id = activity.getResources().getIdentifier(name, "id", "com.google.android.apps.youtube.music");
        }
        return id;
    }

    private static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
