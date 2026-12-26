package org.higurashi.aplus.lab;

import java.util.HashMap;
import java.util.Map;

final class FrameControls {
    interface Sink {
        void timer(boolean arm);
        void tap(int page, boolean typing);
        void menu();
        void rightClick();
        void history();
        void hold(boolean down);

        default void hold(boolean down, long epoch) { hold(down); }
    }

    private static final long JOIN_MS = 80, PAIR_TAP_MS = 215;
    private static final float TAP_SLOP = 18f, HISTORY_DISTANCE = 44f;

    private static final class Pointer {
        final float x, y;
        final long downTime;
        boolean moved;

        Pointer(float x, float y, long downTime) {
            this.x = x;
            this.y = y;
            this.downTime = downTime;
        }

        void move(float x, float y) {
            if (Math.hypot(x - this.x, y - this.y) > TAP_SLOP) moved = true;
        }
    }

    private final Sink sink;
    private final Map<Integer, Pointer> active = new HashMap<>();
    private Pointer first;
    private int contacts, page;
    private boolean typing, pairCandidate, dragClaimed, held, accepting = true, busy, gestureEligible;
    private long holdEpoch;

    FrameControls(Sink sink) { this.sink = sink; }

    void pointerDown(int id, float x, float y, long time, int currentPage, boolean writing) {
        if (active.containsKey(id)) return;
        Pointer pointer = new Pointer(x, y, time);
        if (active.isEmpty()) {
            first = pointer;
            page = currentPage;
            typing = writing;
            gestureEligible = accepting && !busy;
        }
        active.put(id, pointer);
        // Count arrivals until the last pointer is gone, including a replacement finger.
        contacts++;
        if (contacts == 2) {
            long gap = time - first.downTime;
            pairCandidate = !first.moved && gap >= 0 && gap <= JOIN_MS;
        } else if (contacts > 2) {
            pairCandidate = false;
        }
        syncHold();
    }

    void pointerMove(int id, float x, float y) {
        Pointer pointer = active.get(id);
        if (pointer == null) return;
        pointer.move(x, y);
        if (pointer.moved) pairCandidate = false;
    }

    void pointerUp(int id, float x, float y, long time) {
        Pointer pointer = active.remove(id);
        if (pointer == null) return;
        pointer.move(x, y);
        if (pointer.moved) pairCandidate = false;
        syncHold();
        if (!active.isEmpty()) return;

        boolean dispatch = accepting && !busy && !dragClaimed && gestureEligible;
        long duration = time - first.downTime;
        boolean right = contacts == 2 && pairCandidate && duration >= 0 && duration <= PAIR_TAP_MS;
        boolean single = contacts == 1;
        float dx = Math.abs(x - first.x), dy = Math.abs(y - first.y);
        clearGesture();
        if (!dispatch) return;
        if (right) sink.rightClick();
        else if (single && dy > HISTORY_DISTANCE && dy > dx) sink.history();
        else if (single && !pointer.moved) sink.tap(page, typing);
    }

    void claimDrag() { dragClaimed = true; syncHold(); }

    private void syncHold() {
        if (accepting && !busy && !dragClaimed && active.size() >= 3) pressHold();
        else releaseHold();
    }

    private void pressHold() {
        if (held) return;
        held = true;
        sink.hold(true, ++holdEpoch);
    }

    private void releaseHold() {
        if (!held) return;
        held = false;
        sink.hold(false, holdEpoch);
    }

    private void clearGesture() {
        first = null;
        contacts = 0;
        pairCandidate = false;
        dragClaimed = false;
        gestureEligible = false;
    }

    void suspendSurface() {
        gestureEligible = false;
        dragClaimed = false;
        syncHold();
    }

    void cancel() {
        active.clear();
        gestureEligible = false;
        dragClaimed = false;
        syncHold();
        clearGesture();
    }

    void setAccepting(boolean value) {
        accepting = value;
        if (!value) gestureEligible = false;
        syncHold();
    }
    void setBusy(boolean value) {
        busy = value;
        if (value) gestureEligible = false;
        syncHold();
    }
    void busyFrame() { }

    // Legacy callers had only pointer counts, which cannot identify a right-click pair.
    void down(float x, float y, long t, int p, boolean w) { pointerDown(0, x, y, t, p, w); }
    void pointers(int count) {
        if (count > 1) { contacts = Math.max(contacts, 3); pairCandidate = false; }
        if (count >= 3 && accepting && !busy && !dragClaimed) pressHold();
        if (count < 3) releaseHold();
        if (count == 0 && active.isEmpty()) clearGesture();
    }
    void move(float x, float y) { pointerMove(0, x, y); }
    void up(float x, float y, long t) { pointerUp(0, x, y, t); }
    void fire() { }
    void reset() { cancel(); }

    static boolean queueTick(boolean available, boolean continuous, boolean inFlight, boolean queued) {
        return available && !queued && (continuous || !inFlight);
    }

    // Deadlines apply only to quiet replay polling and lip-only frames.
    static long tickDelay(boolean history, boolean lipOnly, long elapsed) {
        long cadence = history ? 40 : lipOnly ? 30 : 0;
        return Math.max(0, cadence - elapsed);
    }

    static boolean hiddenMenuEdge(float x, float y, float width) {
        return x >= width - 34 && x < width && y >= 428 && y < 480;
    }

    static boolean dismissOnBack(boolean cancelable, int screen) { return cancelable || screen == 1; }

    static int prefix(String text, int count) {
        int i = 0;
        while (i < text.length()) {
            int codePoint = text.codePointAt(i);
            if (codePoint != '\r' && codePoint != '\n' && count-- <= 0) break;
            i += Character.charCount(codePoint);
        }
        return i;
    }

    static final class Viewport {
        final int left, top, width, height;

        Viewport(int w, int h, float logicalWidth) {
            float scale = Math.min(w / logicalWidth, h / 480f);
            width = Math.round(logicalWidth * scale);
            height = Math.round(480 * scale);
            left = (w - width) / 2;
            top = (h - height) / 2;
        }

        int menuBar(int size) { return left >= size ? 1 : top >= size ? 2 : 0; }
    }
}
