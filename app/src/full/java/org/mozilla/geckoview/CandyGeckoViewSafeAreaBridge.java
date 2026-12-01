package org.mozilla.geckoview;

import android.content.Context;
import androidx.core.view.WindowInsetsCompat;
import org.mozilla.gecko.util.GeckoBundle;

/**
 * Exposes an explicit safe-area override for Candy-owned native and Compose safe-area hosts.
 *
 * <p>GeckoView 155 defines the system-bar and cutout union, but reads it from an internal
 * global-layout listener. Candy owns the root inset listener and can host multiple GeckoViews, so
 * it forwards the same union to each renderer explicitly. It also sends zero when native margins
 * or a Compose safe-drawing host own the inset. Keeping this bridge in GeckoView's package provides
 * a compile-checked path without reflection. Remove it when GeckoView exposes a public per-view
 * safe-area API.
 */
public abstract class CandyGeckoViewSafeAreaBridge extends GeckoView {
    protected CandyGeckoViewSafeAreaBridge(Context context) {
        super(context);
    }

    protected final void dispatchCandySafeAreaInsets(
            int top,
            int right,
            int bottom,
            int left
    ) {
        GeckoSession session = getSession();
        GeckoDisplay display = session != null ? session.getDisplay() : null;
        if (display != null) {
            try {
                display.safeAreaInsetsChanged(top, right, bottom, left);
            } catch (RuntimeException ignored) {
                // Ignore transient detach/disposal races when GeckoView tears down its display.
            }
        }
    }

    /**
     * Forwards Candy's effective IME insets to this display. Dispatching insets to the child view
     * does not invoke GeckoView's keyboard listener, which is registered on the Activity root.
     */
    protected final void dispatchCandyWindowInsets(WindowInsetsCompat insets) {
        if (insets == null) {
            return;
        }
        GeckoSession session = getSession();
        GeckoDisplay display = session != null ? session.getDisplay() : null;
        if (display != null) {
            try {
                display.windowInsetsChanged(insets);
            } catch (RuntimeException ignored) {
                // Ignore transient detach/disposal races when GeckoView tears down its display.
            }
        }
    }

    /**
     * Asks the page to bring its focused field into view, as GeckoView does when it asks for the
     * keyboard. Candy shrinks this view for the keyboard only once the keyboard is up, after
     * GeckoView's own request, so the field could stay under the keyboard.
     */
    protected final void zoomCandyFocusedInput() {
        GeckoSession session = getSession();
        if (session == null) {
            return;
        }
        try {
            org.mozilla.gecko.EventDispatcher dispatcher = session.getEventDispatcher();
            if (dispatcher == null) {
                return;
            }
            GeckoBundle bundle = new GeckoBundle();
            bundle.putBoolean("force", true);
            dispatcher.dispatch("GeckoView:ZoomToInput", bundle);
        } catch (RuntimeException ignored) {
            // Ignore transient close races on GeckoSession.
        }
    }
}
