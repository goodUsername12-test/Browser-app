package com.fable.browser.mcp

import android.view.*
import android.text.InputType
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import kotlinx.coroutines.*

@RunWith(AndroidJUnit4::class)
class LiveInputTest {
    private val instrument=InstrumentationRegistry.getInstrumentation()
    private class Probe: View(InstrumentationRegistry.getInstrumentation().targetContext) {
        val keys=mutableListOf<Int>(); val motion=mutableListOf<Int>()
        init { isFocusableInTouchMode=true; layout(0,0,600,600); requestFocus() }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean { keys.add(if(event.action==KeyEvent.ACTION_DOWN) event.keyCode else -event.keyCode); return true }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean { motion.add(event.actionMasked); return true }
    }
    @Test fun holdAndRelease() = runBlocking {
        withContext(Dispatchers.Main) {
            val v=Probe(); NativeInput(v){}.run(Action("hold",keys=listOf("W","D"),ms=30))
            assertEquals(listOf(KeyEvent.KEYCODE_W,KeyEvent.KEYCODE_D,-KeyEvent.KEYCODE_D,-KeyEvent.KEYCODE_W),v.keys)
        }
    }
    @Test fun interruptedPress() = runBlocking {
        withContext(Dispatchers.Main) {
            val v=Probe(); val press=launch(start=CoroutineStart.UNDISPATCHED) { NativeInput(v){}.run(Action("press",ms=2200)) }
            press.cancelAndJoin(); assertEquals(listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_CANCEL),v.motion)
        }
    }
    @Test fun tapSwipe() = runBlocking {
        withContext(Dispatchers.Main) {
            val v=Probe(); val runner=NativeInput(v){}
            runner.run(Action("tap",x=350,y=250,ms=10)); runner.run(Action("swipe",x=300,y=250,x2=100,y2=500,ms=65))
            assertEquals(listOf(0,1,0),v.motion.take(3)); assertTrue(2 in v.motion); assertEquals(1,v.motion.last())
        }
    }
    @Test fun oneShotText() = runBlocking {
        withContext(Dispatchers.Main) {
            val v=EditText(instrument.targetContext); v.inputType=InputType.TYPE_CLASS_TEXT; v.setText("before")
            v.layout(0,0,600,100); v.requestFocus(); val runner=NativeInput(v){}
            runner.run(Action("replace",value="Hello 🟢")); assertEquals("Hello 🟢", v.text.toString())
            runner.run(Action("clear")); assertEquals("",v.text.toString())
        }
    }
    @Test fun passwordBlocked() = runBlocking {
        withContext(Dispatchers.Main) {
            val v=EditText(instrument.targetContext); v.inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            v.layout(0,0,600,100); v.requestFocus()
            assertTrue(runCatching { NativeInput(v){}.run(Action("insert", value="unsafe")) }.isFailure)
            assertEquals("",v.text.toString())
        }
    }
}
