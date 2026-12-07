package com.lulabs.consolu.term;

import android.graphics.Rect;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

/**
 * Lu Labs (Consolu, ux-fix M1): the terminal's floating text-selection toolbar shows Copy and Paste only.
 * <p>
 * The vendored Termux controller always adds a third item (id 3, "More…"); with no extra action configured it sits in
 * the overflow and opens an empty context menu, which is a dead end. The toolbar is created inside TerminalView (a
 * final, vendored class), so the screen's frame wraps the callback on its way up the view tree and drops every item
 * that isn't Copy or Paste right after the controller fills the menu. Everything else is delegated untouched,
 * including {@link ActionMode.Callback2#onGetContentRect} so the toolbar still floats next to the selection.
 * <p>
 * 1.1 (term11, UX10-18): when the screen sets a real third action (Search: the vendored extra listener), id 3 is that
 * action, not the dead "More…", and {@link #wrap(ActionMode.Callback, boolean)} keeps it.
 */
final class SelectionMenu {
    /** Menu ids used by com.termux.view.textselection.TextSelectionCursorController. */
    static final int ID_COPY = Ids.COPY, ID_PASTE = Ids.PASTE, ID_MORE = Ids.MORE;

    private SelectionMenu() {
    }

    /** True for the ids the terminal keeps. */
    static boolean keep(int itemId) {
        return Ids.keep(itemId);
    }

    /** Pure-Java part (no android.* types, so the JVM tests can load it without android.jar at run time). */
    static final class Ids {
        static final int COPY = 1, PASTE = 2, MORE = 3;

        private Ids() {
        }

        static boolean keep(int itemId) {
            return itemId == COPY || itemId == PASTE;
        }

        /** term11: {@code extraAction} = id 3 is a configured action (Search) and stays. */
        static boolean keep(int itemId, boolean extraAction) {
            return keep(itemId) || (extraAction && itemId == MORE);
        }
    }

    /** Removes every item the terminal doesn't keep. */
    static void strip(Menu menu) {
        strip(menu, false);
    }

    static void strip(Menu menu, boolean extraAction) {
        for (int i = menu.size() - 1; i >= 0; i--) {
            MenuItem it = menu.getItem(i);
            if (!Ids.keep(it.getItemId(), extraAction)) menu.removeItem(it.getItemId());
        }
    }

    static ActionMode.Callback wrap(final ActionMode.Callback d) {
        return wrap(d, false);
    }

    static ActionMode.Callback wrap(final ActionMode.Callback d, final boolean extraAction) {
        return new ActionMode.Callback2() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                boolean r = d.onCreateActionMode(mode, menu);
                strip(menu, extraAction);
                return r;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                boolean r = d.onPrepareActionMode(mode, menu);
                strip(menu, extraAction);
                return r;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                return d.onActionItemClicked(mode, item);
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                d.onDestroyActionMode(mode);
            }

            @Override
            public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
                if (d instanceof ActionMode.Callback2) ((ActionMode.Callback2) d).onGetContentRect(mode, view, outRect);
                else super.onGetContentRect(mode, view, outRect);
            }
        };
    }
}
