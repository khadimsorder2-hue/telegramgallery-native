package com.md.clouddrive

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.util.Xml
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.content.FileProvider
import com.github.junrar.Archive
import io.noties.markwon.Markwon
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.*
import java.util.Locale

/**
 * Universal In-App File Viewer (v10.0):
 * Opens virtually every file format directly inside TeleCloud:
 * - Office: .docx, .xlsx, .pptx, .odt, .csv, .tsv
 * - E-Books: .epub
 * - Markdown: .md, .markdown (Markwon native)
 * - Web & Vector: .html, .htm, .svg (sandboxed WebView + Source toggle)
 * - Code & Config: .kt, .java, .py, .js, .ts, .json, .xml, .yaml, .sql, .sh, .c, .cpp, .css, .txt, .log, etc.
 * - Archives: .rar (junrar), .7z / .tar / .tgz / .tar.gz / .gz / .bz2 / .xz (commons-compress + xz)
 * - Android Packages: .apk (PackageManager icon, version, SDK, permissions inspector)
 * - Fallback: Hex + ASCII inspector for arbitrary binary files
 */
class UniversalFileViewerActivity : AppCompatActivity() {

    companion object {
        private const val X_PATH = "path"
        private const val X_NAME = "name"

        fun open(ctx: Context, filePath: String, fileName: String) {
            ctx.startActivity(Intent(ctx, UniversalFileViewerActivity::class.java).apply {
                putExtra(X_PATH, filePath)
                putExtra(X_NAME, fileName)
            })
        }

        private val CODE_EXTS = setOf(
            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "json", "xml",
            "yaml", "yml", "sql", "sh", "bash", "zsh", "c", "cpp", "cc", "h", "hpp",
            "cs", "go", "rs", "php", "rb", "swift", "dart", "css", "scss", "less",
            "ini", "cfg", "conf", "toml", "properties", "gradle", "env", "log", "txt",
            "gitignore", "dockerfile", "makefile", "bat", "ps1", "r", "lua", "pl"
        )

        private val ARCHIVE_EXTS = setOf("rar", "7z", "tar", "tgz", "gz", "bz2", "xz")

        fun isSupportedLabel(ext: String): Int = when (ext.lowercase(Locale.US)) {
            "docx", "xlsx", "pptx", "odt", "csv", "tsv", "epub" -> R.string.open_doc_in_app
            "md", "markdown", "html", "htm", "svg" -> R.string.open_doc_in_app
            "apk" -> R.string.open_apk_in_app
            in ARCHIVE_EXTS -> R.string.open_archive_in_app
            in CODE_EXTS -> R.string.open_text_in_app
            else -> R.string.open_in_app_universal
        }
    }

    private lateinit var webView: WebView
    private lateinit var textScroll: ScrollView
    private lateinit var textView: TextView
    private lateinit var listView: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var actionBtn: Button

    private var filePath = ""
    private var fileName = ""
    private var showingSource = false
    private lateinit var liveUploadController: LiveUploadBarController
    private lateinit var uvUploadBtn: ImageButton

