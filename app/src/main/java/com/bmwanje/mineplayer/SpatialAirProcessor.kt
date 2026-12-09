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
    private var inputEncoding = C.ENCODING_INVALID
    private var inputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var output = AudioProcessor.EMPTY_BUFFER
    private var floatBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var ended = false
    private var spatialAir = 60f

    fun setSpatialAir(percent: Float) {
        spatialAir = percent.coerceIn(0f, 100f)
        if (handle != 0L) nativeSetAir(handle, spatialAir)
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount != 2 ||
            (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT && inputAudioFormat.encoding != C.ENCODING_PCM_16BIT)) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        inputFormat = inputAudioFormat
        inputEncoding = inputAudioFormat.encoding
        sampleRate = inputAudioFormat.sampleRate
        outputFormat = AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, C.ENCODING_PCM_FLOAT)
        return outputFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames: Int
        val pcm: ByteBuffer
        if (inputEncoding == C.ENCODING_PCM_16BIT) {
            val samples = inputBuffer.remaining() / Short.SIZE_BYTES
            frames = samples / 2
            val required = samples * Float.SIZE_BYTES
            if (floatBuffer.capacity() < required) {
                floatBuffer = ByteBuffer.allocateDirect(required).order(ByteOrder.nativeOrder())
            }
            floatBuffer.clear()
            val shorts = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            repeat(samples) { floatBuffer.putFloat(shorts.get().toFloat() / 32768f) }
            floatBuffer.flip()
            inputBuffer.position(inputBuffer.limit())
            pcm = floatBuffer
        } else {
            pcm = inputBuffer.slice().order(ByteOrder.nativeOrder())
            frames = pcm.remaining() / (2 * Float.SIZE_BYTES)
            inputBuffer.position(inputBuffer.limit())
        }
        if (frames > 0 && handle != 0L && pcm.isDirect) nativeProcess(handle, pcm, 0, frames)
        output = pcm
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
        if (handle != 0L) nativeSetAir(handle, spatialAir)
    }
    override fun reset() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        outputFormat = AudioProcessor.AudioFormat.NOT_SET
        inputEncoding = C.ENCODING_INVALID
        output = AudioProcessor.EMPTY_BUFFER
        floatBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        ended = false
    }
}
