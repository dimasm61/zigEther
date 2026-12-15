package io.github.dimasm61.zigether;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * UI-23/UI-24: system bars, display cutout and the keyboard.
 *
 * <p>From Android 15 (API 35) a window with {@code targetSdk 35} is drawn
 * edge-to-edge whether the app asks for it or not: {@code adjustResize} no
 * longer shrinks the window and the app has to consume the {@code systemBars}
 * and {@code ime} insets itself. Without this the header of every screen sat
 * under the status bar and the last form row under the navigation bar; the
 * soft keyboard covered the field being typed into and the scroll view had
 * nothing to scroll.
 *
 * <p>What this does:
 * <ul>
 *   <li>top inset becomes the header's top padding - the header keeps its own
 *       background, so the fill runs under the status bar while the text and
 *       the icons do not;</li>
 *   <li>side insets become the page's left/right padding (landscape, camera
 *       cutout);</li>
 *   <li>bottom inset is {@code max(navigationBars, ime)} - the pinned bottom
 *       rows (buttons, status card) stay above both;</li>
 *   <li>while the keyboard is up, a filler of the same height is appended to
 *       the scrolling content, so the last field can be pulled above the
 *       middle of the visible area instead of sitting at its very edge. The
 *       filler is zero height when the keyboard is down: the layout returns
 *       exactly to where it was.</li>
 * </ul>
 *
 * <p>Below API 30 nothing changes: the system hands a window that already fits
 * the bars its remaining (zero) insets, and {@code adjustResize} still resizes
 * for the keyboard. TV and e-ink have no bars to speak of; there this is a
 * no-op. {@code fitsSystemWindows} is never used together with this, or the
 * padding would be applied twice.
 */
final class Insets {

    /** Marks the zero-height view that absorbs the keyboard height. */
    private static final Object FILLER_TAG = new Object();

    private Insets() {
    }

