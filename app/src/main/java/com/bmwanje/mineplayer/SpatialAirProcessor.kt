package com.bmwanje.mineplayer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Shared setting survives processor flushes and audio-track reconfiguration. */
object SpatialAirControl {
    @Volatile var percent: Float = 60f
    @Volatile var processor: SpatialAirProcessor? = null
    fun set(value: Float) {
        percent = value.coerceIn(0f, 100f)
        processor?.setSpatialAir(percent)
    }
}

@UnstableApi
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
    private var intOutputBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var ended = false
    private var spatialAir = 60f

    fun setSpatialAir(percent: Float) {
        spatialAir = percent.coerceIn(0f, 100f)
        if (handle != 0L) nativeSetAir(handle, spatialAir)
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // The spatial engine is stereo PCM only. Do not reject mono, multichannel,
        // or uncommon PCM files: tell Media3 to bypass this processor for those tracks.
        if (inputAudioFormat.channelCount != 2 ||
            (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT && inputAudioFormat.encoding != C.ENCODING_PCM_16BIT)) {
            inputFormat = AudioProcessor.AudioFormat.NOT_SET
            outputFormat = AudioProcessor.AudioFormat.NOT_SET
            inputEncoding = C.ENCODING_INVALID
            return AudioProcessor.AudioFormat.NOT_SET
        }
        inputFormat = inputAudioFormat
        inputEncoding = inputAudioFormat.encoding
        sampleRate = inputAudioFormat.sampleRate
        // Preserve the decoder's PCM format. In particular, don't force every
        // ordinary 16-bit song onto PCM_FLOAT AudioTrack output.
        outputFormat = AudioProcessor.AudioFormat(sampleRate, 2, inputEncoding)
        return outputFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inputBytes = inputBuffer.remaining()
        if (inputBytes == 0) return
        val frames: Int
        val pcm: ByteBuffer
        if (inputEncoding == C.ENCODING_PCM_16BIT) {
            frames = inputBytes / (2 * Short.SIZE_BYTES)
            val samples = frames * 2
            val required = samples * Float.SIZE_BYTES
            if (floatBuffer.capacity() < required) {
                floatBuffer = ByteBuffer.allocateDirect(required).order(ByteOrder.nativeOrder())
            }
            floatBuffer.clear()
            val shorts = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            repeat(samples) { floatBuffer.putFloat(shorts.get().toFloat() / 32768f) }
            floatBuffer.flip()
            if (frames > 0 && handle != 0L) nativeProcess(handle, floatBuffer, 0, frames)

            // Convert the processed floats back to 16-bit PCM so the sink can
            // use the device's broadly supported integer AudioTrack path.
            val requiredOutput = samples * Short.SIZE_BYTES
            if (intOutputBuffer.capacity() < requiredOutput) {
                intOutputBuffer = ByteBuffer.allocateDirect(requiredOutput).order(ByteOrder.LITTLE_ENDIAN)
            }
            intOutputBuffer.clear()
            val values = floatBuffer.asFloatBuffer()
            repeat(samples) {
                val value = values.get().coerceIn(-1f, 1f)
                val scaled = (value * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                intOutputBuffer.putShort(scaled.toShort())
            }
            intOutputBuffer.flip()
            inputBuffer.position(inputBuffer.limit())
            pcm = intOutputBuffer
        } else {
            pcm = inputBuffer.slice().order(ByteOrder.nativeOrder())
            frames = pcm.remaining() / (2 * Float.SIZE_BYTES)
            if (frames > 0 && handle != 0L && pcm.isDirect) nativeProcess(handle, pcm, 0, frames)
            inputBuffer.position(inputBuffer.limit())
        }
        output = pcm
        inputBuffer.position(inputBuffer.limit())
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
        if (handle != 0L) nativeSetAir(handle, SpatialAirControl.percent)
    }

    override fun reset() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
        inputFormat = AudioProcessor.AudioFormat.NOT_SET
        outputFormat = AudioProcessor.AudioFormat.NOT_SET
        inputEncoding = C.ENCODING_INVALID
        output = AudioProcessor.EMPTY_BUFFER
        floatBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
        intOutputBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
        ended = false
    }
}
