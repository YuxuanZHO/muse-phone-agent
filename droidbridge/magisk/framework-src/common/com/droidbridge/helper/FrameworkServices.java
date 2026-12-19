package com.droidbridge.helper;

import android.app.IActivityTaskManager;
import android.app.IApplicationThread;
import android.app.ProfilerInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.IPackageManager;
import android.content.pm.ParceledListSlice;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.view.Display;
import java.lang.reflect.Method;
import java.util.List;

/** User-0 activity-task/package service calls shared by every API helper. */
final class FrameworkServices {
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final int START_SUCCESS_MAX = 3;
    private static final int START_TASK_TO_FRONT = 2;
    private static final int START_DELIVERED_TO_TOP = 3;
    private static final int START_INTENT_NOT_RESOLVED = -1;
    private static final int START_CLASS_NOT_FOUND = -2;
    private static final int START_PERMISSION_DENIED = -4;

    private FrameworkServices() {}

    /**
     * Resolves the service handles and the fixed launch transaction declarations for this
     * SDK without starting an Activity.
     */
    static void probeLaunch() throws HelperException {
        activityTasks();
        packages();
        try {
            IActivityTaskManager.class.getMethod(
                "startActivityAsUser",
                IApplicationThread.class,
                String.class,
                String.class,
                Intent.class,
                String.class,
                IBinder.class,
                String.class,
                int.class,
                int.class,
                ProfilerInfo.class,
                Bundle.class,
                int.class);
            IPackageManager.class.getMethod(
                "queryIntentActivities", Intent.class, String.class, long.class, int.class);
        } catch (NoSuchMethodException | LinkageError error) {
            throw new HelperException("CAPABILITY_UNAVAILABLE");
        }
    }

