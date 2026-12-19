package com.droidbridge.helper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.json.JSONObject;

/**
 * Resident virtual-display (shadow screen) holder.
 *
 * <p>Protocol: one JSON object per stdin line, one JSON object per stdout line.
 * Commands: create {width,height,density_dpi}, destroy, status,
 * screenshot {path}, inject {kind:tap|swipe|key, x,y,x2,y2,duration_ms,key_code}.
 * The process must stay alive for the virtual display to exist; the Rust daemon
 * owns this child and restarts it on demand.
 */
final class VirtualDisplayHelper {
    private static VirtualDisplay display;
    private static ImageReader reader;
    private static HandlerThread thread;
    private static int displayId = -1;
    private static int width;
    private static int height;
    private static int displayFlags;
    private static boolean trustedDisplay;
    private static PowerManager.WakeLock wakeLock;

    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        String line;
        while ((line = in.readLine()) != null) {
            JSONObject req;
            try {
                req = new JSONObject(line);
            } catch (Exception e) {
                reply(new JSONObject().put("ok", false).put("error", "bad_json"));
                continue;
            }
            try {
                reply(handle(req));
            } catch (Throwable e) {
                reply(new JSONObject().put("ok", false)
                    .put("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        }
        destroy();
    }

    private static void reply(JSONObject obj) {
        System.out.println(obj.toString());
        System.out.flush();
    }

    static JSONObject handle(JSONObject req) throws Exception {
        String cmd = req.optString("cmd");
        if (cmd.isEmpty()) cmd = req.optString("operation").replace("virtual_display_", "");
        switch (cmd) {
            case "create": return create(req);
            case "destroy": destroy(); return status();
            case "status": return status();
            case "screenshot": return screenshot(req.getString("path"));
            case "inject": return inject(req);
            default: return new JSONObject().put("ok", false).put("error", "unknown_cmd");
        }
    }

    /**
     * Never call ActivityThread.systemMain() here: inside the resident helper
     * (plain app_process, no ActivityThread) it kills the process, which the
     * daemon sees as transport EOF. Prefer the existing thread if one is
     * present; otherwise create the display straight through the display
     * service binder (scrcpy-style), which needs no Context at all.
     */
    private static Context existingSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object threadObj = at.getMethod("currentActivityThread").invoke(null);
            if (threadObj == null) return null;
            return (Context) at.getMethod("getSystemContext").invoke(threadObj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // --- Virtual-display flags (blocker 1) ---------------------------------
    //
    // Verified against AOSP DisplayManager.java (android15-release):
    //   VIRTUAL_DISPLAY_FLAG_PUBLIC           = 1 << 0  (public SDK)
    //   VIRTUAL_DISPLAY_FLAG_PRESENTATION     = 1 << 1  (public SDK)
    //   VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY = 1 << 3  (public SDK)
    //   VIRTUAL_DISPLAY_FLAG_TRUSTED          = 1 << 10 (@SystemApi/@hide,
    //       NOT in the public android.jar, so it must be resolved by
    //       reflection at runtime with this literal as fallback)
    // WARNING: 1 << 11 is VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP, NOT
    // OWN_CONTENT_ONLY. Using 1 << 11 for own-content-only would silently
    // put the display in a separate DisplayGroup instead of stopping it
    // mirroring the default display.
    private static final int FLAG_TRUSTED_FALLBACK = 1 << 10;
    private static final int FLAG_OWN_CONTENT_ONLY_FALLBACK = 1 << 3;

    /** Resolve a DisplayManager flag by name at runtime; fall back to the
     *  AOSP literal when the field is absent (e.g. renamed/removed). */
    private static int virtualDisplayFlag(String name, int fallback) {
        try {
            return DisplayManager.class.getField(name).getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int virtualDisplayFlags(boolean trusted) {
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
            | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            | virtualDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY",
                    FLAG_OWN_CONTENT_ONLY_FALLBACK);
        if (trusted) {
            flags |= virtualDisplayFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED",
                    FLAG_TRUSTED_FALLBACK);
        }
        return flags;
    }

    private static boolean causedBySecurityException(Throwable e) {
        while (e != null) {
            if (e instanceof SecurityException) return true;
            e = e.getCause();
        }
        return false;
    }

    // --- Keep the virtual display ON / awake --------------------------------
    //
    // Android 15 (API 35, this device): IDisplayManager.setVirtualDisplayState(
    // IVirtualDisplayCallback, boolean) exists ("No permissions required but
    // must be same Uid as the creator") and VirtualDisplay.setDisplayState(
    // boolean) exists as a @hide method. Both were removed in Android 16
    // (AOSP 35bf5bcc, "Fix virtual display power state management", Oct 2024):
    // there the display is ON exactly while a surface is attached
    // (setVirtualDisplaySurface(token, surface) implies state = surface != null),
    // which this helper already guarantees by never detaching the ImageReader
    // surface. So: call setVirtualDisplayState(true) reflectively where it
    // exists, ignore its absence where it does not, and never fail create()
    // over it.
    //
    // NOT used: DisplayManagerService.requestDisplayState(...) is an internal
    // DisplayBlanker callback for physical-display power inside system_server,
    // not an IDisplayManager binder API for virtual displays, and it targets
    // the default display -- calling it here would be wrong and could turn
    // the physical screen off.
    //
    // A PARTIAL_WAKE_LOCK (via an existing system Context only -- this helper
    // must never call ActivityThread.systemMain() to manufacture one) keeps
    // the CPU/helper process alive while the physical screen sleeps. It does
    // NOT itself switch a display on; it only complements setVirtualDisplayState.
    private static void setVirtualDisplayOn() {
        if (display != null) {
            try {
                display.getClass().getMethod("setDisplayState", boolean.class)
                    .invoke(display, true);
            } catch (Throwable ignored) {
                // @hide method absent (Android 16+) or blocked: surface-attached
                // already implies ON there.
            }
        }
        if (callback != null) {
            try {
                Object service = displayManagerService();
                Class<?> cbType =
                    Class.forName("android.hardware.display.IVirtualDisplayCallback");
                service.getClass()
                    .getMethod("setVirtualDisplayState", cbType, boolean.class)
                    .invoke(service, callback, true);
            } catch (Throwable ignored) {
                // NoSuchMethodException on Android 16+ (method removed) or any
                // binder failure: best-effort only, creation already succeeded.
            }
        }
    }

    private static void acquireKeepAwake() {
        if (wakeLock != null) return;
        try {
            Context ctx = existingSystemContext();
            if (ctx == null) return; // No Context in plain app_process: skip
            // rather than guessing the IPowerManager binder signature.
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            PowerManager.WakeLock wl = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "muse-shadow:keepalive");
            wl.setReferenceCounted(false);
            wl.acquire();
            wakeLock = wl;
        } catch (Throwable ignored) {
            wakeLock = null;
        }
    }

    private static void releaseKeepAwake() {
        if (wakeLock == null) return;
        try {
            if (wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
            // Already released / dead: nothing to do.
        }
        wakeLock = null;
    }

    private static Object displayManagerService() throws Exception {
        android.os.IBinder binder = android.os.ServiceManager.getService("display");
        if (binder == null) throw new IllegalStateException("no display service");
        Class<?> stub = Class.forName("android.hardware.display.IDisplayManager$Stub");
        return stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
    }

    private static Object virtualDisplayCallback() throws Exception {
        Class<?> callbackType =
            Class.forName("android.hardware.display.IVirtualDisplayCallback");
        final android.os.Binder token = new android.os.Binder();
        return java.lang.reflect.Proxy.newProxyInstance(
            VirtualDisplayHelper.class.getClassLoader(),
            new Class<?>[] {callbackType},
            (proxy, method, args) -> {
                if ("asBinder".equals(method.getName())) return token;
                Class<?> rt = method.getReturnType();
                if (rt == boolean.class) return false;
                if (rt.isPrimitive()) return 0;
                return null;
            });
    }

    private static Object callback;

    /** Creates via IDisplayManager binder; returns displayId or -1. */
    private static int createViaBinder(Surface surface, int density, int flags)
            throws Exception {
        Object service = displayManagerService();
        callback = virtualDisplayCallback();
        for (Method m : service.getClass().getMethods()) {
            if (!"createVirtualDisplay".equals(m.getName())) continue;
            Class<?>[] types = m.getParameterTypes();
            Object[] args = new Object[types.length];
            int stringIndex = 0;
            int intIndex = 0;
            int[] ints = {width, height, density, flags};
            String[] strings = {"com.android.shell", "muse-shadow", "muse-shadow"};
            boolean ok = true;
            for (int i = 0; i < types.length; i++) {
                String tn = types[i].getName();
                if (tn.endsWith("VirtualDisplayConfig")) {
                    // Android 14+: createVirtualDisplay(VirtualDisplayConfig,
                    // IVirtualDisplayCallback, IMediaProjection, String).
                    // Verified on device (Mi 10 Pro, Android 15): building the
                    // config via its Builder and invoking returns a real
                    // displayId. The old int/String filler never matched this
                    // signature, so creation always fell through to -1.
                    args[i] = buildVirtualDisplayConfig(surface, density, flags);
                    intIndex = ints.length;
                } else if (tn.endsWith("IVirtualDisplayCallback")) args[i] = callback;
                else if (tn.endsWith("IMediaProjection")) args[i] = null;
                else if (types[i] == Surface.class) args[i] = surface;
                else if (types[i] == String.class) {
                    args[i] = stringIndex < strings.length ? strings[stringIndex++] : null;
                } else if (types[i] == int.class) {
                    if (intIndex >= ints.length) { ok = false; break; }
                    args[i] = ints[intIndex++];
                } else if (types[i] == boolean.class) args[i] = false;
                else { ok = false; break; }
            }
            if (!ok || intIndex < 3) continue;
            Object result = m.invoke(service, args);
            if (result instanceof Integer) return (Integer) result;
            if (result instanceof VirtualDisplay) {
                display = (VirtualDisplay) result;
                return display.getDisplay().getDisplayId();
            }
        }
        return -1;
    }

    private static Object buildVirtualDisplayConfig(Surface surface, int density, int flags)
            throws Exception {
        Class<?> builderCls =
            Class.forName("android.hardware.display.VirtualDisplayConfig$Builder");
        Object builder = builderCls
            .getConstructor(String.class, int.class, int.class, int.class)
            .newInstance("muse-shadow", width, height, density);
        builderCls.getMethod("setSurface", Surface.class).invoke(builder, surface);
        try {
            builderCls.getMethod("setFlags", int.class).invoke(builder, flags);
        } catch (NoSuchMethodException ignored) {
            // Older builder without flags; defaults are acceptable.
        }
        try {
            builderCls.getMethod("setUniqueId", String.class).invoke(builder, "muse-shadow");
        } catch (NoSuchMethodException ignored) {
            // Unique id is optional.
        }
        return builderCls.getMethod("build").invoke(builder);
    }

    private static void releaseViaBinder() {
        if (callback == null) return;
        try {
            Object service = displayManagerService();
            for (Method m : service.getClass().getMethods()) {
                if ("releaseVirtualDisplay".equals(m.getName())
                        && m.getParameterTypes().length == 1) {
                    m.invoke(service, callback);
                    break;
                }
            }
        } catch (Throwable ignored) {
            // Display dies with the callback binder/process anyway.
        }
        callback = null;
    }

    private static synchronized JSONObject create(JSONObject req) throws Exception {
        if (display != null || displayId >= 0) return status();
        width = req.optInt("width", 1080);
        height = req.optInt("height", 2340);
        int density = req.optInt("density_dpi", 440);
        int trustedFlags = virtualDisplayFlags(true);
        int untrustedFlags = virtualDisplayFlags(false);
        // TRUSTED needs ADD_TRUSTED_DISPLAY (signature permission; CTS
        // expects SecurityException without it). The helper's uid may not
        // hold it (shell lost several display permissions in Android 15
        // QPR2; root uid bypasses the check). Try trusted first, then fall
        // back to the same flags minus TRUSTED so a missing permission
        // degrades the display instead of breaking shadow-screen creation.
        // The binder call wraps a server SecurityException in
        // InvocationTargetException, so the cause chain is checked, not
        // just the top-level exception type.
        int[] attempts = trustedFlags == untrustedFlags
            ? new int[] {trustedFlags} : new int[] {trustedFlags, untrustedFlags};
        Exception lastFailure = null;
        for (int flags : attempts) {
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            thread = new HandlerThread("vd-helper");
            thread.start();
            Surface surface = reader.getSurface();
            try {
                createAttempt(surface, density, flags);
            } catch (Exception e) {
                boolean denied = causedBySecurityException(e);
                destroy();
                if (denied) {
                    lastFailure = e;
                    continue;
                }
                throw e;
            }
            displayFlags = flags;
            trustedDisplay = (flags & virtualDisplayFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED",
                FLAG_TRUSTED_FALLBACK)) != 0;
            setVirtualDisplayOn();
            acquireKeepAwake();
            return status();
        }
        throw new IllegalStateException(
            "createVirtualDisplay unavailable: " + lastFailure);
    }

    /** One creation attempt with a fixed flag set: binder path first, then
     *  the DisplayManager fallback. Sets display/displayId on success. */
    private static void createAttempt(Surface surface, int density, int flags)
            throws Exception {
        displayId = createViaBinder(surface, density, flags);
        if (displayId >= 0) return;
        Context ctx = existingSystemContext();
        if (ctx == null) {
            throw new IllegalStateException("createVirtualDisplay unavailable");
        }
        DisplayManager dm =
            (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        display = dm.createVirtualDisplay(
            "muse-shadow", width, height, density, surface, flags);
        if (display == null) {
            throw new IllegalStateException("createVirtualDisplay returned null");
        }
        displayId = display.getDisplay().getDisplayId();
    }

    private static synchronized void destroy() {
        if (display != null) { display.release(); display = null; }
        releaseViaBinder();
        releaseKeepAwake();
        if (reader != null) { reader.close(); reader = null; }
        if (thread != null) { thread.quitSafely(); thread = null; }
        displayId = -1;
        displayFlags = 0;
        trustedDisplay = false;
    }

    private static JSONObject status() throws Exception {
        return new JSONObject()
            .put("ok", true)
            .put("exists", display != null || displayId >= 0)
            .put("display_id", displayId)
            .put("width", width)
            .put("height", height)
            .put("flags", displayFlags)
            .put("trusted", trustedDisplay)
            .put("keep_awake", wakeLock != null);
    }

    private static synchronized JSONObject screenshot(String path) throws Exception {
        if (reader == null) throw new IllegalStateException("no virtual display");
        Image image = null;
        for (int i = 0; i < 20 && image == null; i++) {
            image = reader.acquireLatestImage();
            if (image == null) Thread.sleep(50);
        }
        if (image == null) throw new IllegalStateException("no frame available");
        try {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * width;
            Bitmap bitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height);
            File out = new File(path);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                cropped.compress(Bitmap.CompressFormat.JPEG, 85, fos);
            }
            return new JSONObject().put("ok", true).put("path", path)
                .put("width", width).put("height", height);
        } finally {
            image.close();
        }
    }

    private static JSONObject inject(JSONObject req) throws Exception {
        if (displayId < 0) throw new IllegalStateException("no virtual display");
        // A request naming a display must land on that display, never on whichever shadow
        // screen happens to be live now (e.g. after destroy + recreate).
        if (req.has("display_id") && req.optInt("display_id", -1) != displayId) {
            throw new IllegalStateException("virtual display changed");
        }
        String kind = req.optString("kind", "tap");
        long now = SystemClock.uptimeMillis();
        switch (kind) {
            case "tap": {
                float x = (float) req.getDouble("x");
                float y = (float) req.getDouble("y");
                // duration_ms is the hold time: a plain tap is ~60ms, a long press holds.
                int hold = Math.max(0, Math.min(10_000, req.optInt("duration_ms", 60)));
                injectEvent(motion(now, now, MotionEvent.ACTION_DOWN, x, y));
                if (hold > 60) Thread.sleep(hold);
                injectEvent(motion(now, now + hold, MotionEvent.ACTION_UP, x, y));
                break;
            }
            case "swipe": {
                float x = (float) req.getDouble("x");
                float y = (float) req.getDouble("y");
                float x2 = (float) req.getDouble("x2");
                float y2 = (float) req.getDouble("y2");
                int duration = req.optInt("duration_ms", 300);
                int steps = Math.max(2, duration / 16);
                injectEvent(motion(now, now, MotionEvent.ACTION_DOWN, x, y));
                for (int i = 1; i <= steps; i++) {
                    float f = (float) i / steps;
                    injectEvent(motion(now, now + duration * i / steps,
                        MotionEvent.ACTION_MOVE, x + (x2 - x) * f, y + (y2 - y) * f));
                    Thread.sleep(Math.max(1, duration / steps));
                }
                injectEvent(motion(now, now + duration, MotionEvent.ACTION_UP, x2, y2));
                break;
            }
            case "key": {
                int code = req.getInt("key_code");
                injectEvent(key(now, now, KeyEvent.ACTION_DOWN, code));
                injectEvent(key(now, now + 50, KeyEvent.ACTION_UP, code));
                break;
            }
            default:
                return new JSONObject().put("ok", false).put("error", "unknown_kind");
        }
        return new JSONObject().put("ok", true);
    }

    private static MotionEvent motion(long down, long when, int action, float x, float y)
            throws Exception {
        MotionEvent event = MotionEvent.obtain(down, when, action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        setDisplayId(event);
        return event;
    }

    private static KeyEvent key(long down, long when, int action, int code) throws Exception {
        KeyEvent event = new KeyEvent(down, when, action, code, 0);
        event.setSource(InputDevice.SOURCE_KEYBOARD);
        setDisplayId(event);
        return event;
    }

    private static void setDisplayId(InputEvent event) throws Exception {
        Method m = InputEvent.class.getDeclaredMethod("setDisplayId", int.class);
        m.setAccessible(true);
        m.invoke(event, displayId);
    }

    private static void injectEvent(InputEvent event) throws Exception {
        // Binder path: InputManager.getInstance() reflection fails in app_process
        // (InvocationTargetException, verified on device). IInputManager binder
        // with setDisplayId injects onto the virtual display correctly.
        Class<?> stub = Class.forName("android.hardware.input.IInputManager$Stub");
        Object service = stub.getMethod("asInterface", android.os.IBinder.class).invoke(null,
                android.os.ServiceManager.getService("input"));
        Method inject = service.getClass().getMethod("injectInputEvent",
                InputEvent.class, int.class);
        // INJECT_INPUT_EVENT_MODE_ASYNC = 0
        inject.invoke(service, event, 0);
        if (event instanceof MotionEvent) ((MotionEvent) event).recycle();
    }
}
