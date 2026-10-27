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
 * A "High Quality" pill after the artist name on the player page, shown while
 * JioSaavn's 320 kbps copy is what you hear.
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

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static boolean shown;

    /** Injection point: MusicActivity.onCreate. */
    public static void onActivityCreated(Activity activity) {
        activityRef = new WeakReference<>(activity);
        // A recreated activity, while JioSaavn keeps playing, gets the pill once laid out.
        main.postDelayed(SaavnBadge::safeApply, 1000);
    }

    /** Shows or hides the pill. Any thread. */
    static void setShown(boolean show) {
        main.post(() -> {
            shown = show;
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
        View container = activity.findViewById(id(activity, "title_and_artist_container"));
        if (container == null) return;
        View artist = container.findViewById(id(activity, "artist"));
        if (artist == null || !(artist.getParent() instanceof LinearLayout)) return;
        LinearLayout row = (LinearLayout) artist.getParent();

        View pill = row.findViewWithTag(PILL_TAG);
        if (pill == null) {
            if (!shown) return; // Nothing to hide; leave YouTube's layout untouched.
            pill = addPill(activity, row, artist);
        }
        pill.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    private static View addPill(Activity activity, LinearLayout row, View artist) {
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
        pill.setTextColor(0xFFFFFFFF);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pill.setPadding(dp(activity, 8), dp(activity, 2), dp(activity, 8), dp(activity, 2));
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(dp(activity, 100));
        background.setColor(0x33FFFFFF); // White at 20%, over the player's dark background.
        pill.setBackground(background);
        pill.setContentDescription("High Quality: JioSaavn 320 kbps audio");

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f);
        params.setMarginStart(dp(activity, 8));
        row.addView(pill, row.indexOfChild(artist) + 1, params);
        return pill;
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
