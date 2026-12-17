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
    private static final String READY = "document.getElementById('tiles')?.children.length===20 && " +
            "document.getElementById('loading').hidden && !document.getElementById('recent').disabled";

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

    @Test public void mineThenRelaunchOffline() throws InterruptedException {
        String name = "Smoke-" + System.nanoTime();
        try (ActivityScenario<LocalBloxdActivity> s = ActivityScenario.launch(LocalBloxdActivity.class)) {
            await(s, READY);
            perform(s, "[...$('tiles').children].find(el=>el.textContent==='One Block').click()" +
                    ";$('body').querySelector('input').value='" + name + "'" +
                    ";$('body').querySelector('.start').click()");
            await(s, "!$('hud').hidden && $('object').textContent==='Grass Block'");
            assertEquals("true", evaluate(s, "!!$('view').getContext('webgl') && $('view').width>0"));
            perform(s, "window.dispatchEvent(new KeyboardEvent('keydown',{code:'KeyQ'}));" +
                    "window.dispatchEvent(new KeyboardEvent('keyup',{code:'KeyQ'}))");
            await(s, "$('stats').textContent.includes('1 mined') && $('object').textContent==='Dirt'");
            perform(s, "$('menu').click();[...$('body').querySelectorAll('button')].find(b=>b.textContent==='Save & exit').click()");
            await(s, "$('hud').hidden && !$('picker').hidden");
        }
        try (ActivityScenario<LocalBloxdActivity> s = ActivityScenario.launch(LocalBloxdActivity.class)) {
            await(s, READY);
            perform(s, "$('recent').click();[...$('body').querySelectorAll('button')].find(b=>b.textContent.endsWith(' / " + name + "')).click()");
            await(s, "!$('hud').hidden && $('stats').textContent.includes('1 mined') && $('object').textContent==='Dirt'");
        }
    }
}
