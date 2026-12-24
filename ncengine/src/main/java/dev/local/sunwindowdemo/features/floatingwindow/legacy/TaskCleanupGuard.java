package dev.local.sunwindowdemo;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.SystemClock;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

/** Delays in-process maintenance requests for applications acquired by this window engine. */
final class TaskCleanupGuard {
    static final long GRACE_MS = 5 * 60_000L;
    /**
     * 绝对上限：一条自动 force-stop 最多被推迟这么久，超时一律放行。
     * 没有上限时，只要可见性判定持续报 present（会话泄漏）或查询持续
     * 抛异常，pending 请求就永远不执行、状态也永远不清。
     */
    static final long MAX_DEFER_MS = 10 * 60_000L;
    record Key(String pkg, int user) {}
    static final class State {
        final int uid;
        long absentSince = -1;
        Request pending;
        long pendingSince = -1;
        State(int uid) { this.uid = uid; }
        void observe(boolean present, long now) {
            if (present) absentSince = -1;
            else if (absentSince < 0) absentSince = now;
        }
        boolean protectedAt(long now) { return absentSince < 0 || now < absentSince || now - absentSince < GRACE_MS; }
        /** pending 已推迟到绝对上限：无论可见性如何都必须放行。 */
        boolean deferExpired(long now) {
            return pending != null && pendingSince >= 0 && now >= pendingSince
                && now - pendingSince >= MAX_DEFER_MS;
        }
    }
    record Request(Object owner, Object[] args, Method method) {}
    private final Map<Key, State> states = new HashMap<>();
    private final ThreadLocal<Request> replay = new ThreadLocal<>();
    private final Consumer<String> log;
    private Context context;
    private Handler handler;
    private Function<Set<Key>, Set<Key>> visible;
    private boolean queued;
    private final Runnable check = this::check;

    TaskCleanupGuard(Consumer<String> log) { this.log = log; }

