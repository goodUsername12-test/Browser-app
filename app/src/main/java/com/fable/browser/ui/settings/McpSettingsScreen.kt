package com.fable.browser.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fable.browser.mcp.*
import com.fable.browser.mcp.Studio.Layout
import org.json.JSONObject

internal fun externalDust(context: Context, url: String) {
    val link=Uri.parse(url)
    require(link.scheme=="https" && (link.host=="dust.tt" || link.host?.endsWith(".dust.tt")==true))
    val intent=Intent(Intent.ACTION_VIEW,link).addCategory(Intent.CATEGORY_BROWSABLE)
    val external=context.packageManager.queryIntentActivities(intent,0).map { it.activityInfo.packageName }.distinct().filterNot { it==context.packageName }
    if (external.isEmpty()) { Toast.makeText(context,"Use another browser for Dust sign-in.",Toast.LENGTH_LONG).show(); error("No browser") }
    val options=external.map { Intent(intent).setPackage(it) }
    val open=if (options.size==1) options.first() else Intent.createChooser(options.first(),"Open Dust").apply {
        putExtra(Intent.EXTRA_INITIAL_INTENTS,options.drop(1).toTypedArray())
    }
    context.startActivity(open)
}

@Composable private fun Strip(children: @Composable RowScope.()->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically,content=children)
}
@Composable private fun Label(text:String) { Text(text,style=MaterialTheme.typography.titleMedium) }
@Composable private fun Hint(text:String) { Text(text,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
@Composable private fun Stop() {
    Button(onClick={Studio.stop()},colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error,contentColor=MaterialTheme.colorScheme.onError)) { Text("Stop") }
}
@Composable private fun Modes() {
    Strip { ControlMode.entries.forEach { mode -> FilterChip(selected=Studio.mode==mode,onClick={Studio.mode=mode},enabled=!Studio.busy,label={Text(mode.label)}) } }
    Hint(Studio.mode.help)
}
@Composable private fun Approval() {
    if (Studio.pending.isEmpty()) return
    BackHandler { Studio.stop() }
    Surface(tonalElevation=8.dp,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Label("Your approval")
            Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState())) {
                Text(Studio.pending)
                if (Studio.screenText.isNotBlank()) Text(Studio.screenText)
                Studio.preview?.let { Image(it.asImageBitmap(),"Page preview",Modifier.fillMaxWidth().heightIn(max=240.dp)) }
            }
            Strip {
                Button(onClick={Studio.confirm(true)}) { Text(if(Studio.pending.startsWith("Local preview")) "Done" else "Approve") }
                OutlinedButton(onClick={Studio.confirm(false)}) { Text("Cancel") }
            }
        }
    }
}
@Composable private fun Workspace(state: McpSessionManager.State) {
    val context=LocalContext.current
    val cat=Studio.chat?.catalog
    val tool=if (Studio.conversation.isEmpty()) cat?.start else cat?.follow
    val selected=Studio.model
    val effort=if (tool!=null && cat!=null) cat.efforts(tool,selected) else emptyList()
    if (state.connected) {
        Strip {
            OutlinedButton(onClick={Studio.refresh()},enabled=!Studio.busy) { Text("Refresh") }
            Studio.agents.forEach { a -> FilterChip(selected=Studio.agent==a,onClick={Studio.choose(a)},enabled=!Studio.busy,label={Text("@${a.name}")}) }
        }
        if (cat!=null && tool!=null && cat.selection(tool)!=null) {
            Strip {
                FilterChip(selected=selected==null,onClick={Studio.model=null},label={Text("Agent default")})
                (Studio.models+cat.offers(tool)).distinct().forEach { m -> FilterChip(selected=selected?.model==m.model && selected?.provider==m.provider,onClick={Studio.model=m},label={Text(m.model)}) }
            }
            if (Studio.models.isEmpty() && cat.offers(tool).isEmpty()) {
                var provider by remember { mutableStateOf("") }; var model by remember { mutableStateOf("") }
                OutlinedTextField(provider,{provider=it.take(75)},label={Text("Provider ID")},singleLine=true)
                OutlinedTextField(model,{model=it.take(140)},label={Text("Model ID")},singleLine=true)
                OutlinedButton(onClick={Studio.model=ModelChoice(provider.trim(),model.trim())},enabled=provider.isNotBlank() && model.isNotBlank()) { Text("Use model for messages") }
            }
            if (selected!=null) {
                Hint("${selected.provider} · ${selected.model} · ${selected.effort.ifBlank { "default effort" }}")
                if (effort.isNotEmpty()) Strip {
                    (listOf("")+effort).forEach { e -> FilterChip(selected=e==selected.effort,onClick={Studio.model=selected.copy(effort=e)},label={Text(e.ifEmpty { "Default" })}) }
                }
            }
        } else Hint("Uses the agent’s model. Open Dust web for its full model and reasoning picker.")
    }
    OutlinedButton(onClick={runCatching { externalDust(context,if (state.endpoint==McpSessionManager.EU) "https://eu.dust.tt/" else "https://dust.tt/") }}) { Text("Dust web · Models, Pods, agents & connections") }
    Hint("Use an agent configured for GitHub, Mobilebox or your other connections. Only tools exposed by Dust appear below.")
}
@Composable private fun Tools(state: McpSessionManager.State) {
    var query by remember { mutableStateOf("") }; var selected by remember(state.tools) { mutableStateOf<McpSessionManager.Tool?>(null) }
    var args by remember(selected) { mutableStateOf("{}") }
    OutlinedTextField(query,{query=it.take(100)},singleLine=true,label={Text("Search ${state.tools.size} Dust tools")},modifier=Modifier.fillMaxWidth())
    Strip { state.tools.filter { it.name.contains(query,true) }.forEach { tool ->
        FilterChip(selected=tool==selected,onClick={selected=tool},label={Text(tool.name)})
    } }
    selected?.let { tool ->
        Text(tool.description); SelectionContainer { Hint(tool.inputSchema.take(4000)) }
        OutlinedTextField(args,{args=it.take(8192)},label={Text("Arguments · JSON")},maxLines=7,modifier=Modifier.fillMaxWidth())
        Button(onClick={Studio.tool(tool,args)},enabled=!Studio.busy) { Text("Review call") }
    }
}
@Composable private fun Log() {
    val scroll=rememberScrollState()
    LaunchedEffect(Studio.log) { scroll.scrollTo(scroll.maxValue) }
    if (Studio.log.isNotEmpty()) Column(Modifier.fillMaxWidth().heightIn(max=245.dp).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Studio.log.takeLast(15).forEach { text ->
            Surface(shape=RoundedCornerShape(12.dp),color=if (text.startsWith("You ·")) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                SelectionContainer { Text(text,Modifier.padding(10.dp),style=MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
@Composable private fun Chat(state: McpSessionManager.State, inTab: Boolean) {
    val cat=Studio.chat?.catalog
    val current=Studio.agent
    val destination=if(Studio.conversation.isBlank()) cat?.start else cat?.follow
    val addressed=destination?.let { ChatBinding.addressed(it) }==true
    val ctx=LocalContext.current
    var image by remember { mutableStateOf(false) }
    var labels by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf(false) }
    var thread by remember { mutableStateOf("") }
    val canImage=cat!=null && cat.start?.let { cat.imageField(it) }!=null
    if (state.connected) {
        Strip {
            Text(if(!addressed) "Dust default" else current?.let { "@${it.name.removePrefix("@")}" } ?: "Choose agent under Workspace")
            TextButton(onClick={Studio.clearChat()},enabled=!Studio.busy) { Text("New chat") }
            if (cat?.read!=null) TextButton(onClick={resume=!resume},enabled=!Studio.busy) { Text("Resume") }
        }
        if (Studio.conversation.isNotBlank()) Hint("Thread · ${Studio.conversation}")
        if (destination==null) Hint("Dust did not expose this message action. Open Dust web instead.")
        if (Studio.model!=null) {
            TextButton(onClick={Studio.model=null},enabled=!Studio.busy) { Text("Use agent default instead of ${Studio.model?.model}") }
        }
        if (resume) {
            OutlinedTextField(thread,{thread=it.trim().take(100)},label={Text("Dust conversation ID")},singleLine=true)
            OutlinedButton(onClick={Studio.resume(thread);resume=false},enabled=!Studio.busy && thread.isNotBlank()) { Text("Load messages") }
        }
        OutlinedTextField(Studio.chatDraft,{Studio.chatDraft=it.take(12000)},modifier=Modifier.fillMaxWidth(),label={Text("Message or goal")},maxLines=5)
        if (inTab) Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(labels,{labels=it}); Text("Include reviewed control labels") }
        if (canImage && inTab) Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(image,{image=it}); Text("Request image preview") }
        Strip {
            val ready=Studio.chatDraft.isNotBlank() && (!addressed || current!=null) && !Studio.busy
            Button(onClick={Studio.send(Studio.chatDraft)},enabled=ready && destination!=null) { Text("Send") }
            if (inTab) OutlinedButton(onClick={Studio.plan(Studio.chatDraft,image && canImage,labels)},enabled=ready && current!=null && cat?.canPlan==true) { Text("Plan on tab") }
        }
        TextButton(onClick={runCatching { externalDust(ctx,if (state.endpoint==McpSessionManager.EU) "https://eu.dust.tt/" else "https://dust.tt/") }}, enabled=!Studio.busy) { Text("Open Dust web · no draft sent") }
        if (inTab) Hint("Plan on tab starts a new Dust conversation. By default it sends your goal, not the page. Review any labels or image before sharing.")
    } else Hint("Offline mode. Sign in under Settings to chat with Dust.")
}
@Composable private fun Local(inTab: Boolean) {
    val context=LocalContext.current
    if (inTab) {
        Modes()
        Strip {
            OutlinedButton(onClick={Studio.observe()},enabled=!Studio.busy) { Text("Preview tab") }
            OutlinedButton(onClick={Studio.localDraft="""[{"op":"hold","keys":["W","D"],"ms":350}]"""}) { Text("W + D example") }
            OutlinedButton(onClick={Studio.localDraft="""[{"op":"replace","value":"Hello"}]"""}) { Text("Replace example") }
        }
    }
    OutlinedTextField(Studio.localDraft,{Studio.localDraft=it.take(16000)},modifier=Modifier.fillMaxWidth(),label={Text(if (inTab) "Action list or scratch text" else "Scratch text or expression")},maxLines=7)
    Strip {
        if (inTab) Button(onClick={Studio.local(Studio.localDraft)},enabled=!Studio.busy) { Text("Run batch") }
        listOf("count" to "Count", "sha256" to "SHA-256", "formatJson" to "Format JSON", "isolate" to "Isolated JS").forEach { (op,name) ->
            OutlinedButton(onClick={Studio.compute(context.applicationContext,op,Studio.localDraft)},enabled=!Studio.busy) { Text(name) }
        }
    }
    Hint("Isolated JS runs separately from the site on supported devices. Return a string, e.g. String(6*7). No page access or shell.")
    if (inTab) Hint("Coordinates 0 to 1000. Up to 16 actions and 8 seconds. Touch the screen to interrupt. A dispatched input is not proof the page accepted it.")
}
@Composable private fun Body(state: McpSessionManager.State, inTab: Boolean) {
    var section by remember(state.connected) { mutableStateOf(if (state.connected) "Chat" else "Local") }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Strip { (if(state.connected) listOf("Chat","Workspace","Tools","Local") else listOf("Local","Workspace")).forEach { item ->
            FilterChip(selected=item==section,onClick={section=item},label={Text(item)})
        } }
        Log()
        when(section) {
            "Local" -> Local(inTab)
            "Workspace" -> Workspace(state)
            "Tools" -> Tools(state)
            else -> Chat(state,inTab)
        }
        Spacer(Modifier.height(18.dp))
    }
}
@Composable fun McpSettingsScreen(onBack: () -> Unit, onBrowser: () -> Unit, onWeb: (Boolean) -> Unit) {
    val state by McpSessionManager.state.collectAsStateWithLifecycle()
    var eu by remember { mutableStateOf(state.endpoint==McpSessionManager.EU) }
    val ctx=LocalContext.current
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={Studio.stop();onBack()}) { Text("Back") }
            Text("Dust AI & Live Control",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
            if (Studio.busy) Stop()
        }
        if (Studio.pending.isNotEmpty()) { Approval(); return@Column }
        Column(Modifier.fillMaxWidth().heightIn(max=290.dp).verticalScroll(rememberScrollState()).padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(state.status,color=MaterialTheme.colorScheme.primary)
            if (state.connecting) {
                if (state.code.isNotEmpty()) {
                    SelectionContainer { Text(state.code,style=MaterialTheme.typography.headlineMedium) }
                    Text(state.verify); Button(onClick={runCatching { externalDust(ctx,state.verify) }}) { Text("Open Dust to approve") }
                }
                TextButton(onClick={McpSessionManager.disconnect()}) { Text("Cancel login") }
            } else {
                if (!state.connected) {
                    Strip {
                        Button(onClick={Studio.stop(); McpSessionManager.connect(eu,true)}) { Text("Sign in with Dust") }
                        FilterChip(eu,{eu=!eu},{Text(if(eu) "EU" else "Global")})
                    }
                    TextButton(onClick={Studio.stop();McpSessionManager.connect(eu,false)}) { Text("Use browser sign-in instead") }
                    Hint("Requests a device code when Dust allows it. Otherwise sign in through the browser. Sessions last up to one hour.")
                }
                Strip {
                    OutlinedButton(onClick={Studio.stop();Studio.visible=false;onWeb(if (state.connected) state.endpoint==McpSessionManager.EU else eu)},enabled=!Studio.busy) { Text("Dust web in Fable") }
                    Button(onClick={Studio.visible=true;Studio.layout=Layout.PANEL;onBrowser()},enabled=!Studio.busy) { Text("Open on tab") }
                    if (state.connected) OutlinedButton(onClick={Studio.reset();McpSessionManager.disconnect()}) { Text("Disconnect") }
                }
                Hint("Dust web uses its own sign-in. It cannot run the phone's local tools or see your draft.")
                Modes()
            }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f)) { Body(state,false) }
    }
}

