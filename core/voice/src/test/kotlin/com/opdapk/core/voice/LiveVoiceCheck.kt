package com.opdapk.core.voice

import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The whole way with the real library, real languages from the real server and real recordings. It never runs by itself:
 *
 *   tools/tinyasr/build.sh host
 *   OPD_VOICE_LIVE=FOLDER ./gradlew :core:voice:testDebugUnitTest --tests '*LiveVoiceCheck'
 *
 * FOLDER keeps the downloads, and holds recordings named CODE-WORD.raw (16-bit, 16 kHz, one channel): WORD must be heard in CODE.
 */
class LiveVoiceCheck {
    @Test fun `real recordings are understood, each in its own language`() {
        val folder = System.getProperty("opd.voice.live")?.let(::File)
        assumeTrue(folder != null && Native.available)
        val recordings = folder!!.listFiles { file -> file.extension == "raw" }!!.sorted()
        assertTrue(recordings.isNotEmpty())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        var playing = recordings.first()
        val voice = Voice(LanguageStore(File(folder, "languages"), OkHttpClient(), scope), TinyAsr(), { Playback(playing) }, scope, worker)
        fun codeOf(file: File) = file.name.substringBefore('-')
        recordings.map(::codeOf).distinct().forEach { code ->
            voice.languages.add(Languages.of(code)!!)
            runBlocking { withTimeout(300_000) { voice.languages.state.first { it.loading.isEmpty() && (it.problems.isNotEmpty() || it.choice.mine.any { mine -> Languages.of(mine) == Languages.of(code) }) } } }
        }
        val wrong = mutableListOf<String>()
        println("Languages: ${voice.languages.state.value}")
        recordings.forEach { file ->
            playing = file
            val started = System.nanoTime()
            voice.start(file)
            val end = runBlocking { withTimeout(120_000) { voice.hearing.filterNotNull().first { it.stage == Stage.DONE || it.stage == Stage.FAILED } } }
            println("${file.name}: ${end.code} \"${end.text}\" ${end.problem.orEmpty()} (${file.length() / 32} ms of sound in ${(System.nanoTime() - started) / 1_000_000} ms)")
            voice.drop(file)
            if (end.code != codeOf(file) || file.nameWithoutExtension.substringAfter('-') !in end.text.lowercase()) wrong += "${file.name} came out as ${end.code}: ${end.text}"
        }
        assertEquals(emptyList<String>(), wrong)
        scope.cancel()
        worker.close()
    }

    /** Ten times as fast as it was spoken, then silence until the recording ends by itself. */
    private class Playback(file: File) : Microphone {
        private val sound = file.readBytes()
        private var at = 0

        override fun read(into: ShortArray): Int {
            Thread.sleep(10)
            for (i in into.indices) {
                into[i] = if (at + 1 < sound.size) ((sound[at].toInt() and 0xff) or (sound[at + 1].toInt() shl 8)).toShort() else 0
                at += 2
            }
            return into.size
        }

        override fun close() = Unit
    }
}
