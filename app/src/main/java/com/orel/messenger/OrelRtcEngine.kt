package com.orel.messenger

import android.content.Context
import org.webrtc.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private object OrelRtcShared {
    @Volatile private var ready=false
    lateinit var egl: EglBase
        private set
    lateinit var factory: PeerConnectionFactory
        private set
    lateinit var audioTrack: AudioTrack
        private set

    @Synchronized fun initialize(context: Context) {
        if(ready) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
        )
        egl=EglBase.create()
        factory=PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext,true,true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        val audioSource=factory.createAudioSource(MediaConstraints())
        audioTrack=factory.createAudioTrack("orel-audio",audioSource)
        ready=true
    }
}

/**
 * Peer-to-peer media engine. Signaling and TURN credentials are supplied by the app backend.
 */
class OrelRtcEngine(
    context: Context,
    private val onIce: (IceCandidate) -> Unit,
    private val onRemoteVideo: (VideoTrack) -> Unit,
    private val onState: (String) -> Unit,
    extraIceServers: List<PeerConnection.IceServer> = emptyList()
) {
    private val egl: EglBase
    private val factory: PeerConnectionFactory
    private val peer: PeerConnection
    private val audioTrack: AudioTrack
    private var videoTrack: VideoTrack? = null
    private var capturer: CameraVideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var remoteDescriptionSet = false
    private val pendingRemoteIce = mutableListOf<IceCandidate>()

    val eglContext: EglBase.Context get() = egl.eglBaseContext
    val localVideo: VideoTrack? get() = videoTrack

    init {
        OrelRtcShared.initialize(context)
        egl=OrelRtcShared.egl
        factory=OrelRtcShared.factory
        audioTrack=OrelRtcShared.audioTrack

        val ice = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        ) + extraIceServers
        val config = PeerConnection.RTCConfiguration(ice).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                onState(state.name.lowercase())
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidate(candidate: IceCandidate) { onIce(candidate) }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {
                stream.videoTracks.firstOrNull()?.let(onRemoteVideo)
            }
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
                (receiver.track() as? VideoTrack)?.let(onRemoteVideo)
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.let(onRemoteVideo)
            }
        }) ?: error("Не удалось создать WebRTC соединение")

        peer.addTrack(audioTrack, listOf("orel-stream"))
    }

    fun enableVideo(context: Context) {
        if (videoTrack != null) return
        val enumerator = Camera2Enumerator(context)
        val cameraName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
            ?: enumerator.deviceNames.firstOrNull()
            ?: error("Камера не найдена")
        capturer = enumerator.createCapturer(cameraName, null)
            ?: error("Не удалось открыть камеру")
        textureHelper = SurfaceTextureHelper.create("OrelCamera", egl.eglBaseContext)
        videoSource = factory.createVideoSource(false)
        capturer!!.initialize(textureHelper, context, videoSource!!.capturerObserver)
        capturer!!.startCapture(640, 480, 24)
        val track = factory.createVideoTrack("orel-video", videoSource)
        videoTrack = track
        peer.addTrack(track, listOf("orel-stream"))
    }

    fun setMicrophoneEnabled(enabled: Boolean) { audioTrack.setEnabled(enabled) }
    fun setCameraEnabled(enabled: Boolean) { videoTrack?.setEnabled(enabled) }

    suspend fun createOffer(): String = createDescription(true)
    suspend fun createAnswer(): String = createDescription(false)

    private suspend fun createDescription(offer: Boolean): String =
        suspendCancellableCoroutine { continuation ->
            val observer = object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription) {
                    peer.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(desc: SessionDescription) {}
                        override fun onSetSuccess() {
                            if (continuation.isActive) continuation.resume(description.description)
                        }
                        override fun onCreateFailure(error: String) {
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                        }
                        override fun onSetFailure(error: String) {
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                        }
                    }, description)
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                }
                override fun onSetFailure(error: String) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                }
            }
            if (offer) peer.createOffer(observer, MediaConstraints())
            else peer.createAnswer(observer, MediaConstraints())
        }

    suspend fun setRemote(type: SessionDescription.Type, sdp: String) =
        suspendCancellableCoroutine<Unit> { continuation ->
            peer.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription) {}
                override fun onSetSuccess() {
                    remoteDescriptionSet = true
                    pendingRemoteIce.forEach { peer.addIceCandidate(it) }
                    pendingRemoteIce.clear()
                    if (continuation.isActive) continuation.resume(Unit)
                }
                override fun onCreateFailure(error: String) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                }
                override fun onSetFailure(error: String) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error))
                }
            }, SessionDescription(type, sdp))
        }

    fun addRemoteIce(mid: String?, line: Int, candidate: String) {
        val ice = IceCandidate(mid, line, candidate)
        if (remoteDescriptionSet) peer.addIceCandidate(ice) else pendingRemoteIce.add(ice)
    }

    fun close() {
        try { capturer?.stopCapture() } catch (_: Exception) {}
        capturer?.dispose()
        videoTrack?.dispose()
        videoSource?.dispose()
        textureHelper?.dispose()
        peer.close()
        peer.dispose()
    }
}