    /**
     * B5: keeps the keyboard filler as the last child of the scrolling content.
     *
     * <p>{@link #apply} runs before the screen builds its content, so the
     * filler used to end up *above* the form on a phone: the empty stripe
     * pushed the form up (and out of the scroll position) instead of padding
     * the bottom. Every screen that adds content after apply() calls this once
     * its content is in place.
     */
    static void keepFillerLast(ViewGroup content) {
        if (content == null) {
            return;
        }
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child.getTag() == FILLER_TAG) {
                if (i != content.getChildCount() - 1) {
                    content.removeViewAt(i);
                    content.addView(child);
                }
                return;
            }
        }
    }

    /**
     * @param page     root view of the screen
     * @param header   fixed top bar (its top padding absorbs the status bar);
     *                 null on screens without one - the page takes the inset
     * @param scroller scrolling content that should get the keyboard filler;
     *                 null when the screen has no editable field
     */
    static void apply(Activity a, View page, View header, ScrollView scroller) {
        if (page == null || Build.VERSION.SDK_INT < 20) {
            return;
        }
        View top = header != null ? header : page;
        View filler = null;
        if (scroller != null && scroller.getChildCount() > 0) {
            filler = new View(a);
            filler.setTag(FILLER_TAG);
            View content = scroller.getChildAt(0);
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (lp instanceof LinearLayout.LayoutParams) {
                filler.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0));
            } else {
                filler.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0));
            }
            // appended after the form: it is the only thing that grows
            ((ViewGroup) content).addView(filler);
        }
        InsetsListener.install(page, top, filler);
    }

    /**
     * UI-24 on every API: the keyboard opens, the window shrinks (adjustResize
     * below API 30) or the padding changes (API 30+), and the field the user is
     * typing into can end up behind the keyboard - on a landscape tablet the
     * form area above the keyboard is a couple of rows high. When the visible
     * frame really shrinks, the focused field is scrolled into view.
     */
    static void followFocusWhenShrunk(Activity a) {
        if (Build.VERSION.SDK_INT < 16) {
            return;
        }
        a.getWindow().getDecorView().getViewTreeObserver()
                .addOnGlobalLayoutListener(new ShrinkWatcher(a));
    }

    private static final class ShrinkWatcher implements ViewTreeObserver.OnGlobalLayoutListener {
        private final Activity activity;
        private int lastVisible = -1;

        ShrinkWatcher(Activity activity) {
            this.activity = activity;
        }

        @Override
        public void onGlobalLayout() {
            View decor = activity.getWindow().getDecorView();
            Rect frame = new Rect();
            decor.getWindowVisibleDisplayFrame(frame);
            int visible = frame.height();
            // a keyboard takes a real bite out of the window; a few pixels are
            // the status bar settling
            if (lastVisible > 0 && visible < lastVisible - 120) {
                final View focused = activity.getCurrentFocus();
                if (focused != null) {
                    focused.post(new Runnable() {
                        @Override
                        public void run() {
                            focused.requestRectangleOnScreen(new Rect(
                                    0, 0, focused.getWidth(), focused.getHeight()), true);
                        }
                    });
                }
            }
            lastVisible = visible;
        }
    }

    /** Applies one inset snapshot; kept out of the activity for testability. */
    @android.annotation.TargetApi(20)
    private static final class InsetsListener implements View.OnApplyWindowInsetsListener {

        private final View page;
        private final View top;
        private final View filler;
        private final int pageLeft;
        private final int pageRight;
        private final int pageBottom;
        private final int topBase;

        static void install(View page, View top, View filler) {
            page.setOnApplyWindowInsetsListener(new InsetsListener(page, top, filler));
            page.requestApplyInsets();
        }

        InsetsListener(View page, View top, View filler) {
            this.page = page;
            this.top = top;
            this.filler = filler;
            this.pageLeft = page.getPaddingLeft();
            this.pageRight = page.getPaddingRight();
            this.pageBottom = page.getPaddingBottom();
            this.topBase = top.getPaddingTop();
        }

        @Override
        public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
            int left = 0;
            int topInset = 0;
            int right = 0;
            int bottom = 0;
            int ime = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars =
                        insets.getInsets(WindowInsets.Type.systemBars());
                if (bars != null) {
                    left = bars.left;
                    topInset = bars.top;
                    right = bars.right;
                    bottom = bars.bottom;
                }
                android.graphics.Insets kb = insets.getInsets(WindowInsets.Type.ime());
                if (kb != null) {
                    ime = kb.bottom;
                }
            } else {
                // API 20..29: adjustResize still works for the keyboard and the
                // window frame already accounts for the bars (usually zero here)
                left = insets.getSystemWindowInsetLeft();
                topInset = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }

            top.setPadding(top.getPaddingLeft(), topBase + topInset,
                    top.getPaddingRight(), top.getPaddingBottom());
            int bottomInset = Math.max(bottom, ime);
            page.setPadding(pageLeft + left, page.getPaddingTop(),
                    pageRight + right, pageBottom + bottomInset);

            if (filler != null) {
                ViewGroup.LayoutParams lp = filler.getLayoutParams();
                int wanted = Math.max(0, ime);
                if (lp != null && lp.height != wanted) {
                    lp.height = wanted;
                    filler.setLayoutParams(lp);
                }
                if (ime > 0) {
                    scrollFocusedIntoView();
                }
            }
            // consumed: nothing below us needs the same numbers again
            return insets.consumeSystemWindowInsets();
        }

        /** Keeps the field being typed into visible above the keyboard. */
        private void scrollFocusedIntoView() {
            final View focused = page.findFocus();
            if (focused == null || focused == page) {
                return;
            }
            focused.post(new Runnable() {
                @Override
                public void run() {
                    focused.requestRectangleOnScreen(
                            new Rect(0, 0, focused.getWidth(), focused.getHeight()), false);
                }
            });
        }
    }
}