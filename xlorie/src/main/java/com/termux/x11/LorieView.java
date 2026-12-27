package com.termux.x11;

import static java.nio.charset.StandardCharsets.UTF_8;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PointF;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.Editable;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.Choreographer;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.CursorAnchorInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;
import android.widget.FrameLayout;

import com.termux.x11.input.InputStub;

import java.util.Set;

/**
 * Displays the X server's screen and feeds it input.
 *
 * Adapted from Termux:X11's {@code LorieView} (GPL-3.0): without
 * {@code MainActivity}, preferences or binder. Once {@link XlorieServer} is
 * ready the view connects to it by itself, at native resolution.
 *
 * Use on the main thread only. Without a connection, input is dropped.
 */
@SuppressLint("ViewConstructor")
public class LorieView extends FrameLayout implements InputStub {
    /** Text exchanged with the X11 {@code CLIPBOARD} selection, delivered on the main thread. */
    public interface ClipboardListener {
        void onClipboardText(byte[] utf8);
    }

    private static final long CONNECT_POLL_MS = 250;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final InputMethodManager imm =
            (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
    private long mNativeContext;
    private boolean keyboardRequested = false;

    private ClipboardListener clipboardListener;
    private boolean clipboardSyncEnabled = false;
    private boolean clipboardSyncAll = false;
    /** The last text offered to X clients, handed over when one asks for it. */
    private byte[] clipboardOffer;

    private int screenWidth = 0, screenHeight = 0;
    private int displayScale = 100;
    private float zoom = 1.f, zoomCentreX = 0.f, zoomCentreY = 0.f;
    private Runnable typedListener;
    private final Rect viewport = new Rect();
    private final Rect inputViewport = new Rect();
    private float inputSourceLeft = 0.f, inputSourceTop = 0.f;
    private float inputSourceWidth = 0.f, inputSourceHeight = 0.f;

    /** A SurfaceView which only punches its hole where there is picture. */
    @SuppressLint({"MissingSuperCall", "ViewConstructor"})
    private static class HoleSurfaceView extends SurfaceView {
        private final Rect hole = new Rect();
        private final int[] location = new int[2];

        HoleSurfaceView(Context context) { super(context); }

        void setHole(Rect rect) {
            if (hole.equals(rect))
                return;

            hole.set(rect);
            invalidate();
        }

        private void punchHole(Canvas canvas) {
            if (hole.isEmpty())
                return;

            canvas.save();
            canvas.clipRect(hole);
            canvas.drawColor(0, PorterDuff.Mode.CLEAR);
            canvas.restore();
        }

        @Override public void draw(Canvas canvas) { punchHole(canvas); }
        @Override protected void dispatchDraw(Canvas canvas) { punchHole(canvas); }

        @Override
        public boolean gatherTransparentRegion(Region region) {
            if (region != null && !hole.isEmpty()) {
                getLocationInWindow(location);
                region.op(location[0] + hole.left, location[1] + hole.top, location[0] + hole.right, location[1] + hole.bottom, Region.Op.UNION);
            }
            return true;
        }
    }

    private final HoleSurfaceView pictureView;
    private final HoleSurfaceView cursorView;
    private final int[] cursorState = new int[6];
    private final int[] cursorLocation = new int[2];
    private final Rect cursorCrop = new Rect(), cursorFrame = new Rect(), appliedCursorFrame = new Rect();
    private final SurfaceControl.Transaction cursorTransaction =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? new SurfaceControl.Transaction() : null;
    private final Choreographer.FrameCallback cursorPlacer = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            placeCursor();
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private final Runnable connector = new Runnable() {
        @Override public void run() {
            if (!connected() && XlorieServer.INSTANCE.isReady()) {
                int fd = XlorieServer.INSTANCE.openConnection();
                if (fd >= 0) {
                    connect(fd);
                    onServerConnected();
                }
            }
            mainHandler.postDelayed(this, CONNECT_POLL_MS);
        }
    };

    public LorieView(Context context) { this(context, null); }

    public LorieView(Context context, AttributeSet attrs) {
        super(context, attrs);
        XlorieNative.load();
        pictureView = new HoleSurfaceView(context);
        cursorView = new HoleSurfaceView(context);
        pictureView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {}

            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                XlorieServer.INSTANCE.windowChanged(holder.getSurface());
                updateViewport();
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                XlorieServer.INSTANCE.windowChanged(null);
            }
        });
        cursorView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {}

            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                XlorieServer.INSTANCE.cursorWindowChanged(holder.getSurface());
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                XlorieServer.INSTANCE.cursorWindowChanged(null);
            }
        });
        cursorView.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        cursorView.setZOrderMediaOverlay(true);
        addView(pictureView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(cursorView, new LayoutParams(32, 32));
        mNativeContext = nativeInit();

        setFocusable(true);
        setFocusableInTouchMode(true);

        // A focusable view without a focus state would get the system's highlight over the desktop.
        setBackground(new ColorDrawable(Color.TRANSPARENT) {
            @Override public boolean isStateful() { return true; }
            @Override public boolean hasFocusStateSpecified() { return true; }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mNativeContext == 0)
            mNativeContext = nativeInit();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER | InputDevice.SOURCE_CLASS_TRACKBALL);
        Choreographer.getInstance().postFrameCallback(cursorPlacer);
        mainHandler.post(connector);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mainHandler.removeCallbacks(connector);
        Choreographer.getInstance().removeFrameCallback(cursorPlacer);
        nativeDestroy(mNativeContext);
        mNativeContext = 0;
    }

    /** Hands a new connection everything the server has missed. */
    private void onServerConnected() {
        Surface surface = pictureView.getHolder().getSurface();
        Surface cursorSurface = cursorView.getHolder().getSurface();
        XlorieServer.INSTANCE.windowChanged(surface != null && surface.isValid() ? surface : null);
        XlorieServer.INSTANCE.cursorWindowChanged(cursorSurface != null && cursorSurface.isValid() ? cursorSurface : null);
        updateViewport();
        setClipboardSyncEnabled(mNativeContext, clipboardSyncEnabled, clipboardSyncAll);
        if (clipboardSyncEnabled && clipboardOffer != null)
            sendClipboardAnnounce(mNativeContext);
    }

    /** Hands the server a connected client socket; the view takes ownership of {@code fd}. */
    public void connect(int fd) { connect(mNativeContext, fd); }

    /** True while attached to the X server. */
    public boolean connected() { return connected(mNativeContext); }

    // ---- Picture --------------------------------------------------------------------

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        updateViewport();
    }

    /** Makes everything on the X screen {@code percent} as large, by giving it fewer pixels. */
    public void setDisplayScale(int percent) {
        if (percent == displayScale || percent < 100)
            return;
        displayScale = percent;
        updateViewport();
    }

    private void updateViewport() {
        int width = getMeasuredWidth(), height = getMeasuredHeight();
        if (width <= 0 || height <= 0)
            return;

        // The X screen follows the view; libxcvt rounds mode widths down to a multiple of 8.
        int scaledWidth = width * 100 / displayScale;
        screenWidth = Math.max(8, scaledWidth - scaledWidth % 8);
        screenHeight = Math.max(8, height * 100 / displayScale);
        if (screenWidth == 1360 && screenHeight == 768)
            screenWidth = 1366;

        int drawW = width, drawH = height;
        if (drawW > drawH * screenWidth / screenHeight)
            drawW = drawH * screenWidth / screenHeight;
        else
            drawH = drawW * screenHeight / screenWidth;
        int left = (width - drawW) / 2, top = (height - drawH) / 2;

        viewport.set(left, top, left + drawW, top + drawH);
        inputViewport.set(viewport);
        inputSourceLeft = inputSourceTop = 0.f;
        inputSourceWidth = screenWidth;
        inputSourceHeight = screenHeight;
        pictureView.setHole(inputViewport);

        setViewport(mNativeContext, viewport.left, viewport.top, viewport.width(), viewport.height(), screenWidth, screenHeight, 0);

        Display display = getDisplay();
        int framerate = (int) (display != null ? display.getRefreshRate() : 30);
        String name = display == null || display.getDisplayId() == Display.DEFAULT_DISPLAY ? "builtin" : "external";
        sendWindowChange(mNativeContext, screenWidth, screenHeight, framerate, name);
    }

    /** Called from native code: the part of the screen the renderer is showing changed. */
    @SuppressWarnings("unused")
    private void setRendererViewport(int left, int top, int width, int height,
                                     float sourceLeft, float sourceTop, float sourceWidth, float sourceHeight) {
        mainHandler.post(() -> {
            inputViewport.set(left, top, left + width, top + height);
            inputSourceLeft = sourceLeft;
            inputSourceTop = sourceTop;
            inputSourceWidth = sourceWidth;
            inputSourceHeight = sourceHeight;
            pictureView.setHole(inputViewport);
        });
    }

    /** The renderer draws the pointer into its own surface; this moves that surface along. */
    private void placeCursor() {
        if (mNativeContext == 0 || inputSourceWidth <= 0.f || inputSourceHeight <= 0.f || !getCursorState(mNativeContext, cursorState))
            return;

        float scaleX = inputViewport.width() / inputSourceWidth, scaleY = inputViewport.height() / inputSourceHeight;
        int w = Math.max(32, (Math.round(cursorState[4] * scaleX) + 31) / 32 * 32);
        int h = Math.max(32, (Math.round(cursorState[5] * scaleY) + 31) / 32 * 32);
        ViewGroup.LayoutParams params = cursorView.getLayoutParams();
        if (params.width != w || params.height != h) {
            params.width = w;
            params.height = h;
            cursorView.setLayoutParams(params);
        }
        cursorView.setTranslationX(Math.round(inputViewport.left + (cursorState[0] - cursorState[2] - inputSourceLeft) * scaleX));
        cursorView.setTranslationY(Math.round(inputViewport.top + (cursorState[1] - cursorState[3] - inputSourceTop) * scaleY));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            moveCursorSurface(w, h);
    }

    /** Applies the position SurfaceView may hold until the next frame of the window. */
    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private void moveCursorSurface(int w, int h) {
        SurfaceControl surface = cursorView.getSurfaceControl();
        cursorView.getLocationInWindow(cursorLocation);
        cursorCrop.set(0, 0, w, h);
        cursorFrame.set(cursorCrop);
        cursorFrame.offset(cursorLocation[0], cursorLocation[1]);
        if (surface == null || !surface.isValid() || cursorFrame.equals(appliedCursorFrame))
            return;

        appliedCursorFrame.set(cursorFrame);
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R)
            pictureView.invalidate();
        else
            setCursorGeometry(surface);
    }

    // setGeometry is deprecated in favour of calls which need API 33.
    @SuppressWarnings("deprecation")
    private void setCursorGeometry(SurfaceControl surface) {
        cursorTransaction.setGeometry(surface, cursorCrop, cursorFrame, Surface.ROTATION_0).apply();
    }

    // ---- Zoom -----------------------------------------------------------------------

    /** Where the view's point ({@code x}, {@code y}) lies on the X screen. */
    public PointF toScreen(float x, float y) {
        if (inputViewport.isEmpty())
            return new PointF(0.f, 0.f);
        float sx = inputSourceLeft + (x - inputViewport.left) * inputSourceWidth / inputViewport.width();
        float sy = inputSourceTop + (y - inputViewport.top) * inputSourceHeight / inputViewport.height();
        return new PointF(Math.max(0.f, Math.min(sx, screenWidth - 1)), Math.max(0.f, Math.min(sy, screenHeight - 1)));
    }

    public boolean isZoomed() { return zoom > 1.f; }

    /** Magnifies the picture by {@code factor} about the view's point ({@code x}, {@code y}). */
    public void zoomBy(float factor, float x, float y) {
        if (screenWidth <= 0 || inputViewport.isEmpty())
            return;
        PointF focus = toScreen(x, y);
        zoom = Math.max(1.f, Math.min(zoom * factor, 5.f));
        // Keep what is under the fingers under the fingers.
        zoomCentreX = focus.x + (inputViewport.exactCenterX() - x) * screenWidth / zoom / inputViewport.width();
        zoomCentreY = focus.y + (inputViewport.exactCenterY() - y) * screenHeight / zoom / inputViewport.height();
        applyZoom();
    }

    /** Moves a magnified picture along with a finger which travelled ({@code dx}, {@code dy}). */
    public void panBy(float dx, float dy) {
        if (!isZoomed() || inputViewport.isEmpty())
            return;
        zoomCentreX -= dx * screenWidth / zoom / inputViewport.width();
        zoomCentreY -= dy * screenHeight / zoom / inputViewport.height();
        applyZoom();
    }

    /** Whether a magnified picture moves by itself to keep the pointer in sight. */
    public void setFollowPointer(boolean follow) {
        if (mNativeContext != 0)
            setFollowCursorPan(mNativeContext, follow);
    }

    private void applyZoom() {
        float halfWidth = screenWidth / zoom / 2.f, halfHeight = screenHeight / zoom / 2.f;
        zoomCentreX = Math.max(halfWidth, Math.min(zoomCentreX, screenWidth - halfWidth));
        zoomCentreY = Math.max(halfHeight, Math.min(zoomCentreY, screenHeight - halfHeight));
        setRendererZoom(mNativeContext, Math.round(zoom * 100));
        setZoomAnchor(mNativeContext, zoomCentreX, zoomCentreY, .5f, .5f);
    }

    /** Called after each piece of typing, so that one-shot modifiers can be let go. */
    public void setOnTypedListener(Runnable listener) { typedListener = listener; }

    private void typed() {
        if (typedListener != null)
            typedListener.run();
    }

    // ---- Pointer and keys -----------------------------------------------------------

    @Override
    public void sendMouseEvent(float x, float y, int whichButton, boolean buttonDown, boolean relative) {
        sendMouseEvent(mNativeContext, x, y, whichButton, buttonDown, relative);
    }

    @Override
    public void sendMouseWheelEvent(float deltaX, float deltaY) {
        sendMouseEvent(deltaX, deltaY, InputStub.BUTTON_SCROLL, false, true);
    }

    /** {@code keyCode} is a {@code KEY_*} evdev code; {@code scanCode} stands in when it is 0. */
    @Override
    public boolean sendKeyEvent(int scanCode, int keyCode, boolean keyDown) {
        int evdev = keyCode != 0 ? keyCode : scanCode;
        if (evdev == 0 || !connected())
            return false;
        // The native side takes an evdev code in the scan code position.
        boolean sent = sendKeyEvent(mNativeContext, evdev, 0, keyDown);
        // Modifiers: ctrl, shift, alt, meta, left and right.
        if (!keyDown && evdev != 29 && evdev != 97 && evdev != 42 && evdev != 54
                && evdev != 56 && evdev != 100 && evdev != 125 && evdev != 126)
            typed();
        return sent;
    }

    @Override
    public void sendTextEvent(byte[] utf8Bytes) {
        sendTextEvent(mNativeContext, utf8Bytes);
        typed();
    }

    /** A key as Android reports it; the native side maps key codes which carry no scan code. */
    private boolean sendAndroidKey(int keyCode, int scanCode, boolean down) {
        if ((keyCode == KeyEvent.KEYCODE_UNKNOWN && scanCode == 0) || !connected())
            return false;
        boolean sent = sendKeyEvent(mNativeContext, scanCode, keyCode, down);
        if (!down && !KeyEvent.isModifierKey(keyCode))
            typed();
        return sent;
    }

    private static boolean belongsToAndroid(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_APP_SWITCH:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                return true;
            default:
                return false;
        }
    }

    private boolean handleKey(KeyEvent event, boolean down) {
        if (belongsToAndroid(event.getKeyCode()))
            return false;

        // Soft keyboards send symbols like '@' as key events with no key of their own on a
        // US layout; those go as text.
        int unicode = event.getUnicodeChar();
        if (event.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD && unicode >= ' '
                && (unicode & KeyCharacterMap.COMBINING_ACCENT) == 0
                && !event.isCtrlPressed() && !event.isAltPressed() && !event.isMetaPressed()) {
            if (down)
                sendTextEvent(new String(Character.toChars(unicode)).getBytes(UTF_8));
            return connected();
        }
        return sendAndroidKey(event.getKeyCode(), event.getScanCode(), down);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        return handleKey(event, true) || super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        return handleKey(event, false) || super.onKeyUp(keyCode, event);
    }

    private static final Set<Integer> IME_BUGGY_KEYS = Set.of(
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_CTRL_RIGHT,
            KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_SHIFT_RIGHT
    );

    private final Handler keyReleaseHandler = new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message msg) {
            if (msg.what != 0)
                sendAndroidKey(msg.what, 0, false);
        }
    };

    @Override
    public boolean dispatchKeyEventPreIme(KeyEvent event) {
        if (IME_BUGGY_KEYS.contains(event.getKeyCode())) {
            keyReleaseHandler.removeMessages(event.getKeyCode());

            // Some IMEs swallow the release of these keys (CTRL+Backspace), so send it
            // ourselves unless dispatchKeyEvent sees it arrive.
            if (event.getAction() == KeyEvent.ACTION_UP)
                keyReleaseHandler.sendEmptyMessageDelayed(event.getKeyCode(), 50);
        }
        return super.dispatchKeyEventPreIme(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (IME_BUGGY_KEYS.contains(event.getKeyCode()) && event.getAction() == KeyEvent.ACTION_UP)
            keyReleaseHandler.removeMessages(event.getKeyCode());
        return super.dispatchKeyEvent(event);
    }

    // ---- Soft keyboard --------------------------------------------------------------

    /** Shows or hides the soft keyboard for this view, the same way focusing an editable would. */
    public void setKeyboardVisible(boolean visible) {
        keyboardRequested = visible;
        if (visible) {
            requestFocus();
            imm.showSoftInput(this, 0);
        } else
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
    }

    public void toggleKeyboardVisible() {
        boolean visible = keyboardRequested;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsets insets = getRootWindowInsets();
            visible = insets != null && insets.isVisible(WindowInsets.Type.ime());
        }
        setKeyboardVisible(!visible);
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_NORMAL;
        outAttrs.actionLabel = "↵";
        // IME_ACTION_NONE would make newlines impossible to type on some keyboards.
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN;
        return inputConnection;
    }

    private final InputConnection inputConnection = new BaseInputConnection(this, false) {
        private CharSequence currentComposingText = null;

        // There is no way to inspect X windows for the text being edited.
        @Override public Editable getEditable() {
            return null;
        }

        // Negative once the connection has been finished by the InputMethodManager.
        private int batchEditNesting = 0;

        @Override
        public boolean beginBatchEdit() {
            synchronized (this) {
                if (batchEditNesting >= 0) {
                    batchEditNesting++;
                    if (batchEditNesting == 1) {
                        resetCursorPosition = false;
                        requestedPos = -1;
                    }
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean endBatchEdit() {
            synchronized (this) {
                if (batchEditNesting > 0) {
                    batchEditNesting--;
                    if (batchEditNesting == 0) {
                        sendCursorPosition();
                        requestedPos = -1;
                    }
                    return batchEditNesting > 0;
                }
            }
            return false;
        }

        // A fake cursor position, for the IME's cursor control.
        private int currentPos = 1, requestedPos;
        private boolean resetCursorPosition;

        private void sendCursorPosition() {
            if (resetCursorPosition) {
                imm.updateSelection(LorieView.this, -1, -1, -1, -1);
                currentPos = 1;
            }
            imm.updateSelection(LorieView.this, currentPos, currentPos, -1, -1);
        }

        // IME cursor control needs something around the cursor. Gboard stops suggesting
        // after a period, and tries to delete a trailing space.
        @Override public CharSequence getTextBeforeCursor(int length, int flags) { return " "; }
        @Override public CharSequence getTextAfterCursor(int length, int flags) { return " "; }
        @Override public boolean setComposingRegion(int start, int end) { return true; }

        @Override
        public SurroundingText getSurroundingText(int beforeLength, int afterLength, int flags) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                return new SurroundingText(beforeLength == 0 || afterLength == 0 ? " " : "  ", 1, 1, -1);
            return null;
        }

        private void tapKey(int evdev) {
            LorieView.this.sendKeyEvent(0, evdev, true);
            LorieView.this.sendKeyEvent(0, evdev, false);
        }

        @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            if (requestedPos != -1 && requestedPos > currentPos && beforeLength > 0) {
                // The IME is removing the fake space; no key for that.
                requestedPos -= beforeLength;
                return true;
            }

            // Most likely a physical backspace: cancel its pending release.
            if (beforeLength == 1 && batchEditNesting > 0)
                keyReleaseHandler.removeMessages(KeyEvent.KEYCODE_DEL);

            for (int i = 0; i < beforeLength; i++)
                tapKey(InputStub.KEY_BACKSPACE);
            for (int i = 0; i < afterLength; i++)
                tapKey(InputStub.KEY_DELETE);

            currentPos -= beforeLength;
            if (currentPos <= 1)
                resetCursorPosition = true;

            return true;
        }

        @Override public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
            return deleteSurroundingText(beforeLength, afterLength);
        }

        /** X cannot compose text, so send it as it grows and erase what gets replaced. */
        private boolean replaceText(CharSequence newText, boolean reuse) {
            int oldLen = currentComposingText != null ? currentComposingText.length() : 0;
            int newLen = newText != null ? newText.length() : 0;
            if (oldLen > 0 && newLen > 0 && (currentComposingText.toString().startsWith(newText.toString())
                    || newText.toString().startsWith(currentComposingText.toString()))) {
                for (int i = 0; i < oldLen - newLen; i++)
                    tapKey(InputStub.KEY_BACKSPACE);
                if (newLen > oldLen)
                    LorieView.this.sendTextEvent(newText.subSequence(oldLen, newLen).toString().getBytes(UTF_8));
            } else {
                for (int i = 0; i < oldLen; i++)
                    tapKey(InputStub.KEY_BACKSPACE);
                if (newText != null)
                    LorieView.this.sendTextEvent(newText.toString().getBytes(UTF_8));
            }

            currentComposingText = reuse ? newText : null;
            committedText = true;
            return true;
        }

        @Override public boolean setSelection(int start, int end) {
            // Gboard moves the cursor with setSelection; Samsung sends DPAD keys instead.
            if (batchEditNesting == 0) {
                if (start == end) {
                    if (start < 1)
                        tapKey(InputStub.KEY_LEFT);
                    else if (start > 1)
                        tapKey(InputStub.KEY_RIGHT);
                }

                imm.updateSelection(LorieView.this, -1, -1, -1, -1);
                imm.updateSelection(LorieView.this, 1, 1, -1, -1);
                currentPos = 1;
            } else if (batchEditNesting > 0 && start == end && start > currentPos) {
                requestedPos = start;
            }
            return true;
        }

        @Override public boolean setComposingText(CharSequence text, int newCursorPosition) {
            return replaceText(text, true);
        }

        @Override public boolean commitText(CharSequence text, int newPos) {
            if (newPos > 0)
                currentPos = Math.max(1, newPos - 1 + currentPos + text.length());
            else
                resetCursorPosition = true;
            if (batchEditNesting == 0)
                sendCursorPosition();

            return replaceText(text, false);
        }

        @Override public boolean finishComposingText() {
            currentComposingText = null;
            return true;
        }

        @Override public boolean sendKeyEvent(KeyEvent event) {
            return LorieView.this.dispatchKeyEvent(event);
        }

        @Override public boolean requestCursorUpdates(int cursorUpdateMode) {
            imm.updateCursorAnchorInfo(LorieView.this, new CursorAnchorInfo.Builder()
                    .setComposingText(-1, null)
                    .setSelectionRange(currentPos, currentPos)
                    .build());
            return true;
        }

        @Override public boolean requestCursorUpdates(int cursorUpdateMode, int cursorUpdateFilter) {
            return requestCursorUpdates(cursorUpdateMode);
        }
    };

    private boolean committedText = false;

    /**
     * Called from native code on X focus changes and pointer or key input, to drop the
     * IME's pending composition.
     */
    @SuppressWarnings("unused")
    void resetIme() {
        if (!committedText)
            return;

        postDelayed(() -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                imm.invalidateInput(this);
            else
                imm.restartInput(this);
        }, 10);
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        requestFocus();
    }

    // ---- Clipboard ------------------------------------------------------------------

    public void setClipboardListener(ClipboardListener listener) {
        clipboardListener = listener;
    }

    /**
     * Turns the exchange with the X11 {@code CLIPBOARD} selection on or off.
     * {@code enableAll} is passed to the server, which currently ignores it.
     */
    public void setClipboardSyncEnabled(boolean enable, boolean enableAll) {
        clipboardSyncEnabled = enable;
        clipboardSyncAll = enableAll;
        setClipboardSyncEnabled(mNativeContext, enable, enableAll);
    }

    /**
     * Offers {@code utf8} to X clients as the clipboard. The server takes the selection,
     * and the text is sent when a client pastes.
     */
    public void sendClipboardEvent(byte[] utf8) {
        clipboardOffer = utf8;
        sendClipboardAnnounce(mNativeContext);
    }

    /** Called from native code: an X client owns the clipboard and this is its text. */
    @SuppressWarnings("unused")
    private void setClipboardText(byte[] utf8) {
        if (clipboardSyncEnabled && clipboardListener != null)
            clipboardListener.onClipboardText(utf8);
    }

    /** Called from native code: an X client is pasting and waits for an answer. */
    @SuppressWarnings("unused")
    private void requestClipboard() {
        byte[] text = clipboardSyncEnabled ? clipboardOffer : null;
        sendClipboardEvent(mNativeContext, text != null ? text : new byte[0]);
    }

    /** Called from native code in answer to {@code sendSync}; nothing here sends one. */
    @SuppressWarnings("unused")
    private void onSyncReply(int serial) {}

    // ---- Native ---------------------------------------------------------------------

    // All of these are registered by JNI_OnLoad, which fails if one is not declared.
    private native long nativeInit();
    private native void nativeDestroy(long ptr);
    private native void setFiltering(long ptr, int filtering);
    private native void setClipboardSyncEnabled(long ptr, boolean enabled, boolean ignored);
    private native void sendClipboardAnnounce(long ptr);
    private native void sendClipboardEvent(long ptr, byte[] text);
    private native void sendWindowChange(long ptr, int width, int height, int framerate, String name);
    private native void setViewport(long ptr, int x, int y, int width, int height, int expectedWidth, int expectedHeight, int hiddenBottom);
    private native void setRendererZoom(long ptr, int percent);
    private native void setZoomAnchor(long ptr, float sourceX, float sourceY, float fracX, float fracY);
    private native void clearZoomAnchor(long ptr);
    private native void setFollowCursorPan(long ptr, boolean enabled);
    private native long getCursorPosition(long ptr);
    private native boolean getCursorState(long ptr, int[] state);
    private native void sendSync(long ptr, int serial);
    private static native void connect(long ptr, int fd);
    private static native boolean connected(long ptr);
    private static native void startLogcat(long ptr, int fd);
    private native void sendMouseEvent(long ptr, float x, float y, int whichButton, boolean buttonDown, boolean relative);
    private native void sendTouchEvent(long ptr, int action, int id, int x, int y);
    private native void sendStylusEvent(long ptr, float x, float y, int pressure, int tiltX, int tiltY, int orientation, int buttons, boolean eraser, boolean mouseMode);
    private native void requestStylusEnabled(long ptr, boolean enabled);
    private native void sendLockKeysState(long ptr, int state);
    private native boolean sendKeyEvent(long ptr, int scanCode, int keyCode, boolean keyDown);
    private native void sendTextEvent(long ptr, byte[] text);
    private static native long getLastInputTimestamp();
    private static native void markUserActivity();

    /** JNI_OnLoad probes through this whether the runtime honours {@code @CriticalNative}. */
    static class CriticalNativeProbe {
        static native boolean probe(long value);
    }
}
