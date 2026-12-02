package immo.controlcentre;

import android.util.Log;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

public final class ControlCentreModule extends XposedModule {
    static final String TAG = "ControlCentreGrid";
    private static final String HOST = "com.android.systemui";
    private final WeakHashMap<FrameLayout, PanelSession> sessions = new WeakHashMap<>();
    private String process;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        process = param.getProcessName();
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!HOST.equals(process) || !HOST.equals(param.getPackageName())) return;

        List<HookHandle> hooks = new ArrayList<>();
        String stage = "resolving ColorOS classes and members";
        try {
            PanelSession.Api api = new PanelSession.Api(param.getClassLoader());
            Method attach = api.controller.getDeclaredMethod("onViewAttached");
            Method detach = api.controller.getDeclaredMethod("onViewDetached");
            Method expand = api.controller.getDeclaredMethod("updatePanelExpanded", boolean.class);
            stage = "registering animation hooks";
            api.animation.install(this, this::swipeSession, hooks);
            api.widgets.install(this, hooks);
            stage = "registering scroll hooks";
            installGridScrolling(param.getClassLoader(), hooks);
            stage = "registering editor and panel lifecycle hooks";
            hooks.add(hook(api.sendIntent).intercept(chain -> {
                if (api.addIntent.isInstance(chain.getArg(0))) {
                    try {
                        for (PanelSession session : sessions.values()) {
                            if (session.blocksAddition(chain.getThisObject(), chain.getArg(0))) {
                                return null;
                            }
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        log(Log.WARN, TAG, "Unable to check tile capacity", error);
                    }
                }
                return chain.proceed();
            }));
            hooks.add(hook(attach).intercept(chain -> {
                Log.i(TAG, "[dbg] onViewAttached fired");
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                return result;
            }));
            hooks.add(hook(expand).intercept(chain -> {
                Log.i(TAG, "[dbg] updatePanelExpanded fired");
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                return result;
            }));
            hooks.add(hook(detach).intercept(chain -> {
                try {
                    FrameLayout root = (FrameLayout) api.root.get(chain.getThisObject());
                    PanelSession session = sessions.remove(root);
                    if (session != null) session.close();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to detach grid", error);
                }
                return chain.proceed();
            }));
            log(Log.INFO, TAG, "Control centre hooks installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (int i = hooks.size() - 1; i >= 0; i--) hooks.get(i).unhook();
            String message = "Unsupported control centre contract while " + stage;
            // LSPosed's tagged summary and logcat's exception can be collected separately.
            log(Log.WARN, TAG, message + ": " + error);
            Log.w(TAG, message, error);
        }
    }

    private void installGridScrolling(ClassLoader loader, List<HookHandle> hooks) throws ReflectiveOperationException {
        for (String name : new String[]{"com.oplus.systemui.plugins.qs.OplusQSRootView",
                "com.oplus.systemui.separate.OplusPanelViewPager"}) {
            Method intercept = loader.loadClass(name).getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridScroll(chain.getThisObject(), event)) return false;
                }
                return chain.proceed();
            }));
        }
    }

    private void ensureSession(PanelSession.Api api, Object controller) {
        try {
            FrameLayout root = (FrameLayout) api.root.get(controller);
            Log.i(TAG, "[dbg] ensureSession root=" + (root != null) + " attached="
                    + (root != null && root.isAttachedToWindow())
                    + " has=" + (root != null && sessions.containsKey(root)));
            if (root.isAttachedToWindow() && !sessions.containsKey(root)) {
                Log.i(TAG, "[dbg] creating PanelSession");
                sessions.put(root, new PanelSession(api, controller, root,
                        getRemotePreferences(PanelSettings.PREFERENCES)));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.WARN, TAG, "Unable to attach grid", error);
        }
    }

    private PanelSession swipeSession(Object owner) {
        for (PanelSession session : sessions.values()) {
            if (session.hasSwipeTargets(owner)) return session;
        }
        return null;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