@Composable internal fun DustHud(toolbarAtTop:Boolean, showToolbar:Boolean, blocked:Boolean) {
    if (!Studio.visible || blocked) return
    val state by McpSessionManager.state.collectAsStateWithLifecycle()
    val compact=Studio.layout==Layout.BUBBLE
    val expanded=Studio.layout==Layout.FULL
    val approving=Studio.pending.isNotEmpty()
    BackHandler(enabled=!compact || Studio.busy) { Studio.stop(); Studio.layout=Layout.BUBBLE }
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(bottom=if(showToolbar && !toolbarAtTop) 64.dp else 6.dp,top=if (showToolbar && toolbarAtTop) 58.dp else 4.dp),contentAlignment=Alignment.BottomEnd) {
        if (compact && !approving) {
            Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                if (Studio.busy) Stop()
                FilledTonalButton(onClick={Studio.layout=Layout.PANEL}) { Text(if (Studio.busy) Studio.activity else "AI") }
            }
        } else {
            Surface(Modifier.fillMaxWidth().fillMaxHeight(if(expanded || approving) 1f else 0.55f),shape=RoundedCornerShape(20.dp),tonalElevation=8.dp,shadowElevation=8.dp) {
                Column(Modifier.padding(6.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(if(Studio.busy) Studio.activity else "Fable AI",Modifier.weight(1f),maxLines=1,style=MaterialTheme.typography.labelLarge)
                        if (Studio.busy) Stop()
                        if (!approving) {
                            TextButton(onClick={Studio.layout=if(expanded) Layout.PANEL else Layout.FULL}) { Text(if(expanded) "Half" else "Full") }
                            TextButton(onClick={Studio.layout=Layout.BUBBLE}) { Text("Mini") }
                            TextButton(onClick={Studio.stop();Studio.visible=false}) { Text("Hide") }
                        }
                    }
                    if (approving) Approval() else Box(Modifier.weight(1f)) { Body(state,true) }
                }
            }
        }
    }
}