    /** 返回 Hook 句柄供安装方纳入回滚列表；失败返回 null。 */
    XposedInterface.HookHandle install(XposedModule module, ClassLoader loader) {
        try {
            Class<?> service = Class.forName("com.android.server.am.ActivityManagerService", false, loader);
            Method stop = service.getDeclaredMethod("forceStopPackage", String.class, int.class);
            if (stop.getReturnType() != void.class) throw new NoSuchMethodException("forceStopPackage");
            stop.setAccessible(true);
            XposedInterface.HookHandle handle = module.hook(stop).setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Key key = new Key((String) chain.getArg(0), (Integer) chain.getArg(1));
                    boolean automatic = automatic(Binder.getCallingUid(), Binder.getCallingPid(),
                        android.os.Process.myPid(), Thread.currentThread().getStackTrace());
                    Request incoming = new Request(chain.getThisObject(), new Object[]{key.pkg, key.user}, stop);
                    if (delay(key, incoming, automatic, SystemClock.elapsedRealtime(), replay.get())) return null;
                    return chain.proceed();
                });
            log.accept("CLEANUP_GUARD_READY graceMs=" + GRACE_MS);
            return handle;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            log.accept("CLEANUP_GUARD_UNAVAILABLE " + FrameworkAccess.reason(failure));
            return null;
        }
    }

    boolean delay(Key key, Request incoming, boolean automatic, long now, Request retry) {
        synchronized (states) {
            State state = states.get(key);
            if (retry != null) {
                if (state == null || state.pending != retry) return true;
                // 超过绝对上限后即使仍被判定 present 也放行，不能无限推迟。
                if (state.protectedAt(now) && !state.deferExpired(now)) return true;
                states.remove(key);
                log.accept("CLEANUP_GRACE_EXPIRED package=" + key.pkg + " user=" + key.user);
                return false;
            }
            if (!automatic || key.user < 0) {
                states.keySet().removeIf(k -> Objects.equals(k.pkg, key.pkg) && (key.user < 0 || k.user == key.user));
            } else if (state != null && state.deferExpired(now)) {
                // 旧 pending 已超时：这条新的自动请求直接放行并清状态。
                states.remove(key);
                log.accept("CLEANUP_DEFER_TIMEOUT package=" + key.pkg + " user=" + key.user);
            } else if (state != null && state.protectedAt(now)) {
                boolean first = state.pending == null;
                state.pending = incoming;
                if (first) state.pendingSince = now;
                scheduleLocked();
                if (first) log.accept("CLEANUP_DEFERRED package=" + key.pkg + " user=" + key.user);
                return true;
            } else states.remove(key);
            return false;
        }
    }

    /** External Binder commands and explicit window close actions retain native semantics. */
    static boolean automatic(int uid, int pid, int selfPid, StackTraceElement[] stack) {
        if (uid != 1000 || pid != selfPid) return false;
        for (StackTraceElement frame : stack) {
            if (frame.getMethodName().equals("onTransact")) return false;
            if (frame.getClassName().equals(WindowEngine.class.getName())
                    && frame.getMethodName().equals("endClosedApplications")) return false;
        }
        return true;
    }

    /** attach 回滚时断开：清掉指向已停线程的 handler，避免 queued 永久卡住。 */
    void disconnect() {
        synchronized (states) {
            if (handler != null) handler.removeCallbacks(check);
            context = null; handler = null; visible = null; queued = false;
        }
    }

    void connect(Context context, Handler handler, Function<Set<Key>, Set<Key>> visible) {
        synchronized (states) {
            this.context = context;
            this.handler = handler;
            this.visible = visible;
            scheduleLocked();
        }
    }

    void acquired(String pkg, int user, int uid) {
        if (uid < 10000 || !Wire.allowedPackage(pkg)) return;
        synchronized (states) {
            Key key = new Key(pkg, user);
            State state = states.get(key);
            if (state == null || state.uid != uid) { state = new State(uid); states.put(key, state); }
            state.observe(true, 0);
            scheduleLocked();
        }
    }

    void resumed(String pkg, int user, int uid) {
        synchronized (states) {
            State state = states.get(new Key(pkg, user));
            if (state == null || state.uid != uid) return;
            state.observe(true, 0);
            scheduleLocked();
        }
    }

    private void scheduleLocked() {
        // 轮询间隔固定 1000ms（下限即上限）：只在有受保护状态时运行，
        // states 清空后不再排队；pending 另有 MAX_DEFER_MS 绝对上限。
        if (handler != null && !queued && !states.isEmpty()) {
            queued = true;
            handler.postDelayed(check, 1000);
        }
    }

    private void check() {
        Set<Key> keys;
        synchronized (states) { queued = false; keys = Set.copyOf(states.keySet()); }
        try {
            // No state monitor is held while taking the window lock or querying package metadata.
            Set<Key> present = visible.apply(keys);
            List<Map.Entry<Key, State>> due = new ArrayList<>();
            synchronized (states) {
                long now = SystemClock.elapsedRealtime();
                for (Key key : keys) {
                    State state = states.get(key);
                    if (state == null) continue;
                    state.observe(present.contains(key), now);
                    if (!state.protectedAt(now) || state.deferExpired(now)) {
                        if (state.pending == null) states.remove(key);
                        else due.add(Map.entry(key, state));
                    }
                }
            }
            for (var item : due) retry(item.getKey(), item.getValue());
        } catch (RuntimeException failure) {
            log.accept("CLEANUP_VISIBILITY_PENDING " + FrameworkAccess.reason(failure));
            // 可见性查询持续失败也不能无限推迟：已超上限的 pending 直接放行重试。
            List<Map.Entry<Key, State>> expired = new ArrayList<>();
            synchronized (states) {
                long now = SystemClock.elapsedRealtime();
                for (var entry : states.entrySet())
                    if (entry.getValue().deferExpired(now)) expired.add(Map.entry(entry.getKey(), entry.getValue()));
            }
            for (var item : expired) retry(item.getKey(), item.getValue());
        } finally { synchronized (states) { scheduleLocked(); } }
    }

    private void retry(Key key, State state) {
        Request request;
        synchronized (states) { request = state.pending; }
        try {
            Object manager = context.getPackageManager();
            int uid = (Integer) manager.getClass().getMethod("getPackageUidAsUser", String.class, int.class)
                .invoke(manager, key.pkg, key.user);
            if (uid != state.uid) { synchronized (states) { states.remove(key, state); } return; }
            replay.set(request);
            // Re-enter the original request boundary so a newly acquired session cancels this retry.
            request.method.invoke(request.owner, request.args);
        } catch (Exception failure) {
            synchronized (states) {
                if (states.get(key) == state && state.pending == request) {
                    // 已超上限还重试失败：放弃这条请求并清状态，不留僵尸 pending。
                    if (state.deferExpired(SystemClock.elapsedRealtime())) states.remove(key);
                    else { state.pending = null; state.pendingSince = -1; }
                }
            }
            log.accept("CLEANUP_RETRY_FAILED package=" + key.pkg + " " + FrameworkAccess.reason(failure));
        } finally { replay.remove(); }
    }
}
