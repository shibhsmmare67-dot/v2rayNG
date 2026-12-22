package com.livetranslator.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import java.io.IOException
import kotlin.concurrent.thread

/** Reads 16 kHz mono audio from other apps ([projection] given) or from the microphone. */
class AudioInput(
    projection: MediaProjection?,
    private val onWindow: (FloatArray) -> Unit,
    private val onFailure: () -> Unit,
) : AutoCloseable {
    @Volatile private var running = true
    private val record = createRecord(projection)
    private val reader: Thread

    init {
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) throw IOException("AudioRecord not initialised")
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Recording refused")
        } catch (e: Exception) {
            record.release()
            throw e
        }
        reader = thread(name = "audio-input") { readLoop() }
    }

    private fun readLoop() {
        val pcm = ShortArray(SpeechSegmenter.WINDOW)
        var filled = 0
        try {
            while (running) {
                val n = record.read(pcm, filled, pcm.size - filled)
                if (n < 0) {
                    if (running) onFailure()
                    return
                }
                filled += n
                if (filled == pcm.size) {
                    onWindow(FloatArray(pcm.size) { pcm[it] / 32768f })
                    filled = 0
                }
            }
        } finally {
            record.release()
        }
    }

    override fun close() {
        running = false
        // Unblocks read(); the reader thread then releases the recorder.
        runCatching { record.stop() }
    }

    // MainActivity only starts the service after RECORD_AUDIO was granted; if it is revoked,
    // construction throws and CaptionService reports it.
    @SuppressLint("MissingPermission")
    private fun createRecord(projection: MediaProjection?): AudioRecord {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SpeechSegmenter.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(BUFFER_BYTES)
        if (projection == null) {
            builder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        } else {
            // Speech read aloud by this app uses another usage, so it is never captured.
            builder.setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build(),
            )
        }
        return builder.build()
    }

    private companion object {
        const val BUFFER_BYTES = SpeechSegmenter.SAMPLE_RATE * 2 // one second
    }
}
