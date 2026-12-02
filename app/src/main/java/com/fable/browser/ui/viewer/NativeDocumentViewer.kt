package com.fable.browser.ui.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.PlaybackParams
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class ViewerDocKind { PDF, VIDEO, IMAGE, TEXT }

data class ViewerDocumentRequest(
    val filePath: String,
    val displayName: String,
    val kind: ViewerDocKind
)

object NativeDocumentViewerState {
    private val _activeDoc = MutableStateFlow<ViewerDocumentRequest?>(null)
    val activeDoc: StateFlow<ViewerDocumentRequest?> = _activeDoc.asStateFlow()

    fun open(req: ViewerDocumentRequest) {
        _activeDoc.value = req
    }

    fun close() {
        _activeDoc.value = null
    }

    fun classifyKind(fileName: String, mimeType: String?): ViewerDocKind? {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = mimeType.orEmpty().lowercase(Locale.US)
        return when {
            ext == "pdf" || mime == "application/pdf" -> ViewerDocKind.PDF
            ext in setOf("mp4", "webm", "mkv", "mov", "3gp", "m4v") || mime.startsWith("video/") -> ViewerDocKind.VIDEO
            ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif") || mime.startsWith("image/") -> ViewerDocKind.IMAGE
            ext in setOf("txt", "md", "json", "csv", "tsv", "log", "xml", "yaml", "yml", "ini", "toml", "js", "mjs", "ts", "tsx", "jsx", "css", "kt", "java", "py", "cpp", "cc", "c", "h", "hpp", "rs", "go", "sh", "sql") ||
                (mime.startsWith("text/") && mime != "text/html") || mime == "application/json" -> ViewerDocKind.TEXT
            else -> null
        }
    }
}

private val VwBg = Color(0xFF101319)
private val VwBar = Color(0xFF1A1E27)
private val VwText = Color(0xFFE6EDF3)
private val VwSub = Color(0xFF8B949E)
private val VwBlue = Color(0xFF4C8DF6)

@Composable
fun NativeDocumentViewerOverlay(
    request: ViewerDocumentRequest,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(color = VwBg, modifier = modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().background(VwBar).padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = VwText)
                }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text(request.displayName, color = VwText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Native ${request.kind.name} Renderer", color = VwBlue, fontSize = 10.sp)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (request.kind) {
                    ViewerDocKind.PDF -> NativePdfView(File(request.filePath))
                    ViewerDocKind.VIDEO -> NativeVideoView(File(request.filePath))
                    ViewerDocKind.IMAGE -> NativeImageView(File(request.filePath))
                    ViewerDocKind.TEXT -> NativeStreamingTextView(File(request.filePath))
                }
            }
        }
    }
}

@Composable
private fun NativePdfView(file: File) {
    var pageCount by remember(file) { mutableIntStateOf(0) }
    var currentPage by remember(file) { mutableIntStateOf(0) }
    var zoom by remember(file) { mutableFloatStateOf(1.5f) }
    var invertDark by remember(file) { mutableStateOf(false) }
    var bitmap by remember(file) { mutableStateOf<Bitmap?>(null) }
    var errorMsg by remember(file) { mutableStateOf<String?>(null) }

    val pageCache = remember(file) {
        object : LruCache<String, Bitmap>(4) {
            override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
                if (evicted && !oldValue.isRecycled) oldValue.recycle()
            }
        }
    }

    var pfd by remember(file) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var renderer by remember(file) { mutableStateOf<PdfRenderer?>(null) }

    DisposableEffect(file) {
        try {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(fd)
            pfd = fd
            renderer = r
            pageCount = r.pageCount
        } catch (t: Throwable) {
            errorMsg = "Cannot open PDF: ${t.message}"
        }
        onDispose {
            pageCache.evictAll()
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    LaunchedEffect(renderer, currentPage, zoom) {
        val r = renderer ?: return@LaunchedEffect
        if (pageCount <= 0 || currentPage !in 0 until pageCount) return@LaunchedEffect
        val key = "${currentPage}_${(zoom * 10).toInt()}"
        val cached = pageCache.get(key)
        if (cached != null && !cached.isRecycled) {
            bitmap = cached
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.IO) {
            runCatching {
                r.openPage(currentPage).use { page ->
                    val scale = zoom.coerceIn(1.0f, 3.0f)
                    val w = (page.width * scale).toInt().coerceIn(320, 2400)
                    val h = (page.height * scale).toInt().coerceIn(320, 3200)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
        }
        if (rendered != null) {
            pageCache.put(key, rendered)
            bitmap = rendered
        }
    }

    val invertMatrix = remember {
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().background(Color(0xFF151921)).padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = { if (currentPage > 0) currentPage-- }, enabled = currentPage > 0, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Outlined.ChevronLeft, "Prev", tint = VwText)
            }
            Text(
                if (pageCount > 0) "Page ${currentPage + 1} / $pageCount" else "0 pages",
                color = VwText, fontSize = 11.sp, fontFamily = FontFamily.Monospace
            )
            IconButton(onClick = { if (currentPage + 1 < pageCount) currentPage++ }, enabled = currentPage + 1 < pageCount, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Outlined.ChevronRight, "Next", tint = VwText)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { zoom = (zoom - 0.35f).coerceAtLeast(1.0f) }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Remove, "Zoom out", tint = VwSub)
            }
            Text("${(zoom * 100).toInt()}%", color = VwSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            IconButton(onClick = { zoom = (zoom + 0.35f).coerceAtMost(3.0f) }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Add, "Zoom in", tint = VwSub)
            }
            Text(
                if (invertDark) "Light" else "Dark",
                color = VwBlue, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(5.dp)).clickable { invertDark = !invertDark }.padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val err = errorMsg
            val bmp = bitmap
            when {
                err != null -> Text(err, color = Color(0xFFF85149), fontSize = 12.sp, modifier = Modifier.padding(16.dp))
                bmp != null && !bmp.isRecycled -> {
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp)) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "PDF Page ${currentPage + 1}",
                            contentScale = ContentScale.FillWidth,
                            colorFilter = if (invertDark) invertMatrix else null,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                else -> CircularProgressIndicator(color = VwBlue)
            }
        }
    }
}