    /** Resolves the package front door the way PackageManager.getLaunchIntentForPackage does. */
    static void launchPackage(String packageName) throws HelperException, RemoteException {
        Intent resolve = new Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_INFO)
            .setPackage(packageName);
        ResolveInfo target = first(resolve);
        if (target == null) {
            resolve.removeCategory(Intent.CATEGORY_INFO);
            resolve.addCategory(Intent.CATEGORY_LAUNCHER);
            target = first(resolve);
        }
        if (target == null || target.activityInfo == null) throw new HelperException("NOT_FOUND");
        startActivity(new Intent(resolve)
            .setClassName(target.activityInfo.packageName, target.activityInfo.name));
    }

    static void launchPackageOnDisplay(String packageName, int displayId)
            throws HelperException, RemoteException {
        Intent resolve = new Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(packageName);
        ResolveInfo target = first(resolve);
        if (target == null || target.activityInfo == null) throw new HelperException("NOT_FOUND");
        startActivityOnDisplay(new Intent(resolve)
            .setClassName(target.activityInfo.packageName, target.activityInfo.name), displayId);
    }

    static void launchComponentOnDisplay(String packageName, String className, int displayId)
            throws HelperException, RemoteException {
        startActivityOnDisplay(
            new Intent(Intent.ACTION_MAIN).setClassName(packageName, className), displayId);
    }

    /**
     * Starts an activity on the requested display and guarantees it does not
     * disturb the default display.
     *
     * <p>Why the old flags were not enough: {@code FLAG_ACTIVITY_MULTIPLE_TASK}
     * only suppresses task reuse for standard/singleTop activities. AOSP
     * {@code ActivityStarter.getReusableIntentActivity()} reuses the existing
     * task unconditionally when the target is {@code singleTask} or
     * {@code singleInstance} ({@code putIntoExistingTask = ... ||
     * mLaunchSingleInstance || mLaunchSingleTask}), which is how several
     * launcher activities (QQ's included) are declared; the per-app
     * launchMode is confirmed on device via dumpsys (see verification). The launch-display option
     * is then only consulted for a <em>new</em> task; once a task is reused
     * the system brings that task forward (on its own display, or reparented
     * onto the requested one), so the app either hijacks display 0 or
     * vanishes from it. A fresh instance on the virtual display therefore
     * requires no live task to exist first.
     *
     * <p>Isolation, in order:
     * <ol>
     *   <li>Pre-flight (best effort): if the package already has a task on
     *       another display and that task is the display-0 foreground task,
     *       refuse with {@code TASK_ON_OTHER_DISPLAY} instead of yanking the
     *       app the user is looking at off their screen. If the task is only
     *       backgrounded elsewhere, force-stop the package so the launch
     *       below creates a fresh task.</li>
     *   <li>Launch. A {@code START_TASK_TO_FRONT}/{@code START_DELIVERED_TO_TOP}
     *       result means the system reused an existing task anyway, so
     *       force-stop and relaunch once; a second reuse is a hard
     *       {@code DISPLAY_MISMATCH} failure, never a silent success.</li>
     *   <li>Post-launch verification (best effort): if task enumeration is
     *       available and a task for the package is found on any display
     *       other than the target, fail with {@code DISPLAY_MISMATCH}.</li>
     * </ol>
     * {@code FLAG_ACTIVITY_NO_ANIMATION} avoids a transition flash on
     * display 0 and {@code FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS} keeps the
     * shadow task out of the user's recents.
     */
    static void startActivityOnDisplay(Intent intent, int displayId)
            throws HelperException, RemoteException {
        if (displayId == Display.DEFAULT_DISPLAY) {
            // An explicit display-0 launch is an ordinary foreground launch;
            // none of the isolation below applies to it.
            startActivity(intent);
            return;
        }
        String targetPackage = targetPackage(intent);
        if (targetPackage != null) {
            preflightDisplayLaunch(targetPackage, displayId);
        }
        int result = launchOnDisplay(intent, displayId);
        if (result == START_TASK_TO_FRONT || result == START_DELIVERED_TO_TOP) {
            // The system reused an existing task instead of creating a fresh
            // one on the virtual display. Remove it and try once more; a
            // second reuse means the task could not be cleared.
            if (targetPackage == null) throw new HelperException("DISPLAY_MISMATCH");
            forceStopPackage(targetPackage);
            result = launchOnDisplay(intent, displayId);
            if (result == START_TASK_TO_FRONT || result == START_DELIVERED_TO_TOP) {
                throw new HelperException("DISPLAY_MISMATCH");
            }
        }
        if (targetPackage != null
            && !verifyOnDisplay(targetPackage, intent.getComponent(), displayId)) {
            throw new HelperException("DISPLAY_MISMATCH");
        }
    }

    /** One display launch attempt; returns the raw ActivityStarter result. */
    private static int launchOnDisplay(Intent intent, int displayId)
            throws HelperException, RemoteException {
        Bundle options;
        try {
            Class<?> ao = Class.forName("android.app.ActivityOptions");
            Object opts = ao.getMethod("makeBasic").invoke(null);
            ao.getMethod("setLaunchDisplayId", int.class).invoke(opts, displayId);
            options = (Bundle) ao.getMethod("toBundle").invoke(opts);
        } catch (ReflectiveOperationException | LinkageError error) {
            throw new HelperException("CAPABILITY_UNAVAILABLE");
        }
        // MULTIPLE_TASK only forces a fresh task for standard/singleTop
        // activities; singleTask/singleInstance roots ignore it (see above).
        // NO_ANIMATION keeps display 0 free of a transition flash and
        // EXCLUDE_FROM_RECENTS keeps the shadow task out of the user's
        // recents list.
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            | Intent.FLAG_ACTIVITY_NO_ANIMATION
            | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        int result = activityTasks().startActivityAsUser(
            null, SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, options, 0);
        if (result >= 0 && result <= START_SUCCESS_MAX) return result;
        if (result == START_INTENT_NOT_RESOLVED || result == START_CLASS_NOT_FOUND) {
            throw new HelperException("NOT_FOUND");
        }
        if (result == START_PERMISSION_DENIED) throw new HelperException("PERMISSION_DENIED");
        throw new HelperException("EXECUTION_FAILED");
    }

    /** Package the intent targets, or null for an implicit intent. */
    private static String targetPackage(Intent intent) {
        if (intent.getComponent() != null) return intent.getComponent().getPackageName();
        return intent.getPackage();
    }

    /**
     * Pre-flight for a display launch: refuse when the package owns the
     * display-0 foreground task, force-stop when it only owns a backgrounded
     * task on another display. Silently proceeds when task enumeration is
     * unavailable (the launch-result check below still guards that case).
     */
    private static void preflightDisplayLaunch(String packageName, int displayId)
            throws HelperException {
        List<?> tasks = runningTasks();
        if (tasks == null) return;
        String foregroundDefault = null;
        boolean conflictElsewhere = false;
        for (Object task : tasks) {
            int taskDisplay = taskDisplayId(task);
            if (taskDisplay == Display.DEFAULT_DISPLAY && foregroundDefault == null) {
                // getTasks() returns the most recent task first, so the first
                // display-0 entry is the task the user is looking at.
                foregroundDefault = taskPackage(task);
            }
            if (taskDisplay != -1 && taskDisplay != displayId && isPackageTask(task, packageName)) {
                conflictElsewhere = true;
            }
        }
        if (!conflictElsewhere) return;
        if (packageName.equals(foregroundDefault)) {
            throw new HelperException("TASK_ON_OTHER_DISPLAY");
        }
        forceStopPackage(packageName);
    }

    /**
     * Post-launch placement check. Returns false only on positive evidence
     * that the task this launch created (or reused) sits on a display other
     * than the target: a task rooted at, or topped by, the launched
     * component. Other same-package tasks (e.g. a backgrounded floating
     * window) are not this launch's business and must not fail it. For
     * implicit intents, where the launched component is unknown, fall back
     * to package matching. "No task found" is inconclusive and passes (the
     * launch-result check above is the primary signal when enumeration is
     * unavailable).
     */
    private static boolean verifyOnDisplay(
            String packageName, ComponentName launched, int displayId) {
        List<?> tasks = runningTasks();
        if (tasks == null) return true;
        for (Object task : tasks) {
            int taskDisplay = taskDisplayId(task);
            if (taskDisplay == -1 || taskDisplay == displayId) continue;
            if (launched != null) {
                ComponentName base = taskComponentName(task, "baseActivity");
                ComponentName top = taskComponentName(task, "topActivity");
                if (launched.equals(base) || launched.equals(top)) return false;
            } else if (isPackageTask(task, packageName)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPackageTask(Object task, String packageName) {
        return packageName.equals(taskPackage(task));
    }

    /** Base or top activity package of a RunningTaskInfo, or null. */
    private static String taskPackage(Object task) {
        String top = componentPackage(taskComponentName(task, "topActivity"));
        if (top != null) return top;
        return componentPackage(taskComponentName(task, "baseActivity"));
    }

    private static ComponentName taskComponentName(Object task, String field) {
        Object component = taskComponent(task, field);
        return component instanceof ComponentName ? (ComponentName) component : null;
    }

    private static Object taskComponent(Object task, String field) {
        try {
            return task.getClass().getField(field).get(task);
        } catch (ReflectiveOperationException | LinkageError error) {
            return null;
        }
    }

    private static String componentPackage(Object component) {
        if (component instanceof ComponentName) return ((ComponentName) component).getPackageName();
        return null;
    }

    /** Display of a RunningTaskInfo via its TaskInfo.displayId field, or -1. */
    private static int taskDisplayId(Object task) {
        try {
            Object value = task.getClass().getField("displayId").get(task);
            if (value instanceof Integer) return (Integer) value;
        } catch (ReflectiveOperationException | LinkageError error) {
            // Field absent on this platform; placement is unknown.
        }
        return -1;
    }

    /**
     * Best-effort task enumeration via the binder interface. The method is
     * looked up reflectively because its signature differs across API levels
     * and the compile-time stubs only declare startActivityAsUser. Returns
     * null when the call is unavailable (caller then relies on the launch
     * result code instead of the pre-flight).
     */
    @SuppressWarnings("unchecked")
    private static List<?> runningTasks() {
        try {
            Object tasks = activityTasks();
            Method getTasks;
            Object result;
            try {
                getTasks = tasks.getClass().getMethod("getTasks", int.class);
                result = getTasks.invoke(tasks, 100);
            } catch (NoSuchMethodException error) {
                getTasks = tasks.getClass().getMethod(
                    "getTasks", int.class, int.class, int.class);
                result = getTasks.invoke(tasks, 100, 0, currentUserId());
            }
            return (List<?>) result;
        } catch (ReflectiveOperationException | LinkageError error) {
            return null;
        } catch (Exception error) {
            // InvocationTargetException (e.g. a permission denial from the
            // platform) also means enumeration is unavailable here.
            return null;
        }
    }

    /** User id of this process (UserHandle.myUserId() is hidden API). */
    private static int currentUserId() {
        return Process.myUid() / 100000;
    }

    /**
     * Force-stops a package so a later launch creates a fresh task. Uses the
     * activity service directly (the compile-time stubs do not declare it),
     * so the call is reflective. A missing method is a capability failure;
     * a platform refusal surfaces as PERMISSION_DENIED.
     */
    private static void forceStopPackage(String packageName) throws HelperException {
        try {
            IBinder activity = ServiceManager.getService("activity");
            if (activity == null) throw new HelperException("CAPABILITY_UNAVAILABLE");
            Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
            Object manager = stub.getMethod("asInterface", IBinder.class).invoke(null, activity);
            manager.getClass()
                .getMethod("forceStopPackage", String.class, int.class)
                .invoke(manager, packageName, currentUserId());
        } catch (HelperException error) {
            throw error;
        } catch (ReflectiveOperationException | LinkageError error) {
            throw new HelperException("CAPABILITY_UNAVAILABLE");
        } catch (Exception error) {
            Throwable cause = error.getCause();
            if (cause instanceof SecurityException) throw new HelperException("PERMISSION_DENIED");
            if (cause instanceof RemoteException) {
                throw new HelperException("CAPABILITY_UNAVAILABLE");
            }
            throw new HelperException("EXECUTION_FAILED");
        }
    }

    static void startActivity(Intent intent) throws HelperException, RemoteException {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int result = activityTasks().startActivityAsUser(
            null, SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, null, 0);
        if (result >= 0 && result <= START_SUCCESS_MAX) return;
        if (result == START_INTENT_NOT_RESOLVED || result == START_CLASS_NOT_FOUND) {
            throw new HelperException("NOT_FOUND");
        }
        if (result == START_PERMISSION_DENIED) throw new HelperException("PERMISSION_DENIED");
        throw new HelperException("EXECUTION_FAILED");
    }

    @SuppressWarnings("unchecked")
    private static ResolveInfo first(Intent intent) throws HelperException, RemoteException {
        ParceledListSlice slice = packages().queryIntentActivities(intent, null, 0L, 0);
        if (slice == null) return null;
        List<ResolveInfo> matches = (List<ResolveInfo>) slice.getList();
        return matches == null || matches.isEmpty() ? null : matches.get(0);
    }

    private static IActivityTaskManager activityTasks() throws HelperException {
        IActivityTaskManager service =
            IActivityTaskManager.Stub.asInterface(ServiceManager.getService("activity_task"));
        if (service == null) throw new HelperException("CAPABILITY_UNAVAILABLE");
        return service;
    }

    private static IPackageManager packages() throws HelperException {
        IPackageManager service = IPackageManager.Stub.asInterface(ServiceManager.getService("package"));
        if (service == null) throw new HelperException("CAPABILITY_UNAVAILABLE");
        return service;
    }
}
