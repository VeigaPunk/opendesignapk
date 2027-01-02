package com.opdapk.core.voice

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Hears one word per second of sound, in the language it was opened with. */
class FakeSpeech(private val guesses: ArrayDeque<Guess> = ArrayDeque()) : Speech {
    val log = CopyOnWriteArrayList<String>()
    var unreadable: String? = null

    override fun open(pack: File, speech: File): Recognizer {
        if (pack.name == unreadable) throw java.io.IOException("bad file")
        log += "open ${pack.name}"
        return object : Recognizer {
            override fun listen(code: String): Listening {
                log += "listen $code"
                return object : Listening {
                    var heard = 0
                    override fun push(samples: ShortArray, count: Int): String {
                        heard += count
                        val words = (1..heard / SAMPLE_RATE).joinToString(",") { """{"text":"$code$it","start":0,"end":1}""" }
                        return """[{"type":"partial","open":[$words],"tail":[]},{"type":"new kind"}]"""
                    }
                    override fun finish() = """[{"type":"replace","words":[{"text":"$code"},{"text":"done"},{"text":".","join":true}]}]"""
                    override fun close() {
                        log += "end $code"
                    }
                }
            }
            override fun close() {
                log += "close ${pack.name}"
            }
        }
    }

    override fun detector(model: File, speech: File) = object : Detector {
        override fun speech(samples: ShortArray, count: Int) = count
        override fun detect(samples: ShortArray, count: Int, codes: List<String>) = guesses.removeFirstOrNull()
        override fun close() = Unit
    }
}

/** Gives the sound that a test puts in, a tenth of a second at a time. */
class FakeMicrophone : Microphone {
    private val waiting = LinkedBlockingQueue<Int>()
    @Volatile var closed = false

    fun speak(seconds: Int) = repeat(seconds * 10) { waiting.put(SAMPLE_RATE / 10) }

    override fun read(into: ShortArray): Int {
        val count = waiting.poll(20, TimeUnit.MILLISECONDS) ?: return 0
        into.fill(4_000, 0, count)
        return count
    }

    override fun close() {
        closed = true
    }
}