@Composable
private fun NativeVideoView(file: File) {
    var speed by remember(file) { mutableFloatStateOf(1.0f) }
    var mediaPlayerRef by remember(file) { mutableStateOf<android.media.MediaPlayer?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth().background(Color(0xFF151921)).padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text("Speed:", color = VwSub, fontSize = 11.sp)
            listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { sp ->
                val sel = speed == sp
                Text(
                    "${sp}x",
                    color = if (sel) Color.White else VwSub,
                    fontSize = 10.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (sel) VwBlue else Color.Transparent)
                        .clickable {
                            speed = sp
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                runCatching { mediaPlayerRef?.playbackParams = PlaybackParams().setSpeed(sp) }
                            }
                        }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth().background(Color.Black),
            factory = { ctx ->
                VideoView(ctx).apply {
                    val mc = MediaController(ctx)
                    mc.setAnchorView(this)
                    setMediaController(mc)
                    setVideoPath(file.absolutePath)
                    setOnPreparedListener { mp ->
                        mediaPlayerRef = mp
                        mp.isLooping = false
                        start()
                    }
                }
            }
        )
    }
}

@Composable
private fun NativeImageView(file: File) {
    var bmp by remember(file) { mutableStateOf<Bitmap?>(null) }
    var dims by remember(file) { mutableStateOf("") }

    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            dims = "${opts.outWidth} × ${opts.outHeight} px · ${file.length() / 1024} KB"
            var sample = 1
            while (opts.outWidth / sample > 2048 || opts.outHeight / sample > 2048) sample *= 2
            val dec = BitmapFactory.Options().apply { inSampleSize = sample }
            bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath, dec) }.getOrNull()
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (dims.isNotBlank()) {
            Text(dims, color = VwSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val img = bmp
            if (img != null) {
                Image(bitmap = img.asImageBitmap(), contentDescription = file.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp))
            } else {
                CircularProgressIndicator(color = VwBlue)
            }
        }
    }
}

@Composable
private fun NativeStreamingTextView(file: File) {
    var lines by remember(file) { mutableStateOf<List<String>>(emptyList()) }
    var truncated by remember(file) { mutableStateOf(false) }
    var query by remember(file) { mutableStateOf("") }

    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val loaded = ArrayList<String>(512)
            var wasCut = false
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { br ->
                    var count = 0
                    while (true) {
                        val ln = br.readLine() ?: break
                        if (count++ >= 12_000) {
                            wasCut = true
                            break
                        }
                        loaded += ln.take(2000)
                    }
                }
            }
            lines = loaded
            truncated = wasCut
        }
    }

    val filtered = remember(lines, query) {
        if (query.isBlank()) lines.mapIndexed { i, l -> (i + 1) to l }
        else lines.mapIndexedNotNull { i, l -> if (l.contains(query, true)) (i + 1) to l else null }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().background(Color(0xFF151921)).padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(6.dp)).background(VwBar).padding(horizontal = 8.dp)
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = VwText, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(VwBlue),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text("Search in file (${lines.size} lines)...", color = VwSub, fontSize = 11.sp)
                        inner()
                    }
                )
            }
            Text("${filtered.size} lines${if (truncated) "+" else ""}", color = VwSub, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp)) {
            itemsIndexed(filtered, key = { _, pair -> pair.first }) { _, (lineNum, text) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)) {
                    Text(
                        "$lineNum",
                        color = VwSub.copy(alpha = 0.6f),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(36.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        highlightViewerLine(text),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

private fun highlightViewerLine(line: String): AnnotatedString = buildAnnotatedString {
    val t = line.trimStart()
    if (t.startsWith("//") || t.startsWith("#") || t.startsWith("/*") || t.startsWith("*")) {
        withStyle(SpanStyle(color = Color(0xFF8B949E))) { append(line) }
        return@buildAnnotatedString
    }
    var i = 0
    val n = line.length
    val kws = setOf("fun", "val", "var", "class", "object", "return", "if", "else", "for", "while", "function", "const", "let", "import", "export", "def", "async", "await", "true", "false", "null")
    while (i < n) {
        val c = line[i]
        if (c == '"' || c == '\'') {
            val q = c
            val st = i++
            while (i < n && line[i] != q) { if (line[i] == '\\') i++; i++ }
            if (i < n) i++
            withStyle(SpanStyle(color = Color(0xFF98C379))) { append(line.substring(st, i)) }
        } else if (c.isLetter() || c == '_') {
            val st = i++
            while (i < n && (line[i].isLetterOrDigit() || line[i] == '_')) i++
            val w = line.substring(st, i)
            withStyle(SpanStyle(color = if (w in kws) Color(0xFFC678DD) else VwText)) { append(w) }
        } else {
            withStyle(SpanStyle(color = VwText)) { append(c) }
            i++
        }
    }
}
