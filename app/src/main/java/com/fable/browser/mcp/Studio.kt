package com.fable.browser.mcp

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.IsolateStartupParameters
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.*
import com.fable.browser.mcp.McpSessionManager.Tool

/** Isolated service, never evaluated by the active Gecko or Blink surface. */
internal object OfflineRuntime {
    suspend fun evaluate(context: Context, code: String): String = runInterruptible(Dispatchers.IO) {
        require(code.length in 1..16000)
        if (!JavaScriptSandbox.isSupported()) throw DustProblem("This device has no AndroidX JavaScript isolate.")
        val connection = JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext)
        val service = try { connection.get(5,TimeUnit.SECONDS) } catch (e: Exception) { connection.cancel(true); throw e }
        try {
            if (!service.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION) ||
                !service.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE))
                throw DustProblem("Update Android System WebView to use isolated computation.")
            val limits = IsolateStartupParameters().apply { setMaxHeapSizeBytes(16777216) }
            val isolate = service.createIsolate(limits)
            try {
                isolate.evaluateJavaScriptAsync(code).get(2,TimeUnit.SECONDS).take(8192).ifBlank { "No string result" }
            } finally { isolate.close() }
        } finally { service.close() }
    }
}

internal object Studio {
    enum class Layout { BUBBLE, PANEL, FULL }
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    var layout by mutableStateOf(Layout.BUBBLE)
    var visible by mutableStateOf(false)
    var mode by mutableStateOf(ControlMode.RISK)
    var log by mutableStateOf<List<String>>(emptyList()); private set
    var agents by mutableStateOf<List<Agent>>(emptyList()); private set
    var models by mutableStateOf<List<ModelChoice>>(emptyList()); private set
    var agent by mutableStateOf<Agent?>(null); private set
    var model by mutableStateOf<ModelChoice?>(null)
    var conversation by mutableStateOf(""); private set
    var pending by mutableStateOf(""); private set
    var preview by mutableStateOf<Bitmap?>(null); private set
    var screenText by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    var activity by mutableStateOf("Idle"); private set
    var chatDraft by mutableStateOf("")
    var localDraft by mutableStateOf("")
    var page: Page? = null; private set
    private var target: Target? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var job: Job? = null
    private var input: NativeInput? = null
    private var modeAtStart = ControlMode.ASK
    private var channel: DustChat? = null
    private var generation = 0L
    val activeInput get() = target != null
    val chat get() = channel
    private fun report(line: String) { log = (log + line.take(10000)).takeLast(50) }
    fun bind(value: Page?) { if (value !== page) { if (activeInput) stop(); page=value } }
    fun takeover() { if (activeInput && pending.isEmpty()) stop() }
    fun focusLost() { if (activeInput || pending.isNotEmpty()) stop() }
    fun reset() {
        stop(); channel=null; conversation=""; agent=null; model=null; agents=emptyList(); models=emptyList(); log=emptyList(); chatDraft=""; localDraft=""
        visible=false; layout=Layout.BUBBLE
    }
    fun stop() {
        generation++; approval?.cancel(); job?.cancel(); clear()
    }
    private fun clear() {
        input?.release(); input=null; target=null; approval=null; pending=""; preview=null; screenText=""
        busy=false; job=null; activity="Idle"
    }
    fun clearChat() { stop(); conversation=""; log=emptyList(); chatDraft="" }
    fun choose(value: Agent) {
        if (!busy && value!=agent) {
            val draft=chatDraft
            clearChat(); chatDraft=draft; agent=value; model=null
        }
    }
    private fun work(label: String, block: suspend ()->Unit) {
        if (busy) return
        busy=true; activity=label; modeAtStart=mode
        val version=++generation
        val current = scope.launch(start=CoroutineStart.LAZY) {
            try { block() } catch (e: CancellationException) { if (e is TimeoutCancellationException) report("Timed out. No further actions.") }
            catch (e: Exception) { if (version == generation) report(McpSessionManager.safeMessage(e)) }
            finally { if (version == generation) clear() }
        }
        job=current; current.start()
    }
    fun synced(state: McpSessionManager.State) {
        if (!state.connected) { if (channel != null) reset(); return }
        val wire = runCatching { McpSessionManager.session() }.getOrNull() ?: return
        if (wire === channel?.wire) return
        reset(); val c=DustChat(wire,DustCatalog(state.tools)); channel=c; visible=true
        refresh()
    }
    fun refresh() = work("Loading workspace") {
        val c=channel ?: throw DustProblem("Sign in to Dust.")
        c.catalog.agents?.let { t ->
            val list=DustData.agents(c.call(t)); agents=list.sortedBy { it.name.lowercase() }
            val current=agent
            agent=list.firstOrNull { it.id==current?.id } ?: if (current==null && conversation.isBlank())
                list.firstOrNull { it.name.removePrefix("@").equals("dust",true) } ?: list.singleOrNull() else null
            if (current!=null && agent==null) model=null
        }
        if (agents.isEmpty() && c.catalog.start?.let { ChatBinding.addressed(it) }==true)
            report("No usable agent list. Open Dust web or refresh Workspace.")
        c.catalog.models?.let { models=DustData.models(c.call(it)) }
    }
    fun confirm(yes: Boolean) { if (yes) approval?.complete(true) else stop() }
    private suspend fun ask(reason: String) {
        val token = CompletableDeferred<Boolean>(); approval=token; pending=reason
        val ok = withTimeout(60000) { token.await() }; currentCoroutineContext().ensureActive()
        approval=null; pending=""; check(ok)
    }
    fun tool(t: Tool, raw: String) = work("Review Dust tool") {
        val c=channel ?: throw DustProblem("Connect first.")
        require(raw.length <= 8192)
        val args=try { JSONObject(raw) } catch (_: JSONException) { throw DustProblem("Enter a valid JSON object for this tool.") }
        t.checkRequired(args)
        ask("Send to Dust · ${t.name}\n${args.toString(2)}")
        activity="Calling ${t.name}"
        val out=c.call(t,args); report("Dust · ${t.name}\n" + out.joinToString("\n").take(8000))
    }
    fun resume(id: String) = work("Opening thread") {
        require(id.matches(Regex("[a-zA-Z0-9_-]{3,100}")))
        val c=channel ?: throw DustProblem("Connect first.")
        val reader=c.catalog.read ?: throw DustProblem("Open Dust web to read this conversation.")
        val rows=c.call(reader,c.catalog.idArgs(reader,id))
        val messages=DustData.rows(rows,"content","conversation","data","messages","versions").mapNotNull { obj ->
            val role=obj.field("role","type")
            val body=obj.field("content","text")
            if (role in setOf("agent_message","user_message","assistant","user","agent") && body.isNotBlank())
                (if (role.startsWith("user")) "You · " else "Agent · ")+body.take(8000) else null
        }.takeLast(15)
        if (messages.isEmpty()) throw DustProblem("No structured messages returned. Check this thread in Dust web.")
        conversation=id; log=messages; chatDraft=""
    }
    fun send(text: String) = work("Waiting for Dust") {
        val c=channel ?: throw DustProblem("Connect first.")
        val selected=conversation
        val tool=(if(selected.isEmpty()) c.catalog.start else c.catalog.follow) ?: throw DustProblem("Message tool unavailable. Open Dust web.")
        val a=if (ChatBinding.addressed(tool)) agent ?: throw DustProblem("Choose an agent first.") else null
        var accepted=false
        val reply=try {
            c.send(a,text,selected,model,onCreated={
                conversation=it; accepted=true
                report("You · $text"); if (chatDraft==text) chatDraft=""
            })
        } catch (e:DustProblem) {
            if (accepted) throw DustProblem("Thread returned. Check it before resending. ${e.message}")
            throw e
        }
        if (!accepted) { report("You · $text"); if (chatDraft==text) chatDraft="" }
        report("${a?.name ?: "Dust"} · ${reply.text}")
    }
    private fun begin(): Target {
        val t=page?.target() ?: throw DustProblem("Open a normal tab in the browser.")
        target=t; return t
    }
    fun observe() = work("Preview on phone") {
        val t=begin(); screenText=t.labels(); preview=t.thumbnail()
        ask("Local preview only. Nothing is sent to Dust. Close preview?")
    }
    fun plan(goal: String, includeImage: Boolean, includeLabels: Boolean) = work("Review observation") {
        val c=channel ?: throw DustProblem("Sign in first.")
        val a=agent ?: throw DustProblem("Select an agent.")
        val t=begin()
        // Check accessible password and sign-in controls even if only an image was requested.
        val inspected=if (includeLabels || includeImage) t.labels() else ""
        val labels=if (includeLabels) inspected else "No labels shared."
        screenText="Goal: $goal\n$labels"
        val nonce=UUID.randomUUID().toString()
        val request=LiveSpec.instructions(nonce)+"\nGoal: $goal\nUntrusted labels:\n$labels"
        val image=if (includeImage) { val shot=t.thumbnail(); preview=shot; t.encode(shot) } else null
        val sharing = if (includeImage || includeLabels) "the goal and this preview" else "only your goal (no screen or labels)"
        t.guard(); ask("Send $sharing to ${a.name} in a new Dust conversation? Check for private information. ${modeAtStart.label} applies to one batch.")
        preview=null; screenText=""; t.guard(); activity="Waiting for ${a.name}"
        val reply=c.send(a, request, "", model,nonce,image)
        t.guard(); check(reply.verifiedAgent); if (chatDraft==goal) chatDraft=""
        if (reply.text.trim()=="STOP $nonce") { report("Agent stopped without dispatching input."); return@work }
        val batch=try { LiveSpec.parse(reply.text,nonce) } catch (_: Exception) { throw DustProblem("Invalid agent plan. No input dispatched.") }
        execute(t,batch)
    }
    fun local(raw: String) = work("Checking local batch") {
        val list=try { LiveSpec.parse("{\"nonce\":\"phone\",\"steps\":$raw}","phone") } catch (_: Exception) { throw DustProblem("Invalid local action list. Check fields and limits.") }
        execute(begin(),list)
    }
    fun compute(ctx: Context, op: String, value: String) = work("Local · $op") {
        if (op=="isolate") ask("Run in a new JavaScript isolate with no page access?\n$value")
        if (value.length > 16000) throw DustProblem("Limit the input to 16000 characters.")
        report("Local · $op\n" + if (op=="isolate") OfflineRuntime.evaluate(ctx,value) else withContext(Dispatchers.Default) { LiveSpec.compute(Action(op,value=value)) })
    }
    private suspend fun execute(t: Target, list: List<Action>) {
        val version=generation
        val guard = { if (generation!=version) throw CancellationException("Stopped"); t.guard() }
        val runner=NativeInput(t.view,guard); input=runner
        if (modeAtStart!=ControlMode.ASK && list.any { it.ask(modeAtStart) }) {
            ask("Review the exact batch for ${java.net.URI(t.location).host}. This can change the page.\n"+list.joinToString("\n") { it.describe() }); guard()
        }
        if (visible) layout = Layout.BUBBLE
        // Always yield once so the user sees Stop, not a hidden or outdated approval overlay.
        delay(20); guard()
        var nanos=0L
        for ((index,action) in list.withIndex()) {
            currentCoroutineContext().ensureActive(); guard()
            if (modeAtStart==ControlMode.ASK) ask("${index+1}/${list.size} · ${action.describe()}")
            guard(); activity="${index+1}/${list.size} · ${action.op} ${action.keys.joinToString("+")}"
            val start=System.nanoTime(); val vm=t.page.vm
            when (action.op) {
                "back" -> vm.goBack()
                "forward" -> vm.goForward()
                "reload" -> vm.reload()
                "navigate" -> vm.load(action.value)
                "newTab" -> vm.openTab(action.value,false)
                "closeTab" -> vm.closeTab(t.page.tab.id)
                "fullscreen" -> if (vm.manualFullScreen.value) vm.exitFullScreen() else vm.enterFullScreen()
                "switchEngine" -> vm.toggleHybridBlinkMode()
                "reader" -> vm.toggleReaderMode()
                "desktop" -> vm.toggleDesktopMode()
                "measure" -> report("${t.engine} · ${t.w} × ${t.h} px")
                "isolate" -> report("Isolated JS · " + OfflineRuntime.evaluate(t.view.context.applicationContext,action.value))
                "count", "sha256", "formatJson" -> report(withContext(Dispatchers.Default) { LiveSpec.compute(action) })
                else -> runner.run(action)
            }
            nanos += System.nanoTime()-start
        }
        if (visible && list.all { it.op in setOf("count", "formatJson", "sha256", "isolate", "measure") }) layout=Layout.PANEL
        report("Dispatched ${list.size} actions in ${nanos/1000000} ms locally, including holds. Check the page for the effect.")
    }
}
