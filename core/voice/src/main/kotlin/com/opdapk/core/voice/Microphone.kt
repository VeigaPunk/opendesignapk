package com.opdapk.core.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.Closeable
import java.io.IOException

interface Microphone : Closeable {
    /** Waits for the next samples and returns how many there are. */
    fun read(into: ShortArray): Int
}

internal class PhoneMicrophone : Microphone {
    private val record: AudioRecord

    init {
        val least = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // Without the permission the constructor leaves a record that is not initialised.
        @SuppressLint("MissingPermission")
        record = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(least, SAMPLE_RATE * 2))
        } catch (e: IllegalArgumentException) {
            throw IOException(BUSY, e)
        }
        if (record.state == AudioRecord.STATE_INITIALIZED) record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            throw IOException(BUSY)
        }
    }

    override fun read(into: ShortArray): Int {
        val count = record.read(into, 0, into.size)
        if (count < 0) throw IOException("The microphone stopped.")
        return count
    }

    override fun close() {
        record.stop()
        record.release()
    }

    private companion object {
        const val BUSY = "The microphone could not be opened. Another app may be using it."
    }
}
