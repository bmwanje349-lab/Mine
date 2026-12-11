package com.bmwanje.mineplayer

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@UnstableApi
class MineRenderersFactory(context: android.content.Context, processor: SpatialAirProcessor) : DefaultRenderersFactory(context) {
    private val spatialProcessor = processor
    override fun buildAudioSink(
        context: android.content.Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean
    ) = DefaultAudioSink.Builder(context)
        .setAudioProcessors(arrayOf(spatialProcessor))
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioOutputPlaybackParams)
        .build()
}

@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var spatialProcessor: SpatialAirProcessor? = null

    override fun onCreate() {
        super.onCreate()
        val processor = SpatialAirProcessor()
        spatialProcessor = processor
        SpatialAirControl.processor = processor
        val player = ExoPlayer.Builder(this, MineRenderersFactory(this, processor)).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true
            )
            setHandleAudioBecomingNoisy(true)
        }
        session = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        SpatialAirControl.processor = null
        session?.run { player.release(); release() }
        session = null
        spatialProcessor = null
        super.onDestroy()
    }
}
