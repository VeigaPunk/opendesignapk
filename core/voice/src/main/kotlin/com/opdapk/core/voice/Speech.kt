package com.opdapk.core.voice

import java.io.Closeable
import java.io.File

/** Turns sound into text. Sound is always 16-bit, 16 000 samples a second, one channel. All calls come from one thread. */
interface Speech {
    fun open(pack: File, speech: File): Recognizer

    fun detector(model: File, speech: File): Detector
}

/** One downloaded file, ready to listen to any of its languages. */
interface Recognizer : Closeable {
    fun listen(code: String): Listening
}

/** One recording in one language. What it returns are TinyASR's events, which [Transcript] reads. */
interface Listening : Closeable {
    fun push(samples: ShortArray, count: Int): String

    fun finish(): String
}

interface Detector : Closeable {
    /** How many of the samples are speech. */
    fun speech(samples: ShortArray, count: Int): Int

    /** The likeliest of [codes], or null when nobody speaks. */
    fun detect(samples: ShortArray, count: Int, codes: List<String>): Guess?
}

/** [sure] goes from 0 to 1. */
data class Guess(val code: String, val sure: Float)

const val SAMPLE_RATE = 16_000

/** TinyASR itself, behind tools/tinyasr/voice.c. */
internal object Native {
    /** False in a build without the library, and on a phone whose processor it was not built for. */
    val available: Boolean = try {
        System.loadLibrary("opdvoice")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic external fun pin(): Int
    @JvmStatic external fun open(pack: String, vad: String, threads: Int): Long
    @JvmStatic external fun close(models: Long)
    @JvmStatic external fun start(models: Long, language: String): Long
    @JvmStatic external fun push(session: Long, samples: ShortArray, count: Int): ByteArray
    @JvmStatic external fun finish(session: Long): ByteArray
    @JvmStatic external fun end(session: Long)
    @JvmStatic external fun openDetector(model: ByteArray, vad: ByteArray, threads: Int): Long
    @JvmStatic external fun closeDetector(detector: Long)
    @JvmStatic external fun speech(detector: Long, samples: ShortArray, count: Int): Int
    @JvmStatic external fun detect(detector: Long, samples: ShortArray, count: Int, candidates: String): ByteArray
}

internal class TinyAsr : Speech {
    /** Found on the thread that recognizes, which stays on the fast cores from then on. */
    private val threads by lazy { Native.pin().coerceIn(1, 4) }

    override fun open(pack: File, speech: File): Recognizer {
        val models = Native.open(pack.path, speech.path, threads)
        return object : Recognizer {
            override fun listen(code: String) = Session(Native.start(models, code))
            override fun close() = Native.close(models)
        }
    }

    private class Session(private val session: Long) : Listening {
        override fun push(samples: ShortArray, count: Int) = Native.push(session, samples, count).decodeToString()
        override fun finish() = Native.finish(session).decodeToString()
        override fun close() = Native.end(session)
    }

    override fun detector(model: File, speech: File): Detector {
        val detector = Native.openDetector(model.readBytes(), speech.readBytes(), threads)
        return object : Detector {
            override fun speech(samples: ShortArray, count: Int) = Native.speech(detector, samples, count)
            override fun detect(samples: ShortArray, count: Int, codes: List<String>): Guess? {
                val answer = Native.detect(detector, samples, count, codes.joinToString(",")).decodeToString()
                if (answer.isEmpty()) return null
                return Guess(answer.substringBefore(' '), answer.substringAfter(' ').toInt() / 1000f)
            }
            override fun close() = Native.closeDetector(detector)
        }
    }
}
