package com.fable.localbloxd;

import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Launches the real offline layout in a disposable debug installation, never the browser app. */
@RunWith(AndroidJUnit4.class)
public final class OfflineGameTest {
    private static final String READY = "!!window.__fableRuntimeStats?.moduleLoaded && !!window.DeviceRoom && !!document.querySelector('#root > :not(.PreloadLoader)')";

    private static WebView findWebView(View node) {
        if (node instanceof WebView) return (WebView) node;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) node;
            for (int n = 0; n < group.getChildCount(); n++) {
                WebView child = findWebView(group.getChildAt(n));
                if (child != null) return child;
            }
        }
        return null;
    }

    private static String evaluate(ActivityScenario<LocalBloxdActivity> scenario, String expression)
            throws InterruptedException {
        AtomicReference<String> out = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(1);
        scenario.onActivity(activity -> {
            WebView web = findWebView(activity.getWindow().getDecorView());
            if (web == null) {
                ready.countDown();
                return;
            }
            web.evaluateJavascript("(()=>{const $=id=>document.getElementById(id);return (" + expression + ");})()",
                    value -> { out.set(value); ready.countDown(); });
        });
        assertTrue("WebView JavaScript callback timed out", ready.await(5, TimeUnit.SECONDS));
        return out.get();
    }

    private static void await(ActivityScenario<LocalBloxdActivity> scenario, String condition)
            throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + 30000;
        do {
            if ("true".equals(evaluate(scenario, condition))) return;
            SystemClock.sleep(125);
        } while (SystemClock.elapsedRealtime() < until);
        fail("Timeout: " + condition + "; screen: " + evaluate(scenario,
                "[$('loading')?.textContent,$('notice')?.textContent,$('stats')?.textContent]"));
    }

    private static void perform(ActivityScenario<LocalBloxdActivity> scenario, String statements)
            throws InterruptedException {
        assertEquals("true", evaluate(scenario, "(()=>{" + statements + ";return true;})()"));
    }

    @Test public void originalMenuAndProfile() throws InterruptedException {
        String name = "Device-" + System.nanoTime();
        try (ActivityScenario<LocalBloxdActivity> s = ActivityScenario.launch(LocalBloxdActivity.class)) {
            await(s, READY);
            await(s, "!!document.querySelector('script[src*=\"awn0ps.main.888c7eee.js\"]') && !window.Local26");
            perform(s,"window.__fableSetPlayerName('"+name+"')");
        }
        try (ActivityScenario<LocalBloxdActivity> s = ActivityScenario.launch(LocalBloxdActivity.class)) {
            await(s, READY);
            await(s, "window.FableLocalNative.getPlayerName()==='"+name+"'");
        }
    }
}