    override fun onDestroy() {
        if (::liveUploadController.isInitialized) liveUploadController.detach()
        if (::webView.isInitialized) {
            try {
                webView.stopLoading()
                (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                webView.destroy()
            } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityHelper.applyScreenSecurity(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_universal_viewer)
        val contentRoot = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(contentRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(contentRoot)
        window.decorView.post { UiPolish.polishTree(window.decorView) }
        ThemeHelper.applySystemBars(this)

        filePath = intent.getStringExtra(X_PATH) ?: ""
        fileName = intent.getStringExtra(X_NAME) ?: File(filePath).name

        webView = findViewById(R.id.uvWebView)
        textScroll = findViewById(R.id.uvTextScroll)
        textView = findViewById(R.id.uvTextView)
        listView = findViewById(R.id.uvListView)
        progress = findViewById(R.id.uvProgress)
        titleView = findViewById(R.id.uvTitle)
        subtitleView = findViewById(R.id.uvSubtitle)
        actionBtn = findViewById(R.id.uvActionBtn)

        webView.setBackgroundColor(
            if (ThemeHelper.isLight(this)) ThemeHelper.BG_LIGHT else 0xFF0B111A.toInt()
        )
        webView.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = false
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            blockNetworkLoads = true
            blockNetworkImage = true
        }
        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean = true
            override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                // Never show system "check internet / try again" page for local previews
            }
        }

        findViewById<ImageButton>(R.id.uvBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.uvExternalBtn).setOnClickListener { openExternally() }
        uvUploadBtn = findViewById(R.id.uvUploadBtn)
        val localF = File(filePath)
        val refreshUploadIcon = {
            val uploaded = localF.exists() && LocalUploadTracker.isUploaded(this, localF)
            uvUploadBtn.setImageResource(if (uploaded) R.drawable.ic_cloud_done else R.drawable.ic_cloud_upload)
            uvUploadBtn.setColorFilter(if (uploaded) Color.parseColor("#22C55E") else Color.parseColor("#2AABEE"))
        }
        refreshUploadIcon()
        uvUploadBtn.setOnClickListener {
            if (localF.exists()) {
                CloudFolderPicker.show(this, listOf(localF)) { _, _ -> refreshUploadIcon() }
            }
        }
        liveUploadController = LiveUploadBarController(this) { refreshUploadIcon() }
        liveUploadController.attach()

        val file = File(filePath)
        titleView.text = fileName
        if (!file.exists()) {
            progress.visibility = View.GONE
            showPlainText("ফাইল লোকালে পাওয়া যায়নি।\n\nআগে ডাউনলোড/সিঙ্ক সম্পন্ন হোক, তারপর আবার খুলুন।\n\nFile not found in cache. Download/sync first, then open again.")
            return
        }

        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        val isTarGz = fileName.lowercase(Locale.US).endsWith(".tar.gz")
        subtitleView.text = "${ext.uppercase(Locale.US).ifEmpty { "FILE" }}  •  ${Media.formatBytes(file.length())}"

        Thread {
            try {
                when {
                    ext == "docx" -> renderHtml(parseDocxToHtml(file))
                    ext == "odt" -> renderHtml(parseOdtToHtml(file))
                    ext == "xlsx" -> renderHtml(parseXlsxToHtml(file))
                    ext == "pptx" -> renderHtml(parsePptxToHtml(file))
                    ext == "epub" -> renderHtml(parseEpubToHtml(file))
                    ext == "xls" -> renderHtml(parseXlsToHtml(file))
                    ext == "ttf" || ext == "otf" -> renderHtml(fontPreviewHtml(file))
                    ext == "csv" || ext == "tsv" -> renderHtml(parseCsvToHtml(file, if (ext == "tsv") '\t' else ','))
                    ext == "md" || ext == "markdown" -> {
                        val md = readTextCapped(file, 512 * 1024)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            progress.visibility = View.GONE
                            textScroll.visibility = View.VISIBLE
                            Markwon.create(this).setMarkdown(textView, md)
                            showTools(canFind = false)
                        }
                    }
                    ext == "html" || ext == "htm" || ext == "svg" -> {
                        val raw = readTextCapped(file, 512 * 1024)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            actionBtn.visibility = View.VISIBLE
                            actionBtn.text = "Source"
                            actionBtn.setOnClickListener {
                                showingSource = !showingSource
                                actionBtn.text = if (showingSource) "Preview" else "Source"
                                if (showingSource) renderHtml(renderCodeHtml(raw, ext))
                                else renderRawWeb(raw, ext == "svg")
                            }
                        }
                        renderRawWeb(raw, ext == "svg")
                    }
                    ext == "apks" || ext == "xapk" || ext == "apkm" -> {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                SplitApkInstaller.showInstallSheet(this, file) { finish() }
                            }
                        }
                    }
                    ext == "apk" -> renderHtml(inspectApkToHtml(file))
                    isTarGz || ext in ARCHIVE_EXTS -> openArchive(file, ext, isTarGz)
                    ext in CODE_EXTS -> {
                        var raw = readTextCapped(file, 512 * 1024)
                        if (ext == "json") raw = prettyPrintJson(raw)
                        renderHtml(renderCodeHtml(raw, ext))
                    }
                    looksLikeText(file) -> {
                        val raw = readTextCapped(file, 512 * 1024)
                        renderHtml(renderCodeHtml(raw, "txt"))
                    }
                    else -> renderHtml(renderHexInspectorHtml(file))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    showPlainText("এই ফাইল প্রিভিউ করা যায়নি:\n${e.message}\n\nউপরে ডানদিকের বাটন দিয়ে অন্য অ্যাপে খুলুন।")
                }
            }
        }.start()
    }

    /** Old binary Excel (.xls). Shows the first 500 rows and 50 columns of each sheet. */
    private fun parseXlsToHtml(file: File): String {
        require(file.length() <= 10L * 1024 * 1024) { "File is too large to preview" }
        val book = jxl.Workbook.getWorkbook(file)
        try {
            val out = StringBuilder("<meta name='viewport' content='width=device-width'>")
            out.append("<style>table{border-collapse:collapse}td{border:1px solid #999;padding:4px 8px;white-space:nowrap}</style>")
            for (sheet in book.sheets) {
                out.append("<h3>").append(android.text.TextUtils.htmlEncode(sheet.name)).append("</h3><table>")
                for (r in 0 until minOf(sheet.rows, 500)) {
                    out.append("<tr>")
                    for (c in 0 until minOf(sheet.columns, 50)) {
                        out.append("<td>").append(android.text.TextUtils.htmlEncode(sheet.getCell(c, r).contents)).append("</td>")
                    }
                    out.append("</tr>")
                }
                out.append("</table>")
                if (sheet.rows > 500 || sheet.columns > 50) out.append("<p>Preview shortened.</p>")
            }
            return wrapHtml(out.toString())
        } finally {
            book.close()
        }
    }

    private fun fontPreviewHtml(file: File): String {
        require(file.length() <= 8L * 1024 * 1024) { "Font is too large to preview" }
        val data = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
        return wrapHtml("<style>@font-face{font-family:p;src:url(data:font/ttf;base64,$data)}body{font-family:p;font-size:28px;word-wrap:break-word}</style>" +
            "<p>ABCDEFGHIJKLMNOPQRSTUVWXYZ</p><p>abcdefghijklmnopqrstuvwxyz</p><p>0123456789 !?&amp;@#</p>" +
            "<p>আমার সোনার বাংলা ০১২৩৪৫৬৭৮৯</p><p>The quick brown fox jumps over the lazy dog.</p>")
    }

    private var textZoom = 100

    private var toolsCanFind = false
    private var findQueryActive = false

    private fun showTools(canFind: Boolean) {
        val prefs = getSharedPreferences("viewer_ui", MODE_PRIVATE)
        textZoom = prefs.getInt("zoom", 100)
        toolsCanFind = canFind
        findQueryActive = false
        fun zoom(step: Int) {
            textZoom = (textZoom + step).coerceIn(70, 200)
            webView.settings.textZoom = textZoom
            textView.textSize = 14.5f * textZoom / 100
            prefs.edit().putInt("zoom", textZoom).apply()
        }
        zoom(0)
        // Text tools moved up into the top-bar ⋮ options menu (bottom bar removed)
        val opts = findViewById<View>(R.id.uvOptionsBtn)
        opts.visibility = View.VISIBLE
        opts.setOnClickListener { anchor -> showTextOptionsMenu(anchor, ::zoom) }
    }

    private fun showTextOptionsMenu(anchor: View, zoom: (Int) -> Unit) {
        val menu = android.widget.PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0, "A+  •  " + getString(R.string.text_larger))
        menu.menu.add(0, 2, 1, "A−  •  " + getString(R.string.text_smaller))
        if (toolsCanFind) menu.menu.add(0, 3, 2, getString(R.string.find_in_file))
        if (toolsCanFind && findQueryActive) menu.menu.add(0, 4, 3, getString(R.string.next_match))
        menu.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> zoom(10)
                2 -> zoom(-10)
                3 -> {
                    PremiumSheet.showInput(this, "Find in file", fileName, "Search text", "", "Find") { q ->
                        webView.findAllAsync(q)
                        findQueryActive = q.isNotEmpty()
                    }
                }
                4 -> webView.findNext(true)
            }
            true
        }
        menu.show()
    }

    private fun renderHtml(html: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            progress.visibility = View.GONE
            textScroll.visibility = View.GONE
            listView.visibility = View.GONE
            webView.visibility = View.VISIBLE
            webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            showTools(canFind = true)
        }
    }

    private fun renderRawWeb(raw: String, isSvg: Boolean) {
        val html = if (isSvg) {
            "<html><body style='margin:0;padding:16px;background:#0E1621;display:flex;justify-content:center;align-items:center;'>$raw</body></html>"
        } else raw
        renderHtml(html)
    }

    private fun showPlainText(msg: String) {
        webView.visibility = View.GONE
        listView.visibility = View.GONE
        textScroll.visibility = View.VISIBLE
        textView.text = msg
    }

    private fun openExternally() {
        try {
            val f = File(filePath)
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", f)
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, fileName))
        } catch (e: Exception) {
            PremiumToast.make(this, "No external app available: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // =========================================================================
    // HTML Shell & Escaping
    // =========================================================================

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun wrapHtml(body: String, extraCss: String = ""): String = """
        <!DOCTYPE html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
            body{background:#0E1621;color:#E8EEF5;font-family:-apple-system,Roboto,sans-serif;font-size:14.5px;line-height:1.6;margin:0;padding:16px;word-wrap:break-word;}
            h1,h2,h3{color:#FFFFFF;margin:14px 0 8px 0;}
            p{margin:0 0 10px 0;}
            .card{background:#182330;border-radius:12px;padding:14px;margin-bottom:12px;border:1px solid #243447;}
            .badge{display:inline-block;background:#2AABEE;color:#fff;font-size:11px;font-weight:700;padding:2px 8px;border-radius:99px;margin-bottom:8px;}
            table{border-collapse:collapse;width:100%;font-size:13px;margin:8px 0 16px 0;}
            th,td{border:1px solid #2A3B4E;padding:7px 9px;text-align:left;vertical-align:top;}
            th{background:#1E2D3D;color:#7CC4FA;font-weight:700;position:sticky;top:0;}
            tr:nth-child(even) td{background:#131E2A;}
            .scroll{overflow-x:auto;}
            pre{background:#131D28;border-radius:10px;padding:12px;overflow-x:auto;font-family:monospace;font-size:12.5px;line-height:1.5;color:#DCE7F3;margin:0;}
            .ln{color:#5A6F85;user-select:none;display:inline-block;width:36px;text-align:right;margin-right:10px;}
            .kw{color:#66B2FF;font-weight:600;}
            .str{color:#98D98E;}
            .cm{color:#6E8299;font-style:italic;}
            .num{color:#F5B971;}
            $extraCss
        </style></head><body>$body</body></html>
    """.trimIndent()

    // =========================================================================
    // Office Parsers (DOCX, ODT, XLSX, PPTX, EPUB, CSV/TSV)
    // =========================================================================

    private fun readZipEntryText(zip: ZipFile, entryPath: String): String? {
        val hdr = zip.getFileHeader(entryPath) ?: return null
        return zip.getInputStream(hdr).use { it.bufferedReader().readText() }
    }

    private fun parseDocxToHtml(file: File): String {
        val zip = ZipFile(file)
        val xml = readZipEntryText(zip, "word/document.xml")
            ?: return wrapHtml("<p>Empty or encrypted DOCX document.</p>")
        val sb = StringBuilder()
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var inParagraph = false
        var paraBuf = StringBuilder()
        var isHeading = false
        var inTable = false
        var inRow = false
        var inCell = false

        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name ?: ""
            when (ev) {
                XmlPullParser.START_TAG -> when {
                    tag == "tbl" || tag.endsWith(":tbl") -> { inTable = true; sb.append("<div class='scroll'><table>") }
                    tag == "tr" || tag.endsWith(":tr") -> if (inTable) { inRow = true; sb.append("<tr>") }
                    tag == "tc" || tag.endsWith(":tc") -> if (inRow) { inCell = true; sb.append("<td>") }
                    tag == "p" || tag.endsWith(":p") -> { inParagraph = true; paraBuf = StringBuilder(); isHeading = false }
                    tag == "pStyle" || tag.endsWith(":pStyle") -> {
                        val v = parser.getAttributeValue(null, "val")
                            ?: parser.getAttributeValue("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val") ?: ""
                        if (v.startsWith("Heading", true) || v.equals("Title", true)) isHeading = true
                    }
                    tag == "t" || tag.endsWith(":t") -> if (inParagraph) {
                        val txt = parser.nextText()
                        paraBuf.append(esc(txt))
                    }
                    tag == "br" || tag.endsWith(":br") -> if (inParagraph) paraBuf.append("<br>")
                    tag == "tab" || tag.endsWith(":tab") -> if (inParagraph) paraBuf.append("&nbsp;&nbsp;&nbsp;&nbsp;")
                }
                XmlPullParser.END_TAG -> when {
                    tag == "p" || tag.endsWith(":p") -> {
                        val content = paraBuf.toString().trim()
                        if (content.isNotEmpty()) {
                            if (inCell) sb.append(content).append("<br>")
                            else if (isHeading) sb.append("<h3>").append(content).append("</h3>")
                            else sb.append("<p>").append(content).append("</p>")
                        }
                        inParagraph = false
                    }
                    tag == "tc" || tag.endsWith(":tc") -> if (inCell) { sb.append("</td>"); inCell = false }
                    tag == "tr" || tag.endsWith(":tr") -> if (inRow) { sb.append("</tr>"); inRow = false }
                    tag == "tbl" || tag.endsWith(":tbl") -> if (inTable) { sb.append("</table></div>"); inTable = false }
                }
            }
            ev = parser.next()
        }
        return wrapHtml(sb.toString().ifBlank { "<p>(No readable text content found)</p>" })
    }

    private fun parseOdtToHtml(file: File): String {
        val zip = ZipFile(file)
        val xml = readZipEntryText(zip, "content.xml") ?: return wrapHtml("<p>Empty ODT file.</p>")
        val sb = StringBuilder()
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && (parser.name == "p" || parser.name == "h" || parser.name.endsWith(":p") || parser.name.endsWith(":h"))) {
                val isH = parser.name == "h" || parser.name.endsWith(":h")
                val txt = readSubtreeText(parser, parser.name)
                if (txt.isNotBlank()) {
                    sb.append(if (isH) "<h3>${esc(txt)}</h3>" else "<p>${esc(txt)}</p>")
                }
            }
            ev = parser.next()
        }
        return wrapHtml(sb.toString().ifBlank { "<p>(No text content)</p>" })
    }

    private fun readSubtreeText(parser: XmlPullParser, stopTag: String): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.TEXT -> sb.append(parser.text ?: "")
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> {
                    depth--
                    if (depth == 0 && parser.name == stopTag) break
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        return sb.toString()
    }

    private fun parseXlsxToHtml(file: File): String {
        val zip = ZipFile(file)
        // 1. Shared strings
        val shared = mutableListOf<String>()
        readZipEntryText(zip, "xl/sharedStrings.xml")?.let { ssXml ->
            val p = Xml.newPullParser()
            p.setInput(StringReader(ssXml))
            var ev = p.eventType
            var cur = StringBuilder()
            var inSi = false
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        if (p.name == "si") { inSi = true; cur = StringBuilder() }
                        else if (inSi && p.name == "t") cur.append(p.nextText())
                    }
                    XmlPullParser.END_TAG -> if (p.name == "si") {
                        shared.add(cur.toString()); inSi = false
                    }
                }
                ev = p.next()
            }
        }

        // 2. Find worksheets
        val sheetHeaders = zip.fileHeaders
            .filter { it.fileName.startsWith("xl/worksheets/sheet") && it.fileName.endsWith(".xml") }
            .sortedBy { it.fileName }

        val sb = StringBuilder()
        for ((idx, hdr) in sheetHeaders.take(10).withIndex()) {
            val xml = zip.getInputStream(hdr).use { it.bufferedReader().readText() }
            sb.append("<span class='badge'>Sheet ${idx + 1}</span>")
            sb.append("<div class='scroll'><table>")
            val p = Xml.newPullParser()
            p.setInput(StringReader(xml))
            var ev = p.eventType
            var rowIdx = 0
            var curType = ""
            var inRow = false
            while (ev != XmlPullParser.END_DOCUMENT && rowIdx < 300) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "row" -> { inRow = true; sb.append("<tr>") }
                        "c" -> curType = p.getAttributeValue(null, "t") ?: ""
                        "v", "t" -> if (inRow) {
                            val raw = p.nextText()
                            val value = if (curType == "s") {
                                raw.toIntOrNull()?.let { shared.getOrNull(it) } ?: raw
                            } else raw
                            val tag = if (rowIdx == 0) "th" else "td"
                            sb.append("<$tag>${esc(value)}</$tag>")
                        }
                    }
                    XmlPullParser.END_TAG -> if (p.name == "row" && inRow) {
                        sb.append("</tr>")
                        inRow = false
                        rowIdx++
                    }
                }
                ev = p.next()
            }
            sb.append("</table></div>")
        }
        return wrapHtml(sb.toString().ifBlank { "<p>No worksheet data found.</p>" })
    }

    private fun parsePptxToHtml(file: File): String {
        val zip = ZipFile(file)
        val slides = zip.fileHeaders
            .filter { it.fileName.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
            .sortedBy {
                Regex("\\d+").find(it.fileName)?.value?.toIntOrNull() ?: 0
            }
        val sb = StringBuilder()
        for ((idx, hdr) in slides.withIndex()) {
            val xml = zip.getInputStream(hdr).use { it.bufferedReader().readText() }
            val p = Xml.newPullParser()
            p.setInput(StringReader(xml))
            val lines = mutableListOf<String>()
            var cur = StringBuilder()
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        if (p.name == "p" || p.name.endsWith(":p")) cur = StringBuilder()
                        else if (p.name == "t" || p.name.endsWith(":t")) cur.append(p.nextText())
                    }
                    XmlPullParser.END_TAG -> {
                        if ((p.name == "p" || p.name.endsWith(":p")) && cur.toString().isNotBlank()) {
                            lines.add(cur.toString().trim())
                        }
                    }
                }
                ev = p.next()
            }
            sb.append("<div class='card'><span class='badge'>Slide ${idx + 1}</span>")
            if (lines.isEmpty()) {
                sb.append("<p style='color:#7E93A8'>(Visual / empty slide)</p>")
            } else {
                sb.append("<h3>${esc(lines.first())}</h3>")
                for (l in lines.drop(1)) sb.append("<p>• ${esc(l)}</p>")
            }
            sb.append("</div>")
        }
        return wrapHtml(sb.toString().ifBlank { "<p>No slides found.</p>" })
    }

    private fun parseEpubToHtml(file: File): String {
        val zip = ZipFile(file)
        val htmlEntries = zip.fileHeaders
            .filter {
                val n = it.fileName.lowercase(Locale.US)
                (n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm")) && !n.contains("nav")
            }
            .sortedBy { it.fileName }
        val sb = StringBuilder()
        var totalChars = 0
        for (hdr in htmlEntries.take(25)) {
            val raw = zip.getInputStream(hdr).use { it.bufferedReader().readText() }
            val bodyMatch = Regex("<body[^>]*>(.*?)</body>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(raw)
            val cleaned = (bodyMatch?.groupValues?.get(1) ?: raw)
                .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
                .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
            sb.append("<div class='card'>").append(cleaned).append("</div>")
            totalChars += cleaned.length
            if (totalChars > 400_000) break
        }
        return wrapHtml(sb.toString().ifBlank { "<p>No readable chapters found in EPUB.</p>" })
    }

    private fun parseCsvToHtml(file: File, sep: Char): String {
        val sb = StringBuilder("<div class='scroll'><table>")
        var lineNum = 0
        file.bufferedReader().useLines { seq ->
            for (line in seq.take(400)) {
                val cols = splitCsvLine(line, sep)
                sb.append("<tr>")
                val tag = if (lineNum == 0) "th" else "td"
                for (c in cols) sb.append("<$tag>${esc(c)}</$tag>")
                sb.append("</tr>")
                lineNum++
            }
        }
        sb.append("</table></div>")
        return wrapHtml(sb.toString())
    }

    private fun splitCsvLine(line: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == sep && !inQuotes -> { out.add(cur.toString().trim()); cur.clear() }
                else -> cur.append(ch)
            }
        }
        out.add(cur.toString().trim())
        return out
    }

    // =========================================================================
    // APK Inspector
    // =========================================================================

    @Suppress("DEPRECATION")
    private fun inspectApkToHtml(file: File): String {
        val pm = packageManager
        val flags = PackageManager.GET_PERMISSIONS
        val info = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return wrapHtml("<div class='card'><h3>Invalid or corrupted APK</h3></div>")
        info.applicationInfo?.sourceDir = file.absolutePath
        info.applicationInfo?.publicSourceDir = file.absolutePath
        val appName = info.applicationInfo?.loadLabel(pm)?.toString() ?: fileName
        val verCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val minSdk = if (Build.VERSION.SDK_INT >= 24) info.applicationInfo?.minSdkVersion ?: 0 else 0
        val targetSdk = info.applicationInfo?.targetSdkVersion ?: 0

        var iconHtml = ""
        try {
            val d = info.applicationInfo?.loadIcon(pm)
            if (d != null) {
                val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                val cv = Canvas(bmp)
                d.setBounds(0, 0, 96, 96)
                d.draw(cv)
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 90, baos)
                val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                iconHtml = "<img src='data:image/png;base64,$b64' style='width:64px;height:64px;border-radius:14px;margin-bottom:10px;'/>"
            }
        } catch (_: Exception) {}

        val perms = info.requestedPermissions?.toList() ?: emptyList()
        val permsHtml = if (perms.isEmpty()) "<p>None declared</p>"
        else perms.joinToString("") { "<p style='font-family:monospace;font-size:12px;margin:2px 0'>• ${esc(it)}</p>" }

        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            actionBtn.visibility = View.VISIBLE
            actionBtn.text = "Install"
            actionBtn.setOnClickListener { openExternally() }
        }

        return wrapHtml("""
            <div class='card'>
                $iconHtml
                <h2 style='margin-top:0'>${esc(appName)}</h2>
                <table>
                    <tr><th>Package</th><td>${esc(info.packageName)}</td></tr>
                    <tr><th>Version</th><td>${esc(info.versionName ?: "—")} ($verCode)</td></tr>
                    <tr><th>File Size</th><td>${Media.formatBytes(file.length())}</td></tr>
                    <tr><th>Min / Target SDK</th><td>API $minSdk / API $targetSdk</td></tr>
                    <tr><th>Permissions</th><td>${perms.size}</td></tr>
                </table>
            </div>
            <div class='card'>
                <h3>Requested Permissions (${perms.size})</h3>
                $permsHtml
            </div>
        """.trimIndent())
    }

    // =========================================================================
    // Multi-Format Archive Viewer (RAR / 7Z / TAR / GZ / BZ2 / XZ)
    // =========================================================================

    private var archivePassword: String? = null

    private fun sevenZ(file: File): SevenZFile {
        val builder = SevenZFile.builder().setFile(file)
        archivePassword?.let { builder.setPassword(it.toCharArray()) }
        return builder.get()
    }

    private fun needsPassword(e: Exception, ext: String): Boolean {
        if (ext != "rar" && ext != "7z") return false
        // A wrong 7z password often surfaces as a data error, so ask again.
        return archivePassword != null ||
            Regex("password|crypt", RegexOption.IGNORE_CASE).containsMatchIn("${e.javaClass.name} ${e.message}")
    }

    private fun askPassword(retry: () -> Unit) {
        val hint = if (archivePassword == null) "Password required" else "Wrong password or damaged file"
        archivePassword = null
        PremiumSheet.showInput(this, hint, fileName, "Password", "", "Open") { pw ->
            if (pw.isNotEmpty()) {
                archivePassword = pw
                progress.visibility = View.VISIBLE
                retry()
            }
        }
    }

    private fun openArchive(file: File, ext: String, isTarGz: Boolean) {
        try {
            loadArchiveEntries(file, ext, isTarGz)
        } catch (e: Exception) {
            if (!needsPassword(e, ext)) throw e
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.visibility = View.GONE
                askPassword { Thread {
                    try { openArchive(file, ext, isTarGz) } catch (x: Exception) {
                        runOnUiThread {
                            progress.visibility = View.GONE
                            PremiumToast.make(this, "Cannot open: ${x.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start() }
            }
        }
    }

    /** Writes one archive entry to [out]. Returns false if it is not found. */
    private fun copyEntry(file: File, ext: String, isTarGz: Boolean, path: String, out: OutputStream): Boolean {
        fun matches(name: String) = name.replace('\\', '/').removePrefix("./").trim('/') == path
        if (ext == "rar") {
            Archive(file, archivePassword).use { arc ->
                val fh = arc.fileHeaders.firstOrNull { !it.isDirectory && matches(it.fileName) } ?: return false
                if (fh.isEncrypted && archivePassword == null) throw SecurityException("Password required")
                arc.extractFile(fh, out)
                return true
            }
        }
        if (ext == "7z") {
            sevenZ(file).use { sz ->
                var e = sz.nextEntry
                while (e != null) {
                    if (!e.isDirectory && matches(e.name)) {
                        val buf = ByteArray(8192)
                        var n: Int
                        while (sz.read(buf).also { n = it } > 0) out.write(buf, 0, n)
                        return true
                    }
                    e = sz.nextEntry
                }
                return false
            }
        }
        val base = BufferedInputStream(FileInputStream(file))
        TarArchiveInputStream(if (ext == "tar") base else GzipCompressorInputStream(base)).use { tar ->
            var e = tar.nextEntry
            while (e != null) {
                if (!e.isDirectory && matches(e.name)) {
                    tar.copyTo(out)
                    return true
                }
                e = tar.nextEntry
            }
        }
        return false
    }

    private fun previewEntry(file: File, ext: String, isTarGz: Boolean, path: String) {
        progress.visibility = View.VISIBLE
        Thread {
            try {
                // Only the file name is used, so an entry cannot escape the cache folder.
                val name = path.substringAfterLast('/')
                val dir = File(cacheDir, "zip_preview/${System.currentTimeMillis()}").apply { mkdirs() }
                val target = File(dir, name)
                require(target.canonicalPath.startsWith(dir.canonicalPath + File.separator)) { "Unsafe file name" }
                val found = FileOutputStream(target).use { copyEntry(file, ext, isTarGz, path, it) }
                require(found) { "File not found in archive" }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    openPreview(target)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    if (needsPassword(e, ext)) askPassword { previewEntry(file, ext, isTarGz, path) }
                    else PremiumToast.make(this, "Cannot preview: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun openPreview(target: File) {
        val ext = target.extension.lowercase(Locale.US)
        val inApp = setOf("txt", "md", "json", "xml", "kt", "java", "py", "js", "csv", "log", "html", "css",
            "yml", "yaml", "ini", "sh", "gradle", "docx", "xlsx", "pptx", "odt", "epub", "xls", "ttf", "otf")
        if (ext in inApp) {
            open(this, target.absolutePath, target.name)
            return
        }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", target)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(view, target.name))
        } catch (_: Exception) {
            PremiumToast.make(this, R.string.no_app_open, Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadArchiveEntries(file: File, ext: String, isTarGz: Boolean) {
        val entries = mutableListOf<String>()
        when {
            ext == "rar" -> {
                Archive(file, archivePassword).use { arc ->
                    for (fh in arc.fileHeaders) {
                        val tag = if (fh.isDirectory) "📁" else "📄"
                        entries.add("$tag  ${fh.fileName}  (${Media.formatBytes(fh.fullUnpackSize)})")
                    }
                }
            }
            ext == "7z" -> {
                sevenZ(file).use { sz ->
                    var e = sz.nextEntry
                    while (e != null) {
                        val tag = if (e.isDirectory) "📁" else "📄"
                        entries.add("$tag  ${e.name}  (${Media.formatBytes(e.size)})")
                        e = sz.nextEntry
                    }
                }
            }
            isTarGz || ext == "tgz" || ext == "tar" -> {
                val base = BufferedInputStream(FileInputStream(file))
                val inp = if (ext == "tar") base else GzipCompressorInputStream(base)
                TarArchiveInputStream(inp).use { tis ->
                    var e = tis.nextEntry
                    while (e != null) {
                        val tag = if (e.isDirectory) "📁" else "📄"
                        entries.add("$tag  ${e.name}  (${Media.formatBytes(e.size)})")
                        e = tis.nextEntry
                    }
                }
            }
            ext == "gz" || ext == "bz2" || ext == "xz" -> {
                entries.add("📦  Compressed stream: ${fileName.substringBeforeLast('.')}")
                entries.add("ℹ️  Compressed size: ${Media.formatBytes(file.length())}")
                entries.add("👉  Tap 'Extract' above to decompress to Downloads/TeleCloud")
            }
        }

        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            progress.visibility = View.GONE
            subtitleView.text = "${ext.uppercase(Locale.US)}  •  ${entries.size} item(s)  •  ${Media.formatBytes(file.length())}"
            listView.visibility = View.VISIBLE
            listView.layoutManager = LinearLayoutManager(this)

            val browsable = ext != "gz" && ext != "bz2" && ext != "xz"
            val all = entries.toList()
            var folder = ""
            val summary = subtitleView.text
            fun showFolder() {
                if (!browsable) return
                val folders = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
                val files = mutableListOf<String>()
                for (raw in all) {
                    val tag = raw.substringBefore("  ")
                    val rest = raw.substringAfter("  ")
                    val path = rest.substringBeforeLast("  (").replace('\\', '/').removePrefix("./").trim('/')
                    if (!path.startsWith(folder)) continue
                    val child = path.removePrefix(folder)
                    if (child.isEmpty() || child == ".") continue
                    if (child.contains('/')) folders.add(child.substringBefore('/'))
                    else if (tag == "📁") folders.add(child)
                    else files.add("$tag  $child  (" + rest.substringAfterLast("  ("))
                }
                entries.clear()
                folders.forEach { entries.add("📁  $it") }
                entries.addAll(files.sortedBy { it.lowercase(Locale.US) })
                subtitleView.text = if (folder.isEmpty()) summary else "/$folder"
                listView.adapter?.notifyDataSetChanged()
            }
            val back = object : androidx.activity.OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    folder = folder.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                    isEnabled = folder.isNotEmpty()
                    showFolder()
                }
            }
            onBackPressedDispatcher.addCallback(this, back)

            class EntryVH(v: View) : RecyclerView.ViewHolder(v) {
                val icon: ImageView = v.findViewById(R.id.zipEntryIcon)
                val name: TextView = v.findViewById(R.id.zipEntryName)
                val meta: TextView = v.findViewById(R.id.zipEntryMeta)
                val chev: View = v.findViewById(R.id.zipEntryChevron)
            }
            listView.adapter = object : RecyclerView.Adapter<EntryVH>() {
                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): EntryVH {
                    val v = android.view.LayoutInflater.from(parent.context).inflate(R.layout.item_zip_entry, parent, false)
                    return EntryVH(v)
                }
                override fun getItemCount(): Int = entries.size
                override fun onBindViewHolder(h: EntryVH, pos: Int) {
                    val raw = entries[pos]
                    val isFolder = raw.startsWith("📁")
                    val cleaned = raw.replaceFirst(Regex("^[📁📄📦ℹ️👉]\\s+"), "")
                    val parts = cleaned.split("  (")
                    h.name.text = parts[0]
                    h.meta.text = if (parts.size > 1) parts[1].removeSuffix(")") else if (isFolder) "Folder" else "Archive entry"
                    h.icon.setImageResource(if (isFolder) R.drawable.ic_folder else R.drawable.ic_attachment)
                    h.chev.visibility = if (isFolder && browsable) View.VISIBLE else View.GONE
                    h.itemView.setOnClickListener(if (browsable) View.OnClickListener {
                        if (isFolder) {
                            folder += parts[0] + "/"
                            back.isEnabled = true
                            showFolder()
                        } else {
                            previewEntry(file, ext, isTarGz, folder + parts[0])
                        }
                    } else null)
                }
            }
            showFolder()
            actionBtn.visibility = View.VISIBLE
            actionBtn.text = "Extract"
            actionBtn.setOnClickListener { extractArchiveToDownloads(file, ext, isTarGz) }
        }
    }

    private fun extractArchiveToDownloads(file: File, ext: String, isTarGz: Boolean) {
        progress.visibility = View.VISIBLE
        PremiumToast.make(this, "Extracting…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val parent = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TeleCloud"
                )
                val base = fileName.substringBeforeLast('.').ifBlank { "archive" }
                var outRoot = File(parent, base)
                var copy = 2
                while (outRoot.exists()) outRoot = File(parent, "$base ($copy)").also { copy++ }
                outRoot.mkdirs()
                val canonicalRoot = outRoot.canonicalPath
                var count = 0

                fun safeTarget(name: String): File {
                    val target = File(outRoot, name.replace('\\', '/'))
                    if (!target.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                        throw SecurityException("Blocked unsafe path: $name")
                    }
                    return target
                }

                when {
                    ext == "rar" -> Archive(file, archivePassword).use { arc ->
                        for (fh in arc.fileHeaders) {
                            if (fh.isDirectory) continue
                            if (fh.isEncrypted && archivePassword == null) throw SecurityException("Password required")
                            val out = safeTarget(fh.fileName)
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { arc.extractFile(fh, it) }
                            count++
                        }
                    }
                    ext == "7z" -> sevenZ(file).use { sz ->
                        var e = sz.nextEntry
                        val buf = ByteArray(8192)
                        while (e != null) {
                            if (!e.isDirectory) {
                                val out = safeTarget(e.name)
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { fos ->
                                    var n: Int
                                    while (sz.read(buf).also { n = it } > 0) fos.write(buf, 0, n)
                                }
                                count++
                            }
                            e = sz.nextEntry
                        }
                    }
                    isTarGz || ext == "tgz" || ext == "tar" -> {
                        val base = BufferedInputStream(FileInputStream(file))
                        val inp = if (ext == "tar") base else GzipCompressorInputStream(base)
                        TarArchiveInputStream(inp).use { tis ->
                            var e = tis.nextEntry
                            while (e != null) {
                                if (!e.isDirectory) {
                                    val out = safeTarget(e.name)
                                    out.parentFile?.mkdirs()
                                    FileOutputStream(out).use { tis.copyTo(it) }
                                    count++
                                }
                                e = tis.nextEntry
                            }
                        }
                    }
                    ext == "gz" || ext == "bz2" || ext == "xz" -> {
                        val base = BufferedInputStream(FileInputStream(file))
                        val inp: InputStream = when (ext) {
                            "gz" -> GzipCompressorInputStream(base)
                            "bz2" -> BZip2CompressorInputStream(base)
                            else -> XZCompressorInputStream(base)
                        }
                        val out = safeTarget(fileName.substringBeforeLast('.').ifBlank { "extracted.bin" })
                        inp.use { src -> FileOutputStream(out).use { src.copyTo(it) } }
                        count = 1
                    }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    PremiumToast.make(this, "Extracted $count file(s) to Downloads/TeleCloud", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progress.visibility = View.GONE
                    if (needsPassword(e, ext)) askPassword { extractArchiveToDownloads(file, ext, isTarGz) }
                    else PremiumToast.make(this, "Extract failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // =========================================================================
    // Code & Hex Viewers
    // =========================================================================

    private fun readTextCapped(file: File, maxBytes: Int): String {
        val buf = ByteArray(minOf(file.length(), maxBytes.toLong()).toInt())
        FileInputStream(file).use { it.read(buf) }
        val text = String(buf, Charsets.UTF_8)
        return if (file.length() > maxBytes) "$text\n\n… (truncated at ${Media.formatBytes(maxBytes.toLong())})" else text
    }

    private fun looksLikeText(file: File): Boolean {
        val sample = ByteArray(minOf(file.length(), 2048L).toInt())
        if (sample.isEmpty()) return true
        FileInputStream(file).use { it.read(sample) }
        var nonText = 0
        for (b in sample) {
            val u = b.toInt() and 0xFF
            if (u == 0 || (u < 9) || (u in 14..31)) nonText++
        }
        return nonText * 10 < sample.size
    }

    private fun prettyPrintJson(raw: String): String = try {
        val t = raw.trim()
        when {
            t.startsWith("{") -> JSONObject(t).toString(2)
            t.startsWith("[") -> JSONArray(t).toString(2)
            else -> raw
        }
    } catch (_: Exception) { raw }

    private fun renderCodeHtml(raw: String, ext: String): String {
        val lines = raw.lines()
        val sb = StringBuilder("<pre>")
        for ((i, line) in lines.take(2500).withIndex()) {
            val escaped = esc(line)
            val colored = if (ext in setOf("txt", "log")) escaped else highlightLine(escaped)
            sb.append("<span class='ln'>${i + 1}</span>").append(colored).append("\n")
        }
        sb.append("</pre>")
        return wrapHtml(sb.toString())
    }

    private fun highlightLine(escaped: String): String {
        val trimmed = escaped.trimStart()
        if (trimmed.startsWith("//") || trimmed.startsWith("#") || trimmed.startsWith("--")) {
            return "<span class='cm'>$escaped</span>"
        }
        var out = escaped
        out = out.replace(Regex("(&quot;.*?&quot;)"), "<span class='str'>$1</span>")
        out = out.replace(
            Regex("\\b(fun|val|var|class|object|interface|return|if|else|when|for|while|import|package|public|private|protected|def|async|await|const|let|function|SELECT|FROM|WHERE|true|false|null)\\b"),
            "<span class='kw'>$1</span>"
        )
        return out
    }

    private fun renderHexInspectorHtml(file: File): String {
        val max = minOf(file.length(), 4096L).toInt()
        val data = ByteArray(max)
        FileInputStream(file).use { it.read(data) }
        val sb = StringBuilder()
        sb.append("<div class='card'><span class='badge'>Binary Hex Inspector</span>")
        sb.append("<p>Showing first $max bytes of ${Media.formatBytes(file.length())}. Tap top-right to open externally.</p></div><pre>")
        var off = 0
        while (off < data.size) {
            sb.append(String.format(Locale.US, "<span class='ln'>%04X</span>", off))
            val ascii = StringBuilder()
            for (j in 0 until 16) {
                if (off + j < data.size) {
                    val b = data[off + j].toInt() and 0xFF
                    sb.append(String.format(Locale.US, "%02X ", b))
                    ascii.append(if (b in 32..126) esc(b.toChar().toString()) else ".")
                } else {
                    sb.append("   ")
                }
            }
            sb.append("  <span class='str'>").append(ascii).append("</span>\n")
            off += 16
        }
        sb.append("</pre>")
        return wrapHtml(sb.toString())
    }
}
