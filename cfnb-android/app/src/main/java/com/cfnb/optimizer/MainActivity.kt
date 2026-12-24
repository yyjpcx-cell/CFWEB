package com.cfnb.optimizer

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.max

private data class IpNode(val host: String, val port: Int, val country: String) {
    val key: String get() = host + ":" + port + "#" + country
}
private data class TestResult(
    val node: IpNode,
    val tcpMs: Long,
    val httpMs: Long,
    val jitterMs: Long,
    val speedMbps: Double
)

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var scanJob: Job? = null
    private lateinit var sourceInput: EditText
    private lateinit var countryInput: EditText
    private lateinit var limitInput: EditText
    private lateinit var concurrencyInput: EditText
    private lateinit var output: TextView
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private var lastExport = ""
    private val APAC_COUNTRIES = setOf("AU", "BD", "BN", "KH", "CN", "HK", "IN", "ID", "JP", "KR", "LA", "MO", "MY", "MN", "NP", "NZ", "PK", "PH", "SG", "LK", "TW", "TH", "VN")
    private val defaultSources = listOf(
        "https://zip.cm.edu.kg/all.txt",
        "https://countrymerge.pages.dev/all.txt"
    ).joinToString("\n")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        show("准备就绪。可测速内置数据源，也可以粘贴 IP:端口#国家代码。")
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 12)
            setBackgroundColor(0xFFF5F7FA.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Cloudflare IP 优选器"
            textSize = 22f
            setTextColor(0xFF152238.toInt())
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = "全球节点采集 · TCP / HTTP 延迟 · 抖动 · 下载速度"
            textSize = 12f
            setTextColor(0xFF637083.toInt())
            setPadding(0, 5, 0, 12)
        })
        sourceInput = EditText(this).apply {
            setText(defaultSources)
            hint = "输入数据源 URL 或 IP:端口#国家代码，每行一条"
            textSize = 13f
            minLines = 4
            maxLines = 7
            gravity = Gravity.TOP
            setPadding(12, 10, 12, 10)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        root.addView(sourceInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        countryInput = EditText(this).apply {
            hint = "亚太国家筛选：留空=全部亚太，例如 HK,JP,TW,SG,KR"
            setSingleLine(true)
            textSize = 13f
            setText(getSharedPreferences("cfnb", MODE_PRIVATE).getString("countries", "") ?: "")
        }
        root.addView(countryInput)
        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        limitInput = EditText(this).apply {
            hint = "候选数 1-500"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(getSharedPreferences("cfnb", MODE_PRIVATE).getInt("limit", 250).toString())
        }
        concurrencyInput = EditText(this).apply {
            hint = "并发 1-48"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(getSharedPreferences("cfnb", MODE_PRIVATE).getInt("concurrency", 16).toString())
        }
        settingsRow.addView(limitInput, LinearLayout.LayoutParams(0, -2, 1f))
        settingsRow.addView(concurrencyInput, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(settingsRow)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startButton = Button(this).apply {
            text = "开始优选"
            setOnClickListener { startScan() }
        }
        stopButton = Button(this).apply {
            text = "停止"
            isEnabled = false
            setOnClickListener { scanJob?.cancel(); show("已请求停止测速。") }
        }
        val historyButton = Button(this).apply {
            text = "历史"
            setOnClickListener {
                show(getSharedPreferences("cfnb", MODE_PRIVATE)
                    .getString("history", "暂无历史记录") ?: "暂无历史记录")
            }
        }
        val exportButton = Button(this).apply {
            text = "导出 TXT"
            setOnClickListener { exportResults() }
        }
        buttons.addView(startButton, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(stopButton, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(historyButton, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(exportButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(buttons)
        val scroll = ScrollView(this)
        output = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFF1F2937.toInt())
            setPadding(12, 12, 12, 24)
            setBackgroundColor(0xFFFFFFFF.toInt())
            typeface = Typeface.MONOSPACE
        }
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = 8 })
        setContentView(root)
    }

    private fun show(text: String) { output.text = text }

    private fun startScan() {
        if (scanJob?.isActive == true) return
        startButton.isEnabled = false
        stopButton.isEnabled = true
        show("正在获取节点并开始测速，请稍候……")
        val input = sourceInput.text.toString()
        val countries = countryInput.text.toString().uppercase(Locale.ROOT)
            .split(Regex("[,，\\s]+")).filter { it.isNotBlank() }.toSet()
        val limit = limitInput.text.toString().toIntOrNull()?.coerceIn(1, 500) ?: 250
        val concurrency = concurrencyInput.text.toString().toIntOrNull()?.coerceIn(1, 48) ?: 16
        getSharedPreferences("cfnb", MODE_PRIVATE).edit()
            .putString("countries", countryInput.text.toString())
            .putInt("limit", limit).putInt("concurrency", concurrency).apply()
        scanJob = scope.launch {
            try {
                val nodes = withContext(Dispatchers.IO) { loadNodes(input) }
                    .distinctBy { it.host + ":" + it.port }
                    .let { list -> if (countries.isEmpty()) list.filter { it.country in APAC_COUNTRIES } else list.filter { it.country in countries && it.country in APAC_COUNTRIES } }
                    .take(limit)
                if (nodes.isEmpty()) {
                    show("没有找到带有效亚太地区代码的节点。请检查数据源是否含 #HK/#JP 等国家代码。")
                    return@launch
                }
                show("亚太地区候选 " + nodes.size + " 个；先测延迟，再对前 30 名进行 16 MiB 下载测速……")
                val tested = withContext(Dispatchers.IO) { testNodes(nodes, concurrency) }
                val results = tested.filter { it.tcpMs < 80 && it.httpMs in 1..79 && it.speedMbps >= 800.0 }
                    .sortedBy { score(it) }.take(20)
                lastExport = results.joinToString("\n") { String.format(Locale.US, "%s | TCP %d ms | HTTP %d ms | %.2f MB/s", it.node.key, it.tcpMs, it.httpMs, it.speedMbps / 8.0) }
                val report = buildString {
                    appendLine("亚太地区优选完成：符合条件 " + results.size + " 个（最多 20 个）")
                    appendLine("硬性条件：TCP/HTTP 延迟均低于 80 ms；下载速度不低于 100 MB/s（800 Mbps）")
                    appendLine("下载测速：每个候选节点最多下载 16 MiB；仅对延迟排序前 30 名测速")
                    appendLine("提示：实际结果取决于当前手机网络；未达标节点不会导出。")
                    appendLine()
                    results.forEachIndexed { index, r ->
                        appendLine(String.format(
                            Locale.US,
                            "%2d. %-42s TCP %3d ms | HTTP %3d ms | 抖动 %3d ms | %.2f MB/s",
                            index + 1, r.node.key, r.tcpMs, r.httpMs, r.jitterMs, r.speedMbps / 8.0
                        ))
                    }
                }
                getSharedPreferences("cfnb", MODE_PRIVATE).edit()
                    .putString("history", report.take(12000)).apply()
                show(report)
            } catch (e: CancellationException) {
                show("测速已停止。")
                throw e
            } catch (e: Exception) {
                show("测速失败：" + (e.message ?: e.javaClass.simpleName))
            } finally {
                startButton.isEnabled = true
                stopButton.isEnabled = false
            }
        }
    }

    private fun score(r: TestResult): Double {
        val http = if (r.httpMs > 0) r.httpMs.toDouble() else 3000.0
        return r.tcpMs * 0.45 + http * 0.35 + r.jitterMs * 0.15 -
            r.speedMbps.coerceAtMost(100.0) * 0.05
    }

    private fun loadNodes(input: String): List<IpNode> {
        val all = mutableListOf<IpNode>()
        val lines = input.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val urls = lines.filter { it.startsWith("https://") || it.startsWith("http://") }
        val pasted = lines.filterNot { it.startsWith("https://") || it.startsWith("http://") }
        pasted.forEach { all += parseText(it) }
        urls.forEach { address ->
            try {
                val conn = URL(address).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 7000
                conn.setRequestProperty("User-Agent", "CFNB-Android/1.0")
                conn.inputStream.bufferedReader().use { all += parseDocument(it.readText()) }
                conn.disconnect()
            } catch (_: Exception) { }
        }
        return all.distinctBy { it.host + ":" + it.port }
    }

    private fun parseDocument(raw: String): List<IpNode> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                val result = mutableListOf<IpNode>()
                fun walk(value: Any?) {
                    when (value) {
                        is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
                        is JSONObject -> {
                            val ip = value.optString("ip", value.optString("host", ""))
                            val port = value.optInt("port", 0)
                            val country = value.optString("country", value.optString("cc", ""))
                            if (ip.isNotBlank() && port in 1..65535) {
                                result += IpNode(ip, port, normalizeCountry(country))
                            }
                            listOf("nodes", "data", "result", "list").forEach { key ->
                                if (value.has(key)) walk(value.opt(key))
                            }
                        }
                        is String -> result += parseText(value)
                    }
                }
                val json: Any = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
                walk(json)
                if (result.isNotEmpty()) return result
            } catch (_: Exception) { }
        }
        return trimmed.lines().flatMap { parseText(it) }
    }

    private fun parseText(line: String): List<IpNode> {
        val value = line.substringBefore(" //").trim()
        val v4 = Regex("""^((?:\d{1,3}\.){3}\d{1,3}):(\d{1,5})(?:#(.*))?$""").matchEntire(value)
        val v6 = Regex("""^\[([0-9a-fA-F:]+)]:(\d{1,5})(?:#(.*))?$""").matchEntire(value)
        val match = v4 ?: v6 ?: return emptyList()
        val host = match.groupValues[1]
        val port = match.groupValues[2].toIntOrNull() ?: return emptyList()
        if (port !in 1..65535) return emptyList()
        if (v4 != null && host.split(".").any { (it.toIntOrNull() ?: -1) !in 0..255 }) return emptyList()
        return listOf(IpNode(host, port, normalizeCountry(match.groupValues.getOrElse(3) { "" })))
    }

    private fun normalizeCountry(label: String): String {
        val cleaned = label.trim().uppercase(Locale.ROOT)
        if (cleaned.matches(Regex("[A-Z]{2}"))) return cleaned
        return when {
            cleaned.contains("HONG KONG") || cleaned.contains("香港") -> "HK"
            cleaned.contains("JAPAN") || cleaned.contains("日本") -> "JP"
            cleaned.contains("UNITED STATES") || cleaned.contains("美国") -> "US"
            cleaned.contains("SINGAPORE") || cleaned.contains("新加坡") -> "SG"
            cleaned.contains("TAIWAN") || cleaned.contains("台湾") -> "TW"
            cleaned.contains("SOUTH KOREA") || cleaned.contains("韩国") -> "KR"
            cleaned.contains("AUSTRALIA") || cleaned.contains("澳大利亚") -> "AU"
            cleaned.contains("NEW ZEALAND") || cleaned.contains("新西兰") -> "NZ"
            cleaned.contains("MALAYSIA") || cleaned.contains("马来西亚") -> "MY"
            cleaned.contains("THAILAND") || cleaned.contains("泰国") -> "TH"
            cleaned.contains("INDONESIA") || cleaned.contains("印度尼西亚") -> "ID"
            cleaned.contains("PHILIPPINES") || cleaned.contains("菲律宾") -> "PH"
            cleaned.contains("VIETNAM") || cleaned.contains("越南") -> "VN"
            cleaned.contains("INDIA") || cleaned.contains("印度") -> "IN"
            cleaned.contains("CHINA") || cleaned.contains("中国") -> "CN"
            else -> "UN"
        }
    }

    private suspend fun testNodes(nodes: List<IpNode>, concurrency: Int): List<TestResult> = coroutineScope {
        val gate = Semaphore(concurrency.coerceIn(1, 48))
        val latencyResults = nodes.map { node ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val samples = mutableListOf<Long>()
                    repeat(2) {
                        val elapsed = tcpProbe(node)
                        if (elapsed >= 0) samples += elapsed
                    }
                    if (samples.isEmpty()) return@withPermit null
                    val tcp = samples.average().toLong()
                    val jitter = if (samples.size > 1) max(0L, samples.maxOrNull()!! - samples.minOrNull()!!) else 0L
                    val http = httpProbe(node)
                    if (http < 0) null else TestResult(node, tcp, http, jitter, 0.0)
                }
            }
        }.awaitAll().filterNotNull().sortedWith(compareBy<TestResult> { it.tcpMs }.thenBy { it.httpMs })
        val speedCandidates = latencyResults.take(30)
        speedCandidates.map { result ->
            async(Dispatchers.IO) { gate.withPermit { result.copy(speedMbps = bandwidthProbe(result.node)) } }
        }.awaitAll()
    }

    private fun tcpProbe(node: IpNode): Long {
        return try {
            val start = System.nanoTime()
            Socket().use { it.connect(InetSocketAddress(node.host, node.port), 2500) }
            (System.nanoTime() - start) / 1_000_000
        } catch (_: Exception) { -1L }
    }

    private fun openProbeSocket(node: IpNode, host: String): Socket {
        val raw = Socket()
        raw.connect(InetSocketAddress(node.host, node.port), 3000)
        raw.soTimeout = 3500
        val tls = node.port !in setOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
        if (!tls) return raw
        return try {
            (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(raw, host, node.port, true).also {
                    (it as SSLSocket).startHandshake()
                }
        } catch (e: Exception) {
            raw.close()
            throw e
        }
    }

    private fun httpProbe(node: IpNode): Long {
        return try {
            val start = System.nanoTime()
            openProbeSocket(node, "cloudflare-ech.com").use { socket ->
                val writer = BufferedOutputStream(socket.getOutputStream())
                writer.write(("GET /cdn-cgi/trace HTTP/1.1\r\nHost: cloudflare-ech.com\r\n" +
                    "User-Agent: CFNB-Android/1.0\r\nConnection: close\r\n\r\n").toByteArray())
                writer.flush()
                val input = BufferedInputStream(socket.getInputStream())
                val status = input.readLineAscii()
                if (status.split(" ").getOrNull(1) != "200") return -1L
                var line = input.readLineAscii()
                while (line.isNotEmpty()) line = input.readLineAscii()
                val body = ByteArray(8192)
                val count = input.read(body)
                if (count <= 0 || !String(body, 0, count, Charsets.US_ASCII).contains("colo=")) return -1L
            }
            (System.nanoTime() - start) / 1_000_000
        } catch (_: Exception) { -1L }
    }

    private fun bandwidthProbe(node: IpNode): Double {
        return try {
            val start = System.nanoTime()
            var received = 0L
            openProbeSocket(node, "speed.cloudflare.com").use { socket ->
                val writer = BufferedOutputStream(socket.getOutputStream())
                writer.write(("GET /__down?bytes=16777216 HTTP/1.1\r\nHost: speed.cloudflare.com\r\n" +
                    "User-Agent: CFNB-Android/1.0\r\nAccept: */*\r\nConnection: close\r\n\r\n").toByteArray())
                writer.flush()
                val input = BufferedInputStream(socket.getInputStream())
                val status = input.readLineAscii()
                if (status.split(" ").getOrNull(1) != "200") return 0.0
                var line = input.readLineAscii()
                while (line.isNotEmpty()) line = input.readLineAscii()
                val buffer = ByteArray(8192)
                val deadline = System.nanoTime() + 15_000_000_000L
                while (received < 16777216 && System.nanoTime() < deadline) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), 16777216 - received).toInt())
                    if (count <= 0) break
                    received += count
                }
            }
            val seconds = (System.nanoTime() - start) / 1_000_000_000.0
            if (received == 0L || seconds <= 0) 0.0 else received * 8.0 / seconds / 1_000_000.0
        } catch (_: Exception) { 0.0 }
    }

    private fun InputStream.readLineAscii(): String {
        val bytes = ArrayList<Byte>()
        while (bytes.size < 8192) {
            val b = read()
            if (b < 0 || b == 10) break
            if (b != 13) bytes.add(b.toByte())
        }
        return bytes.toByteArray().toString(Charsets.US_ASCII)
    }

    private fun exportResults() {
        if (lastExport.isBlank()) {
            show("请先完成一次测速，再导出结果。")
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "cfnb-optimized-ips.txt")
        }
        startActivityForResult(intent, 29)
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 29 && resultCode == RESULT_OK && data?.data != null) {
            try {
                contentResolver.openOutputStream(data.data!!)?.bufferedWriter()?.use {
                    it.write(lastExport)
                }
                show("TXT 导出成功。")
            } catch (e: Exception) {
                show("导出失败：" + (e.message ?: "未知错误"))
            }
        }
    }

    override fun onDestroy() {
        scanJob?.cancel()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }
}
