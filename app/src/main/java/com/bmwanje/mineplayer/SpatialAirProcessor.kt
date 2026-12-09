package com.bmwanje.mineplayer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.media3.common.util.UnstableApi
class SpatialAirProcessor : AudioProcessor {
    companion object {
        init { System.loadLibrary("mine_spatial_air") }
        @JvmStatic private external fun nativeCreate(sampleRate: Int): Long
        @JvmStatic private external fun nativeSetAir(handle: Long, value: Float)
        @JvmStatic private external fun nativeProcess(handle: Long, buffer: ByteBuffer, offsetBytes: Int, frames: Int)
        @JvmStatic private external fun nativeDestroy(handle: Long)
    }

    private var handle = 0L
    private var sampleRate = 48000
    private var inputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var output = AudioProcessor.EMPTY_BUFFER
    private var ended = false

    fun setSpatialAir(percent: Float) { if (handle != 0L) nativeSetAir(handle, percent.coerceIn(0f, 100f)) }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        if (inputAudioFormat.channelCount != 2 || inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        return inputAudioFormat
    }
    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET
    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / (2 * Float.SIZE_BYTES)
        if (frames > 0 && handle != 0L && inputBuffer.isDirect) {
            nativeProcess(handle, inputBuffer, inputBuffer.position(), frames)
        }
        output = inputBuffer
    }
    override fun getOutput(): ByteBuffer {
        val result = output
        output = AudioProcessor.EMPTY_BUFFER
        return result
    }
    override fun queueEndOfStream() { ended = true }
    override fun isEnded(): Boolean = ended && output === AudioProcessor.EMPTY_BUFFER
    override fun flush() {
        ended = false
        if (handle != 0L) nativeDestroy(handle)
        handle = nativeCreate(sampleRate)
    }
    override fun reset() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        output = AudioProcessor.EMPTY_BUFFER
        ended = false
    }
}
