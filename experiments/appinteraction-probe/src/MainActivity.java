package com.example.appinteractionprobe;

import android.app.AppInteractionContract;
import android.app.AppInteractionManager;
import android.app.AppInteractionSession;
import android.content.Context;
import android.content.IntentSender;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.OutcomeReceiver;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

public class MainActivity extends android.app.Activity {
    private static final String TAG = "AIProbe";

    private final Executor mExec = new Executor() {
        private final Handler mHandler = new Handler(Looper.getMainLooper());
        @Override public void execute(Runnable r) { mHandler.post(r); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i(TAG, "=== AIProbe start ===");
        Log.i(TAG, "SDK_INT=" + android.os.Build.VERSION.SDK_INT
                + " RELEASE=" + android.os.Build.VERSION.RELEASE
                + " FINGERPRINT=" + android.os.Build.FINGERPRINT);
        Log.i(TAG, "package=" + getPackageName() + " uid=" + android.os.Process.myUid());

        // 1. Is the system service reachable by name?
        Object byName = null;
        try {
            byName = getSystemService(Context.APP_INTERACTION_SERVICE);
            Log.i(TAG, "getSystemService(\"" + Context.APP_INTERACTION_SERVICE + "\") = " + byName);
        } catch (Throwable t) {
            Log.e(TAG, "getSystemService(name) threw", t);
        }

        // 2. Typed lookup.
        AppInteractionManager mgr = null;
        try {
            mgr = getSystemService(AppInteractionManager.class);
            Log.i(TAG, "getSystemService(AppInteractionManager.class) = " + mgr);
        } catch (Throwable t) {
            Log.e(TAG, "getSystemService(class) threw", t);
        }

        // 3. Raw binder lookup (hidden ServiceManager).
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            Object binder = get.invoke(null, "app_interaction");
            Log.i(TAG, "ServiceManager.getService(\"app_interaction\") = " + binder);
        } catch (Throwable t) {
            Log.e(TAG, "ServiceManager lookup threw", t);
        }

        // 4. getSystemServiceName
        try {
            Log.i(TAG, "getSystemServiceName(AppInteractionManager.class) = "
                    + getSystemServiceName(AppInteractionManager.class));
        } catch (Throwable t) {
            Log.e(TAG, "getSystemServiceName threw", t);
        }

        // 5. Contract permission gate (expect SecurityException without READ_APP_INTERACTION).
        try {
            List<String> pkgs = AppInteractionContract.getDeviceAssistancePackageNames(this);
            Log.i(TAG, "getDeviceAssistancePackageNames = " + pkgs);
        } catch (Throwable t) {
            Log.e(TAG, "getDeviceAssistancePackageNames threw " + t.getClass().getName()
                    + ": " + t.getMessage());
        }

        if (mgr == null) {
            Log.e(TAG, "RESULT: AppInteractionManager unavailable -> cannot createSession");
            dumpThreadAndFinish();
            return;
        }

        // 6. Build params for a normal third-party target and try to create a session.
        try {
            AppInteractionSession.CreateParams params =
                    new AppInteractionSession.CreateParams.Builder()
                            .setOnStartIntentSenderCallback(mExec, new java.util.function.Consumer<IntentSender>() {
                                @Override public void accept(IntentSender is) {
                                    Log.i(TAG, "onStartIntentSender callback, sending " + is + " (show consent UI?)");
                                    try {
                                        startIntentSenderForResult(is, 1001, null, 0, 0, 0);
                                        Log.i(TAG, "startIntentSenderForResult returned OK");
                                    } catch (Throwable t) {
                                        Log.e(TAG, "startIntentSenderForResult failed", t);
                                    }
                                }
                            })
                            .setTargetPackages(Arrays.asList("com.android.settings"))
                            .setExtras(new Bundle())
                            .build();
            Log.i(TAG, "CreateParams built: targets=" + params.getTargetPackages());
            mgr.createSession(params, mExec,
                    new OutcomeReceiver<AppInteractionSession, android.app.AppInteractionException>() {
                        @Override public void onResult(AppInteractionSession session) {
                            Log.i(TAG, "RESULT: createSession SUCCESS: " + session);
                            dumpSession(session);
                            screenshotSoon();
                        }
                        @Override public void onError(android.app.AppInteractionException e) {
                            Log.e(TAG, "RESULT: createSession ERROR " + e.getClass().getName()
                                    + ": " + e.getMessage());
                            if (e instanceof android.app.AppInteractionDeniedException) {
                                Log.e(TAG, "  denied reason="
                                        + ((android.app.AppInteractionDeniedException) e).getReason());
                            }
                            Log.e(TAG, "  stack", e);
                            screenshotSoon();
                        }
                    });
            Log.i(TAG, "createSession() invocation returned");
        } catch (Throwable t) {
            Log.e(TAG, "createSession threw", t);
            screenshotSoon();
        }
        dumpThreadAndFinish();
    }

    private void dumpSession(AppInteractionSession session) {
        try {
            for (Method m : session.getClass().getMethods()) {
                Log.i(TAG, "SESSION METHOD: " + m);
            }
            Class<?> c = session.getClass();
            while (c != null) {
                for (Method m : c.getDeclaredMethods()) {
                    Log.i(TAG, "SESSION DECLARED(" + c.getSimpleName() + "): " + m);
                }
                c = c.getSuperclass();
            }
        } catch (Throwable t) {
            Log.e(TAG, "dumpSession failed", t);
        }
    }

    private void screenshotSoon() {
        Log.i(TAG, "activity still in foreground; consent UI may be pending");
    }

    private void dumpThreadAndFinish() {
        Log.i(TAG, "=== AIProbe end ===");
    }
}
