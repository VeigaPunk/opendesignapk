package com.opdcode.engine.agent

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.assets.Catalogue
import com.opdcode.engine.files.ProjectFiles
import com.opdcode.engine.protocol.ImageData
import com.opdcode.engine.provider.ModelInfo
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.rules.TemporaryFolder

val bundledCatalogue = Catalogue { path -> File("src/main/assets/od/$path").takeIf { it.isFile }?.readText() }

/** The real loop, tools, files and protocol against a scripted provider. Only the WebView is replaced. */
class AgentHarness(temp: TemporaryFolder, private val preset: String = "custom-openai") : AutoCloseable, LoopHost {
    val provider = ProviderServer()
    val files = ProjectFiles(File(temp.root, "files"))
    val checked = mutableListOf<String>()
    var report: () -> PreviewReport = { PreviewReport(title = "T", visibleTextLength = 100, elementCount = 20) }
    var answer = "Blue"
    var run: (String, String, String) -> RunReport = { _, _, _ -> RunReport(true, "", "finished without errors") }
    private val checker = PreviewChecker { path, _ -> report().also { checked += path } }
    private val runner = ToolRunner(files, bundledCatalogue.referenceFiles("default", "web-prototype"), checker, { _, _ -> answer }, { path, input, arguments -> run(path, input, arguments) })
    val limits = AgentLoop.Limits(steps = 12, firstDelayMillis = 1)
    val loop = AgentLoop(provider.client, files, runner, checker, limits)

    override var log = ChatLog()
    val lives = mutableListOf<LiveAnswer>()
    var saves = 0

    override suspend fun update(log: ChatLog) {
        this.log = log
        saves++
    }
    override fun live(answer: LiveAnswer?) {
        answer?.let { lives += it }
    }
    override fun loadImage(ref: ImageRef): ImageData? = null
    override fun now(): Long = 0

    val answers get() = log.turns.filterIsInstance<Turn.Assistant>()
    val calls get() = answers.flatMap { it.calls }

    fun setup(model: ModelInfo = ModelInfo("m"), useTools: Boolean = true) =
        LoopSetup(provider.target(preset), model, "SYSTEM", "SYSTEM-FENCED", useTools)

    fun say(text: String) {
        log = log.copy(turns = log.turns + Turn.User(log.nextId, 0, text))
    }

    fun run(setup: LoopSetup = setup()): LoopEnd = runBlocking { loop.run(setup, this@AgentHarness) }

    fun replyText(text: String, finish: String = "stop") =
        provider.stream("""{"choices":[{"delta":{"content":${JsonPrimitive(text)}},"finish_reason":"$finish"}],"usage":{"prompt_tokens":1000,"completion_tokens":100}}""")

    fun replyCalls(vararg calls: Pair<String, String>, finish: String = "tool_calls") {
        val list = calls.mapIndexed { index, (name, arguments) ->
            """{"index":$index,"id":"c${answers.size}_$index","function":{"name":"$name","arguments":${JsonPrimitive(arguments)}}}"""
        }
        provider.stream("""{"choices":[{"delta":{"tool_calls":[${list.joinToString()}]},"finish_reason":"$finish"}]}""")
    }

    override fun close() = provider.close()
}

fun json(vararg fields: Pair<String, String>): String =
    buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }.toString()
