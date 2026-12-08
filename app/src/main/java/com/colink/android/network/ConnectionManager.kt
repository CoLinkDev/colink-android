package com.colink.android.network

import android.content.ContentValues
import android.content.Context
import androidx.annotation.StringRes
import com.colink.android.R
import com.colink.android.domain.model.CloudConnectionState
import com.colink.android.domain.model.CloudStatus
import com.colink.android.domain.model.FileTransfer
import com.colink.android.domain.model.FileTransferDirection
import com.colink.android.domain.model.MessageDirection
import com.colink.android.domain.model.MessageDeliveryStatus
import com.colink.android.domain.model.DeviceIdentity
import com.colink.android.domain.repository.AuthRepository
import com.colink.android.domain.repository.DeviceRepository
import com.colink.android.domain.repository.FileTransferRepository
import com.colink.android.domain.repository.MessageRepository
import com.colink.android.data.local.datastore.SettingsDataStore
import com.colink.android.notification.CoLinkNotifier
import com.colink.android.network.cloud.CloudWebSocketClient
import com.colink.android.network.cloud.TicketProvider
import com.colink.android.network.lan.LanWebSocketClient
import com.colink.android.network.lan.LanEndpoint
import com.colink.android.network.lan.LanRuntimeState
import com.colink.android.network.lan.LanSwimClient
import com.colink.android.network.lan.LanTrustStore
import com.colink.android.network.lan.LanWebSocketServer
import com.colink.android.network.lan.NsdDiscovery
import com.colink.android.network.lan.REASON_PAIR_STRING_ALREADY_TRUSTED
import com.colink.android.network.lan.REASON_PAIR_STRING_DEVICE_UNAVAILABLE
import com.colink.android.network.lan.REASON_PAIR_STRING_EXPIRED
import com.colink.android.network.lan.REASON_PAIR_STRING_INVALID
import com.colink.android.network.lan.REASON_PAIR_STRING_LOCAL_IDENTITY_UNAVAILABLE
import com.colink.android.network.lan.REASON_PAIR_STRING_UNAVAILABLE
import com.colink.android.network.lan.PairStringStore
import com.colink.android.network.lan.TransferConnection
import com.colink.android.network.filesystem.LocalFilesystem
import com.colink.android.network.filesystem.LocalFilesystemException
import com.colink.android.network.filesystem.AuthorizedUploadDestination
import com.colink.android.network.filev4.FileV4Selection
import com.colink.android.network.filev4.FileV4Coordinator
import com.colink.android.network.filev4.FileV4IncomingOfferPolicy
import com.colink.android.network.filev4.FileV4Summary
import com.colink.android.network.filev4.FILE_V4_MIN_BUSINESS_MINOR
import com.colink.android.network.filev4.isFileV4Control
import com.colink.android.network.filev4.isFileV4AuthorizationBound
import com.colink.android.network.filev4.matchesFileV4TopLevelKind
import com.colink.android.network.camera.CameraStreamHost
import com.colink.android.network.camera.EncodedCameraFrame
import com.colink.android.network.camera.CameraDataFrame
import com.colink.android.network.camera.CameraConfigException
import com.colink.android.network.message.BusinessEnvelope
import com.colink.android.network.message.BUSINESS_PROTOCOL_VERSION
import com.colink.android.network.message.CLOUD_WEBSOCKET_PROTOCOL_VERSION
import com.colink.android.network.message.CloudClientEnvelope
import com.colink.android.network.message.CloudServerEnvelope
import com.colink.android.network.message.DeviceOnlinePayload
import com.colink.android.network.message.PushNotificationPayload
import com.colink.android.network.message.FILE_ACCEPT_TYPE
import com.colink.android.network.message.FILE_ACK_TYPE
import com.colink.android.network.message.FILE_CANCEL_TYPE
import com.colink.android.network.message.FILE_CHUNK_TYPE
import com.colink.android.network.message.FILE_DONE_TYPE
import com.colink.android.network.message.FILE_OFFER_TYPE
import com.colink.android.network.message.FILE_READY_TYPE
import com.colink.android.network.message.FILE_REJECT_TYPE
import com.colink.android.network.message.FILE_RETRANSMIT_TYPE
import com.colink.android.network.message.FILE_V3_ACCEPT_TYPE
import com.colink.android.network.message.FILE_V3_ACK_TYPE
import com.colink.android.network.message.FILE_V3_CANCEL_TYPE
import com.colink.android.network.message.FILE_V3_CHUNK_TYPE
import com.colink.android.network.message.FILE_V3_DONE_TYPE
import com.colink.android.network.message.FILE_V3_FINISH_TYPE
import com.colink.android.network.message.FILE_V3_OFFER_TYPE
import com.colink.android.network.message.FILE_V3_READY_TYPE
import com.colink.android.network.message.FILE_V3_REJECT_TYPE
import com.colink.android.network.message.FILE_V3_RETRANSMIT_TYPE
import com.colink.android.network.message.MUSIC_ALIVE_TYPE
import com.colink.android.network.message.MUSIC_LYRIC_TYPE
import com.colink.android.network.message.MUSIC_PROGRESS_TYPE
import com.colink.android.network.message.MUSIC_REQUEST_TYPE
import com.colink.android.network.message.MUSIC_TRACK_TYPE
import com.colink.android.network.message.MusicAlivePayload
import com.colink.android.network.message.MusicLyricPayload
import com.colink.android.network.message.MusicProgressPayload
import com.colink.android.network.message.MusicRequestPayload
import com.colink.android.network.message.MusicTrackPayload
import com.colink.android.network.message.SYSINFO_ALIVE_TYPE
import com.colink.android.network.message.SYSINFO_STATS_TYPE
import com.colink.android.network.message.SYSTEM_CONTROL_ACK_TYPE
import com.colink.android.network.message.SYSTEM_CONTROL_COMMAND_TYPE
import com.colink.android.network.message.SYSTEM_CONTROL_ERROR_TYPE
import com.colink.android.network.message.SYSTEM_CONTROL_QUERY_TYPE
import com.colink.android.network.message.SYSTEM_CONTROL_RESULT_TYPE
import com.colink.android.network.message.TERMINAL_CLOSE_TYPE
import com.colink.android.network.message.TERMINAL_DATA_TYPE
import com.colink.android.network.message.TERMINAL_OPEN_ACK_TYPE
import com.colink.android.network.message.TERMINAL_OPEN_TYPE
import com.colink.android.network.message.TERMINAL_RESIZE_TYPE
import com.colink.android.network.message.CAMERA_ALIVE_TYPE
import com.colink.android.network.message.CAMERA_CLOSE_TYPE
import com.colink.android.network.message.CAMERA_CONFIG_ACK_TYPE
import com.colink.android.network.message.CAMERA_CONFIG_TYPE
import com.colink.android.network.message.CAMERA_FRAME_TYPE
import com.colink.android.network.message.CAMERA_LIST_RESULT_TYPE
import com.colink.android.network.message.CAMERA_LIST_TYPE
import com.colink.android.network.message.CAMERA_OPEN_ACK_TYPE
import com.colink.android.network.message.CAMERA_OPEN_TYPE
import com.colink.android.network.message.CAMERA_READY_TYPE
import com.colink.android.network.message.CAMERA_V2_ALIVE_TYPE
import com.colink.android.network.message.CAMERA_V2_CLOSE_TYPE
import com.colink.android.network.message.CAMERA_V2_CONFIG_ACK_TYPE
import com.colink.android.network.message.CAMERA_V2_CONFIG_TYPE
import com.colink.android.network.message.CAMERA_V2_FRAME_TYPE
import com.colink.android.network.message.CAMERA_V2_LIST_RESULT_TYPE
import com.colink.android.network.message.CAMERA_V2_LIST_TYPE
import com.colink.android.network.message.CAMERA_V2_OPEN_ACK_TYPE
import com.colink.android.network.message.CAMERA_V2_OPEN_TYPE
import com.colink.android.network.message.CAMERA_V2_READY_TYPE
import com.colink.android.network.message.SysInfoAlivePayload
import com.colink.android.network.message.SysInfoStatsPayload
import com.colink.android.network.message.SystemControlAction
import com.colink.android.network.message.SystemControlAckPayload
import com.colink.android.network.message.SystemControlCommandPayload
import com.colink.android.network.message.SystemControlErrorPayload
import com.colink.android.network.message.SystemControlQueryPayload
import com.colink.android.network.message.SystemControlResultPayload
import com.colink.android.network.message.isValidWakeOnLanMac
import com.colink.android.network.message.FileAckPayload
import com.colink.android.network.message.FileAcceptPayload
import com.colink.android.network.message.FileCancelPayload
import com.colink.android.network.message.FileChunkPayload
import com.colink.android.network.message.FileDonePayload
import com.colink.android.network.message.FileOfferPayload
import com.colink.android.network.message.FileReadyPayload
import com.colink.android.network.message.FileRejectPayload
import com.colink.android.network.message.FileRetransmitPayload
import com.colink.android.network.message.FileFinishPayload
import com.colink.android.network.message.FileV3AcceptPayload
import com.colink.android.network.message.FileV3OfferPayload
import com.colink.android.network.message.FileV3ReadyPayload
import com.colink.android.network.message.FS_DOWNLOAD_TYPE
import com.colink.android.network.message.FS_UPLOAD_TYPE
import com.colink.android.network.message.FS_UPLOAD_READY_TYPE
import com.colink.android.network.message.FS_ERROR_TYPE
import com.colink.android.network.message.FS_LIST_RESULT_TYPE
import com.colink.android.network.message.FS_LIST_TYPE
import com.colink.android.network.message.FS_ROOTS_RESULT_TYPE
import com.colink.android.network.message.FS_ROOTS_TYPE
import com.colink.android.network.message.FS_STAT_TYPE
import com.colink.android.network.message.FS_STAT_RESULT_TYPE
import com.colink.android.network.message.FsDownloadPayload
import com.colink.android.network.message.FsErrorPayload
import com.colink.android.network.message.FsListPayload
import com.colink.android.network.message.FsListResultPayload
import com.colink.android.network.message.FsRootsPayload
import com.colink.android.network.message.FsRootsResultPayload
import com.colink.android.network.message.FsStatPayload
import com.colink.android.network.message.FsUploadPayload
import com.colink.android.network.message.FsUploadReadyPayload
import com.colink.android.network.message.SwimEnvelope
import com.colink.android.network.message.SwimGossip
import com.colink.android.network.message.TEXT_MESSAGE_TYPE
import com.colink.android.network.message.TEXT_MESSAGE_RECEIPT_TYPE
import com.colink.android.network.message.TextMessagePayload
import com.colink.android.network.message.TextMessageReceiptPayload
import com.colink.android.network.message.TerminalClosePayload
import com.colink.android.network.message.TerminalDataPayload
import com.colink.android.network.message.TerminalOpenAckPayload
import com.colink.android.network.message.TerminalOpenPayload
import com.colink.android.network.message.TerminalResizePayload
import com.colink.android.network.message.CameraAlivePayload
import com.colink.android.network.message.CameraClosePayload
import com.colink.android.network.message.CameraConfigAckPayload
import com.colink.android.network.message.CameraConfigPayload
import com.colink.android.network.message.CameraFramePayload
import com.colink.android.network.message.CameraOpenAckPayload
import com.colink.android.network.message.CameraListPayload
import com.colink.android.network.message.CameraListResultPayload
import com.colink.android.network.message.CameraOpenPayload
import com.colink.android.network.message.CameraReadyPayload
import com.colink.android.network.message.CameraV2ConfigAckPayload
import com.colink.android.network.message.CameraV2ConfigPayload
import com.colink.android.network.message.CameraV2OpenAckPayload
import com.colink.android.network.message.CameraV2OpenPayload
import com.colink.android.network.lan.CAMERA_TLS_PIN_MISMATCH
import com.colink.android.network.message.checkBusinessProtocolVersion
import com.colink.android.network.message.supportsBusinessProtocolAtLeast
import com.colink.android.network.transfer.BuiltFileOffer
import com.colink.android.network.transfer.buildFileOffer
import com.colink.android.network.transfer.selectFileChecksumAlgorithm
import com.colink.android.network.transfer.FILE_CHUNK_SIZE
import com.colink.android.network.transfer.FileChecksumVerifier
import com.colink.android.network.transfer.matchesFileChecksum
import com.colink.android.network.transfer.FileDataFrame
import com.colink.android.network.transfer.FileDataFrameKind
import com.colink.android.network.transfer.readFileMetadata
import com.colink.android.network.music.MusicSyncManager
import com.colink.android.network.sysinfo.SysInfoSyncManager
import com.colink.android.util.LocaleHelper
import android.content.ContentResolver
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.io.InputStream
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.colink.android.util.CoLinkLog
import com.colink.android.developer.TrafficMonitor
import java.net.URI
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import okhttp3.WebSocket

private const val MAX_TEXT_LENGTH = 10_000
private const val FILE_ACK_INTERVAL_CHUNKS = 7L
private const val LAN_SEND_WINDOW_CHUNKS = 8L
private const val CAMERA_CLOUD_QUEUE_LIMIT_BYTES = 64L * 1024L
private const val CAMERA_LAN_QUEUE_LIMIT_BYTES = 128L * 1024L
private const val RELAY_SEND_WINDOW_CHUNKS = FILE_ACK_INTERVAL_CHUNKS
private const val FILE_V3_RELAY_SEND_WINDOW_CHUNKS = 4L
private const val FILE_V3_RELAY_ACK_INTERVAL_CHUNKS = 4L
private const val FILE_V3_RELAY_ACK_INTERVAL_MILLIS = 500L
private const val TRANSFER_PROGRESS_INTERVAL_MILLIS = 500L
private const val FILE_V3_RELAY_RETRANSMIT_TIMEOUT_MILLIS = 2_000L
private const val FILE_V3_RELAY_IDLE_TIMEOUT_MILLIS = 2 * 60 * 1_000L
private const val FILE_V3_TERMINAL_RETRY_WINDOW_MILLIS = 2 * 60 * 1_000L
private const val FILE_V3_DONE_TIMEOUT_BASE_MILLIS = 30_000L
private const val FILE_V3_DONE_TIMEOUT_STEP_BYTES = 200L * 1024L * 1024L
private const val FILE_V3_DONE_TIMEOUT_MAX_MILLIS = 10 * 60 * 1_000L
private const val SWIM_PERIOD_MILLIS = 5_000L
private const val SWIM_SUSPECT_TIMEOUT_MILLIS = 3_000L
private const val SWIM_MAX_GOSSIP = 10
private const val SWIM_PROBE_BATCH_SIZE = 2
private const val SWIM_SUSPECT_MISSES = 2
private const val SWIM_PING_REQ_FANOUT = 2
private const val LAN_SEND_TIMEOUT_MILLIS = 15_000L
private const val FILE_OFFER_TIMEOUT_MILLIS = 60_000L
private const val FILE_V3_READY_TIMEOUT_MILLIS = 60_000L
private const val FILESYSTEM_REQUEST_TIMEOUT_MILLIS = 20_000L
private const val FILESYSTEM_UPLOAD_READY_TIMEOUT_MILLIS = 60_000L
private const val SYSTEM_CONTROL_QUERY_TIMEOUT_MILLIS = 5_000L
private const val CAMERA_LIST_TIMEOUT_MILLIS = 20_000L
private const val CAMERA_CONFIG_TIMEOUT_MILLIS = 20_000L
private const val CLOUD_DEVICE_SYNC_INTERVAL_MILLIS = 30 * 1_000L
internal const val MDNS_REFRESH_MIN_INTERVAL_MILLIS = 15_000L
private const val MDNS_REFRESH_ENDPOINT_CHECK_DELAY_MILLIS = 2_000L
private val SYSTEM_CONTROL_QUERY_FIELDS = listOf("volume", "muted", "playback")
private const val PENDING_POWER_QUERY_FIELD = "pending-power"
private const val REASON_AUTH_SIGNATURE_INVALID = "colink:auth.signature_invalid.v1"
private const val REASON_AUTH_KEY_CHANGED = "colink:auth.key_changed.v1"
private const val REASON_PAIRING_USER_REJECTED = "colink:pairing.user_rejected.v1"
private const val REASON_TRANSFER_USER_CANCELLED = "colink:transfer.user_cancelled.v1"
private const val REASON_TRANSFER_USER_REJECTED = "colink:transfer.user_rejected.v1"
private const val REASON_TRANSFER_CHECKSUM_MISMATCH = "colink:transfer.checksum_mismatch.v1"
private const val REASON_TRANSFER_GENERIC = "colink:transfer.generic.v1"
private const val REASON_CAMERA_GENERIC = "colink:camera.generic.v1"

data class PreparedOutgoingTransfer(
    val sessionId: String,
    val algorithm: String,
)

private enum class FileTransferProtocol {
    V2,
    V3,
    ;

    val offerType: String
        get() = if (this == V3) FILE_V3_OFFER_TYPE else FILE_OFFER_TYPE

    val acceptType: String
        get() = if (this == V3) FILE_V3_ACCEPT_TYPE else FILE_ACCEPT_TYPE

    val rejectType: String
        get() = if (this == V3) FILE_V3_REJECT_TYPE else FILE_REJECT_TYPE

    val cancelType: String
        get() = if (this == V3) FILE_V3_CANCEL_TYPE else FILE_CANCEL_TYPE

    val readyType: String
        get() = if (this == V3) FILE_V3_READY_TYPE else FILE_READY_TYPE

    val chunkType: String
        get() = if (this == V3) FILE_V3_CHUNK_TYPE else FILE_CHUNK_TYPE

    val ackType: String
        get() = if (this == V3) FILE_V3_ACK_TYPE else FILE_ACK_TYPE

    val retransmitType: String
        get() = if (this == V3) FILE_V3_RETRANSMIT_TYPE else FILE_RETRANSMIT_TYPE

    val doneType: String
        get() = if (this == V3) FILE_V3_DONE_TYPE else FILE_DONE_TYPE
}

enum class RemoteFilesystemSupport {
    SUPPORTED,
    TOO_OLD,
    UNKNOWN,
}

enum class RemoteCameraSupport {
    SUPPORTED,
    TOO_OLD,
    UNKNOWN,
}

enum class SystemControlSupport {
    SUPPORTED,
    TOO_OLD,
    UNKNOWN,
}

data class PeerProtocolVersions(
    val p2pVersion: String? = null,
    val businessVersion: String? = null,
)

internal fun shouldRefreshMdnsDiscovery(
    endpointIp: String?,
    sourceIp: String,
    previousRefreshAt: Long?,
    now: Long,
): Boolean =
    endpointIp != sourceIp &&
        (previousRefreshAt == null || now - previousRefreshAt >= MDNS_REFRESH_MIN_INTERVAL_MILLIS)

internal fun fileV3DoneTimeoutMillis(fileSize: Long): Long {
    val normalizedSize = fileSize.coerceAtLeast(0)
    val extraSeconds = normalizedSize / FILE_V3_DONE_TIMEOUT_STEP_BYTES +
        if (normalizedSize % FILE_V3_DONE_TIMEOUT_STEP_BYTES == 0L) 0L else 1L
    return (FILE_V3_DONE_TIMEOUT_BASE_MILLIS + extraSeconds * 1_000L)
        .coerceAtMost(FILE_V3_DONE_TIMEOUT_MAX_MILLIS)
}

internal fun cloudBackoffDelay(attempt: Int): Long =
    when {
        attempt <= 3 -> 1_000L
        attempt <= 6 -> 2_000L
        attempt == 7 -> 4_000L
        attempt == 8 -> 8_000L
        attempt == 9 -> 16_000L
        else -> 30_000L
    }

class RemoteFilesystemUnsupportedException : IllegalStateException(
    "Remote device does not support filesystem browsing",
)

class RemoteFilesystemUploadUnsupportedException : IllegalStateException(
    "Remote device does not support filesystem uploads",
)

class RemoteFilesystemErrorException(
    val reason: String,
    message: String,
) : IllegalStateException(message)

class RemoteCameraUnsupportedException : IllegalStateException(
    "Remote device does not support camera streaming",
)

class RemoteCameraTimeoutException(message: String) : IllegalStateException(message)

class RemoteCameraProtocolException(
    val reason: String? = null,
    message: String,
) : IllegalStateException(message)

class SystemControlUnsupportedException : IllegalStateException(
    "Remote device does not support system control",
)

class SystemControlQueryUnsupportedException : IllegalStateException(
    "Remote device does not support system state queries",
)

sealed interface TerminalEvent {
    data class Opened(val sessionId: String) : TerminalEvent
    data class Output(val sessionId: String, val data: String) : TerminalEvent
    data class Closed(val sessionId: String, val exitCode: Int?) : TerminalEvent
    data class Failed(val sessionId: String, val message: String) : TerminalEvent
}

sealed interface CameraEvent {
    data class Opened(
        val sessionId: String,
        val codec: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val transport: String,
    ) : CameraEvent
    data class Frame(
        val sessionId: String,
        val codec: String,
        val keyframe: Boolean,
        val sequence: Long,
        val timestampMs: Long,
        val data: ByteArray,
    ) : CameraEvent
    data class Closed(
        val sessionId: String,
        val message: String?,
        val reason: String? = null,
    ) : CameraEvent
    data class Failed(
        val sessionId: String,
        val message: String,
        val reason: String? = null,
    ) : CameraEvent
}

private data class PendingCameraConfigRequest(
    val deviceId: String,
    val sessionId: String,
    val result: CompletableDeferred<CameraV2ConfigAckPayload>,
)

data class RemoteFilesystemDownload(
    val requestId: String,
    val deviceId: String,
    val remotePath: String,
    val expectedKind: String,
    val requestedAt: Long,
    val sessionId: String? = null,
    val error: String? = null,
)

data class RemoteFilesystemUpload(
    val requestId: String,
    val deviceId: String,
    val remotePath: String,
    val requestedAt: Long,
    val sessionId: String? = null,
    val error: String? = null,
)

@Singleton
class ConnectionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ticketProvider: TicketProvider,
    private val cloudWebSocketClient: CloudWebSocketClient,
    private val json: Json,
    private val authRepository: AuthRepository,
    private val deviceRepository: DeviceRepository,
    private val messageRepository: MessageRepository,
    private val fileTransferRepository: FileTransferRepository,
    private val settingsDataStore: SettingsDataStore,
    private val lanWebSocketClient: LanWebSocketClient,
    private val lanWebSocketServer: LanWebSocketServer,
    private val pairStringStore: PairStringStore,
    private val lanSwimClient: LanSwimClient,
    private val lanTrustStore: LanTrustStore,
    private val nsdDiscovery: NsdDiscovery,
    private val lanRuntimeState: LanRuntimeState,
    private val musicSyncManager: MusicSyncManager,
    private val sysInfoSyncManager: SysInfoSyncManager,
    private val notifier: CoLinkNotifier,
    private val lanNetworkMonitor: LanNetworkMonitor,
    private val messageRouter: MessageRouter,
    private val localFilesystem: LocalFilesystem,
    private val fileV4Coordinator: FileV4Coordinator,
    private val trafficMonitor: TrafficMonitor,
    private val developerFaultManager: com.colink.android.developer.DeveloperFaultManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cameraStreamHost = CameraStreamHost(
        context,
        ::enqueueCameraFrame,
        ::handleHostedCameraClosed,
    )
    private val _cloudState = MutableStateFlow(CloudConnectionState())
    private val _lanConnectionError = MutableStateFlow<String?>(null)
    private var connectionJob: Job? = null
    private val cloudRestartMutex = Mutex()
    private val cloudStopped = AtomicBoolean(false)
    private var swimJob: Job? = null
    private var suspectJob: Job? = null
    private val incomingTransfers = ConcurrentHashMap<String, IncomingTransferState>()
    private val outgoingTransfers = ConcurrentHashMap<String, OutgoingTransferState>()
    private val fileTransferProtocols = ConcurrentHashMap<String, FileTransferProtocol>()
    private val fileV3TerminalControls = ConcurrentHashMap<String, FileV3TerminalControlState>()
    private val incomingFileOfferCorrelationIds = ConcurrentHashMap<String, String>()
    private val pendingFilesystemRequests = ConcurrentHashMap<String, PendingFilesystemRequest>()
    private val pendingFilesystemUploads = ConcurrentHashMap<String, PendingFilesystemUpload>()
    private val filesystemUploadLock = Any()
    private val pendingSystemControlQueries = ConcurrentHashMap<String, PendingSystemControlQuery>()
    private val terminalOpenRequestIds = ConcurrentHashMap<String, String>()
    private val activeTerminalSessions = ConcurrentHashMap<String, String>()
    private val terminalEventChannel = Channel<TerminalEvent>(Channel.UNLIMITED)
    private val cameraEventChannel = Channel<CameraEvent>(Channel.UNLIMITED)
    private val cameraFrameFlow = MutableSharedFlow<CameraEvent.Frame>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val pendingCameraLists = ConcurrentHashMap<String, CompletableDeferred<List<com.colink.android.network.message.CameraEntry>>>()
    private val pendingCameraConfigs = ConcurrentHashMap<String, PendingCameraConfigRequest>()
    private val cameraOpenRequestIds = ConcurrentHashMap<String, String>()
    private val activeCameraSessions = ConcurrentHashMap<String, String>()
    private val activeCameraCodecs = ConcurrentHashMap<String, String>()
    private val activeCameraV2Sessions = ConcurrentHashMap.newKeySet<String>()
    private val cameraFrameSending = ConcurrentHashMap.newKeySet<String>()
    private val cameraHostTransports = ConcurrentHashMap<String, String>()
    private val cameraHostDevices = ConcurrentHashMap<String, String>()
    private val cameraHostV2Sessions = ConcurrentHashMap.newKeySet<String>()
    private val cameraHostDataConnections = ConcurrentHashMap.newKeySet<String>()
    private val cameraPendingLanReady = ConcurrentHashMap<String, Pair<String, CameraReadyPayload>>()
    private val pendingFilesystemDownloads = ConcurrentHashMap<String, RemoteFilesystemDownload>()
    private val _remoteFilesystemDownloads = MutableStateFlow<Map<String, RemoteFilesystemDownload>>(emptyMap())
    private val _remoteFilesystemUploads = MutableStateFlow<Map<String, RemoteFilesystemUpload>>(emptyMap())
    private val ackSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val cloudBusinessVersions = ConcurrentHashMap<String, String>()
    private val _peerProtocolVersions = MutableStateFlow<Map<String, PeerProtocolVersions>>(emptyMap())
    private val swimMembership = SwimMembership(maxGossip = SWIM_MAX_GOSSIP)
    private val swimLock = Any()
    private val swimProbeMutex = Mutex()
    private val highPrioritySwimRefresh = AtomicBoolean(false)
    private val lanPeerLock = Any()
    private val pendingLanSends = mutableMapOf<String, ArrayDeque<PendingLanSend>>()
    private val lanConnectingPeers = mutableSetOf<String>()
    private val devicePageLanConnections = mutableSetOf<String>()
    private val discoveryRefreshAt = ConcurrentHashMap<String, Long>()
    private val peersMissingMdnsEndpoint = ConcurrentHashMap.newKeySet<String>()
    private val started = AtomicBoolean(false)
    private val lanLifecycle = LanLifecycleController(
        isManagerStarted = started::get,
        startServices = ::startLanServices,
        stopServices = ::stopLanServices,
    )
    private var swimSeq = 0L
    private val probeQueue = ArrayDeque<String>()
    private var probeRoundCandidates = emptyList<String>()

    init {
        fileV4Coordinator.attach(
            send = { deviceId, business, correlationId, envelopeId ->
                sendBusinessMessage(deviceId, business, correlationId, envelopeId)
            },
            version = ::peerBusinessVersion,
            offerPolicy = ::fileV4IncomingOfferPolicy,
        )
    }

    val cloudState: StateFlow<CloudConnectionState> = _cloudState.asStateFlow()
    val remoteFilesystemDownloads: StateFlow<Map<String, RemoteFilesystemDownload>> =
        _remoteFilesystemDownloads.asStateFlow()
    val remoteFilesystemUploads: StateFlow<Map<String, RemoteFilesystemUpload>> =
        _remoteFilesystemUploads.asStateFlow()
    val terminalEvents: Flow<TerminalEvent> = terminalEventChannel.receiveAsFlow()
    val cameraEvents: Flow<CameraEvent> = cameraEventChannel.receiveAsFlow()
    val cameraFrames: Flow<CameraEvent.Frame> = cameraFrameFlow.asSharedFlow()

    val lanConnectionError: StateFlow<String?> = _lanConnectionError.asStateFlow()
    val peerProtocolVersions: StateFlow<Map<String, PeerProtocolVersions>> =
        _peerProtocolVersions.asStateFlow()

    fun start() {
        if (!started.compareAndSet(false, true)) {
            CoLinkLog.d("Connection", "connection manager already started")
            return
        }
        lanLifecycle.resetForManagerStart()
        notifier.ensureEventChannel()
        CoLinkLog.i("Connection", "starting connection manager")
        lanNetworkMonitor.start(
            onLanLost = {
                CoLinkLog.i("Connection", "network lost, stopping LAN services")
                scheduleLanAvailability(available = false)
            },
            onLanAvailable = {
                CoLinkLog.i("Connection", "network available, restarting LAN services")
                scheduleLanAvailability(available = true)
            },
            onNetworkLost = {
                CoLinkLog.i("Connection", "network lost, stopping cloud websocket")
                restartCloudAfterNetworkChange(reason = "network lost", reconnect = false)
            },
            onNetworkAvailable = {
                CoLinkLog.i("Connection", "network available, restarting cloud websocket")
                restartCloudAfterNetworkChange(reason = "network available", reconnect = true)
            },
        )
        scope.launch {
            authRepository.bootstrap()
                .onFailure { error -> CoLinkLog.e("Connection", "failed to bootstrap runtime", error) }
            if (!started.get()) {
                return@launch
            }
            fileTransferRepository.failUnfinished("app restarted")
            lanLifecycle.startIfDesired()
            startCloudIfAllowed()
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) {
            return
        }
        CoLinkLog.i("Connection", "stopping connection manager")
        lanNetworkMonitor.stop()
        connectionJob?.cancel()
        connectionJob = null
        cloudBusinessVersions.clear()
        swimJob?.cancel()
        swimJob = null
        suspectJob?.cancel()
        suspectJob = null
        broadcastLeft()
        lanLifecycle.stopAndInvalidate()
        lanWebSocketServer.stopFileV4Endpoint()
        musicSyncManager.reset()
        incomingTransfers.clear()
        cameraStreamHost.closeAll()
        activeCameraSessions.clear()
        activeCameraCodecs.clear()
        activeCameraV2Sessions.clear()
        pendingCameraConfigs.values.forEach { it.result.cancel() }
        pendingCameraConfigs.clear()
        cameraOpenRequestIds.clear()
        cameraHostTransports.clear()
        cameraHostDevices.clear()
        cameraHostV2Sessions.clear()
        cameraHostDataConnections.clear()
        cameraPendingLanReady.clear()
        cameraFrameSending.clear()
        outgoingTransfers.clear()
        fileV3TerminalControls.clear()
        pendingFilesystemDownloads.clear()
        _remoteFilesystemDownloads.value = emptyMap()
        _remoteFilesystemUploads.value = emptyMap()
        ackSignals.values.forEach { it.complete(Unit) }
        ackSignals.clear()
        lanRuntimeState.clear()
        swimMembership.clear()
        failPendingLanSends("LAN services stopped")
        synchronized(swimLock) {
            probeQueue.clear()
            probeRoundCandidates = emptyList()
        }
        cloudWebSocketClient.close()
        _cloudState.value = CloudConnectionState()
        scope.launch { deviceRepository.clearCloudPresence() }
    }

    fun startCloud() {
        CoLinkLog.i("Cloud", "start cloud requested")
        cloudStopped.set(false)
        scope.launch { startCloudIfAllowed() }
    }

    private suspend fun startCloudIfAllowed() {
        cloudRestartMutex.withLock {
            if (!cloudStopped.get() && settingsDataStore.currentSession() != null && connectionJob?.isActive != true) {
                connectionJob = scope.launch { runCloudLoop() }
            }
        }
    }

    fun stopCloud() {
        CoLinkLog.i("Cloud", "stop cloud requested")
        cloudStopped.set(true)
        connectionJob?.cancel()
        connectionJob = null
        cloudWebSocketClient.close()
        _cloudState.value = CloudConnectionState()
        scope.launch {
            deviceRepository.clearCloudPresence()
            deviceRepository.listLocalDevices()
        }
    }

    suspend fun stopCloudAndJoin() {
        cloudStopped.set(true)
        cloudRestartMutex.withLock {
            val job = connectionJob
            connectionJob = null
            job?.cancel()
            cloudWebSocketClient.close()
            job?.join()
            // A ticket request already in flight may have opened a socket after the first close.
            cloudWebSocketClient.close()
            cloudBusinessVersions.clear()
            _cloudState.value = CloudConnectionState()
            deviceRepository.clearCloudPresence().getOrThrow()
        }
    }

    private fun restartCloudAfterNetworkChange(reason: String, reconnect: Boolean) {
        scope.launch {
            cloudRestartMutex.withLock {
                if (!started.get() || cloudStopped.get()) {
                    return@withLock
                }
                connectionJob?.cancel()
                connectionJob = null
                cloudWebSocketClient.close()
                cloudBusinessVersions.clear()
                deviceRepository.clearCloudPresence()
                _cloudState.value = CloudConnectionState()
                if (reconnect && settingsDataStore.currentSession() != null) {
                    CoLinkLog.i("Cloud", "restarting cloud websocket reason=$reason")
                    connectionJob = scope.launch { runCloudLoop() }
                }
            }
        }
    }

    fun applySettings() {
        CoLinkLog.i("Settings", "applying settings")
        lanLifecycle.startIfDesired()
        scope.launch { startCloudIfAllowed() }
    }

    suspend fun sendMusicAlive(targetDeviceId: String): Result<Unit> =
        sendBusinessMessage(
            targetDeviceId,
            BusinessEnvelope(
                type = MUSIC_ALIVE_TYPE,
                payload = json.encodeToJsonElement(MusicAlivePayload),
            ),
        ).map { Unit }

    suspend fun sendMusicRequest(targetDeviceId: String): Result<Unit> =
        sendBusinessMessage(
            targetDeviceId,
            BusinessEnvelope(
                type = MUSIC_REQUEST_TYPE,
                payload = json.encodeToJsonElement(MusicRequestPayload),
            ),
        ).map { Unit }

    suspend fun sendSysInfoAlive(targetDeviceId: String): Result<Unit> {
        if (!supportsPeerSysInfo(targetDeviceId)) {
            return Result.success(Unit)
        }
        return sendBusinessMessage(
            targetDeviceId,
            BusinessEnvelope(
                type = SYSINFO_ALIVE_TYPE,
                payload = json.encodeToJsonElement(SysInfoAlivePayload),
            ),
        ).map { Unit }
    }

    suspend fun sendSystemControl(
        targetDeviceId: String,
        action: SystemControlAction,
        volume: Int? = null,
        targetMac: String? = null,
        delay: Int? = null,
    ): Result<Unit> {
        require(delay == null || (action.supportsDelay && delay >= 0)) {
            "Delay must be a non-negative value only for sleep, shutdown, or lock"
        }
        require(action.requiresVolume == (volume != null)) {
            "Volume must be present only for set-volume"
        }
        require(volume == null || volume in 0..100) {
            "Volume must be between 0 and 100"
        }
        require(action.requiresTargetMac == (targetMac != null)) {
            "Target MAC must be present only for wake-on-lan"
        }
        require(targetMac == null || isValidWakeOnLanMac(targetMac)) {
            "Target MAC must use XX:XX:XX:XX:XX:XX format"
        }
        if (systemControlSupport(targetDeviceId, action, delay) == SystemControlSupport.TOO_OLD) {
            return Result.failure(SystemControlUnsupportedException())
        }
        return sendBusinessMessage(
            targetDeviceId,
            BusinessEnvelope(
                type = SYSTEM_CONTROL_COMMAND_TYPE,
                payload = json.encodeToJsonElement(
                    SystemControlCommandPayload(
                        action = action.wireValue,
                        delay = delay,
                        volume = volume,
                        targetMac = targetMac,
                    ),
                ),
            ),
        ).map { Unit }
    }

    suspend fun sendWakeOnLanFromLocal(targetMac: String): Result<Unit> = runCatching {
        require(isValidWakeOnLanMac(targetMac)) {
            "Target MAC must use XX:XX:XX:XX:XX:XX format"
        }
        WakeOnLan.send(targetMac)
        Unit
    }

    suspend fun querySystemControlState(deviceId: String): Result<SystemControlResultPayload> =
        runCatching {
            requireSystemControlQuerySupport(deviceId)
            val response = requestSystemControlState(
                deviceId = deviceId,
                request = BusinessEnvelope(
                    type = SYSTEM_CONTROL_QUERY_TYPE,
                    payload = json.encodeToJsonElement(
                        SystemControlQueryPayload(fields = systemControlQueryFields(deviceId)),
                    ),
                ),
            ).getOrThrow()
            json.decodeFromJsonElement(SystemControlResultPayload.serializer(), response.payload)
        }

    suspend fun openTerminal(deviceId: String, cols: Int, rows: Int): Result<String> = runCatching {
        require(cols > 0 && rows > 0) { "Terminal dimensions must be positive" }
        val peerVersion = peerBusinessVersion(deviceId)
            ?: error("Remote device version is unavailable")
        check(supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 9)) {
            "Remote device does not support terminal control"
        }
        val sessionId = UUID.randomUUID().toString()
        val requestId = UUID.randomUUID().toString()
        activeTerminalSessions[sessionId] = deviceId
        terminalOpenRequestIds[sessionId] = requestId
        sendBusinessMessage(
            targetDeviceId = deviceId,
            business = BusinessEnvelope(
                type = TERMINAL_OPEN_TYPE,
                payload = json.encodeToJsonElement(TerminalOpenPayload(sessionId, cols, rows)),
            ),
            envelopeId = requestId,
        ).getOrElse { error ->
            activeTerminalSessions.remove(sessionId)
            terminalOpenRequestIds.remove(sessionId)
            throw error
        }
        sessionId
    }

    suspend fun sendTerminalInput(deviceId: String, sessionId: String, input: String): Result<Unit> =
        runCatching {
            check(activeTerminalSessions[sessionId] == deviceId) { "Terminal session is not active" }
            val data = Base64.getEncoder().encodeToString(input.toByteArray(Charsets.UTF_8))
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(TERMINAL_DATA_TYPE, json.encodeToJsonElement(TerminalDataPayload(sessionId, "input", data))),
            ).getOrThrow()
        }

    suspend fun listRemoteCameras(deviceId: String): Result<List<com.colink.android.network.message.CameraEntry>> = runCatching {
        requireRemoteCameraSupport(deviceId)
        val requestId = UUID.randomUUID().toString()
        val pending = CompletableDeferred<List<com.colink.android.network.message.CameraEntry>>()
        pendingCameraLists[requestId] = pending
        try {
            val messageType = if (supportsCameraV2(deviceId)) CAMERA_V2_LIST_TYPE else CAMERA_LIST_TYPE
            sendBusinessMessage(deviceId, BusinessEnvelope(messageType, json.encodeToJsonElement(CameraListPayload())), envelopeId = requestId).getOrThrow()
            withTimeoutOrNull(CAMERA_LIST_TIMEOUT_MILLIS) { pending.await() }
                ?: throw RemoteCameraTimeoutException("Remote camera list timed out")
        } finally { pendingCameraLists.remove(requestId, pending) }
    }

    suspend fun openRemoteCamera(
        deviceId: String,
        cameraId: String,
        sessionId: String = UUID.randomUUID().toString(),
        width: Int = 0,
        height: Int = 0,
        fps: Int = 0,
    ): Result<String> = runCatching {
        requireRemoteCameraSupport(deviceId)
        val requestId = UUID.randomUUID().toString()
        val v2 = supportsCameraV2(deviceId)
        if (v2) require(width > 0 && height > 0 && fps > 0) { "Camera v2 requires a promised mode" }
        activeCameraSessions[sessionId] = deviceId
        if (v2) activeCameraV2Sessions.add(sessionId)
        cameraOpenRequestIds[sessionId] = requestId
        val lanAvailable = hasLanPeer(deviceId)
        val preferredWidth = if (lanAvailable) 960 else 640
        val preferredHeight = if (lanAvailable) 540 else 360
        val preferredFps = if (lanAvailable) 15 else 8
        CoLinkLog.i(
            "Camera",
            "viewer open requested session=${CoLinkLog.shortId(sessionId)} device=${CoLinkLog.shortId(deviceId)} " +
                "camera=$cameraId codecs=h264,webp,jpeg preferred=${preferredWidth}x$preferredHeight@$preferredFps lan=$lanAvailable",
        )
        val openMessage = if (v2) {
            BusinessEnvelope(
                CAMERA_V2_OPEN_TYPE,
                json.encodeToJsonElement(
                    CameraV2OpenPayload(
                        sessionId,
                        cameraId,
                        listOf("h264", "webp", "jpeg"),
                        width,
                        height,
                        fps,
                    ),
                ),
            )
        } else {
            BusinessEnvelope(
                CAMERA_OPEN_TYPE,
                json.encodeToJsonElement(
                    CameraOpenPayload(
                        sessionId,
                        cameraId,
                        listOf("h264", "webp", "jpeg"),
                        preferredWidth,
                        preferredHeight,
                        preferredFps,
                    ),
                ),
            )
        }
        sendBusinessMessage(
            deviceId,
            openMessage,
            envelopeId = requestId,
        ).getOrElse {
            activeCameraSessions.remove(sessionId)
            activeCameraV2Sessions.remove(sessionId)
            cameraOpenRequestIds.remove(sessionId)
            throw it
        }
        sessionId
    }

    suspend fun sendCameraAlive(deviceId: String, sessionId: String): Result<Unit> = runCatching {
        check(activeCameraSessions[sessionId] == deviceId) { "Camera session is not active" }
        val messageType = if (sessionId in activeCameraV2Sessions) CAMERA_V2_ALIVE_TYPE else CAMERA_ALIVE_TYPE
        sendBusinessMessage(deviceId, BusinessEnvelope(messageType, json.encodeToJsonElement(CameraAlivePayload(sessionId)))).getOrThrow()
    }

    suspend fun closeRemoteCamera(deviceId: String, sessionId: String): Result<Unit> = runCatching {
        if (activeCameraSessions.remove(sessionId, deviceId)) {
            val v2 = activeCameraV2Sessions.remove(sessionId)
            cameraOpenRequestIds.remove(sessionId)
            activeCameraCodecs.remove(sessionId)
            pendingCameraConfigs.entries.removeIf { (_, pending) ->
                (pending.sessionId == sessionId).also { if (it) pending.result.cancel() }
            }
            lanWebSocketClient.disconnectCamera(sessionId)
            val messageType = if (v2) CAMERA_V2_CLOSE_TYPE else CAMERA_CLOSE_TYPE
            sendBusinessMessage(deviceId, BusinessEnvelope(messageType, json.encodeToJsonElement(CameraClosePayload(sessionId)))).getOrThrow()
        }
    }

    suspend fun configureRemoteCamera(
        deviceId: String,
        sessionId: String,
        width: Int,
        height: Int,
        fps: Int,
    ): Result<CameraV2ConfigAckPayload> = runCatching {
        check(activeCameraSessions[sessionId] == deviceId && sessionId in activeCameraV2Sessions) {
            "Camera mode switching requires camera v2"
        }
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<CameraV2ConfigAckPayload>()
        val pending = PendingCameraConfigRequest(deviceId, sessionId, deferred)
        pendingCameraConfigs[requestId] = pending
        try {
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(
                    CAMERA_V2_CONFIG_TYPE,
                    json.encodeToJsonElement(CameraV2ConfigPayload(sessionId, width, height, fps)),
                ),
                envelopeId = requestId,
            ).getOrThrow()
            withTimeoutOrNull(CAMERA_CONFIG_TIMEOUT_MILLIS) { deferred.await() }
                ?: throw RemoteCameraTimeoutException("Remote camera mode request timed out")
        } finally {
            pendingCameraConfigs.remove(requestId, pending)
        }
    }

    suspend fun resizeTerminal(deviceId: String, sessionId: String, cols: Int, rows: Int): Result<Unit> =
        runCatching {
            require(cols > 0 && rows > 0) { "Terminal dimensions must be positive" }
            check(activeTerminalSessions[sessionId] == deviceId) { "Terminal session is not active" }
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(TERMINAL_RESIZE_TYPE, json.encodeToJsonElement(TerminalResizePayload(sessionId, cols, rows))),
            ).getOrThrow()
        }

    suspend fun closeTerminal(deviceId: String, sessionId: String): Result<Unit> = runCatching {
        if (activeTerminalSessions.remove(sessionId, deviceId)) {
            terminalOpenRequestIds.remove(sessionId)
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(TERMINAL_CLOSE_TYPE, json.encodeToJsonElement(TerminalClosePayload(sessionId))),
            ).getOrThrow()
        }
    }

    private fun scheduleLanAvailability(available: Boolean) {
        val generation = lanLifecycle.requestAvailability(available)
        scope.launch {
            CoLinkLog.i(
                "LAN",
                "applying LAN availability available=$available generation=$generation",
            )
            lanLifecycle.applyAvailability(generation, available)
        }
    }

    private fun startLanServices(generation: Long) {
        CoLinkLog.i("LAN", "starting LAN services generation=$generation")
        val port = lanWebSocketServer.start(lanListener) ?: return
        scope.launch {
            val identity = deviceRepository.localDeviceIdentity() ?: run {
                CoLinkLog.w("LAN", "LAN discovery skipped because local identity is missing")
                return@launch
            }
            lanLifecycle.runIfCurrent(generation) {
                swimMembership.ensureLocalStarted(identity.deviceId)
                startLanDiscovery(identity, port)
            }
        }
        startSwimLoops()
    }

    fun restartLanAfterKeyRotation() {
        lanLifecycle.restartIfDesired()
    }

    private fun stopLanServices() {
        CoLinkLog.i("LAN", "stopping LAN services")
        highPrioritySwimRefresh.set(false)
        swimJob?.cancel()
        swimJob = null
        suspectJob?.cancel()
        suspectJob = null
        lanWebSocketClient.disconnectAll()
        lanWebSocketServer.stop()
        nsdDiscovery.stop()
        lanRuntimeState.clear()
        discoveryRefreshAt.clear()
        peersMissingMdnsEndpoint.clear()
        swimMembership.clear()
        synchronized(swimLock) {
            probeQueue.clear()
            probeRoundCandidates = emptyList()
        }
    }

    suspend fun refreshLanForDeviceList() {
        val mdnsRefresh = nsdDiscovery.refreshDiscovery()
        coroutineScope {
            val mdnsTask = async { mdnsRefresh?.await() }
            val swimTask = async { refreshSwimForDeviceList() }
            mdnsTask.await()
            swimTask.await()
        }
    }

    private suspend fun refreshSwimForDeviceList() {
        swimProbeMutex.withLock {
            highPrioritySwimRefresh.set(true)
            try {
                val identity = deviceRepository.localDeviceIdentity() ?: return
                val targets = lanRuntimeState.peers.value
                    .asSequence()
                    .filter { (_, peer) -> peer.isReachable }
                    .map { (deviceId, _) -> deviceId }
                    .toList()
                coroutineScope {
                    targets.map { target ->
                        async { probeMember(identity, target) }
                    }.awaitAll()
                }
            } finally {
                highPrioritySwimRefresh.set(false)
            }
        }
    }

    suspend fun sendText(targetDeviceId: String, text: String): Result<Unit> =
        runCatching {
            val trimmed = text.trim()
            require(trimmed.isNotEmpty()) { "message is empty" }
            require(trimmed.length <= MAX_TEXT_LENGTH) { "message is too long" }

            val messageId = UUID.randomUUID().toString()
            val payload = TextMessagePayload(messageId = messageId, text = trimmed)
            val business = BusinessEnvelope(
                type = TEXT_MESSAGE_TYPE,
                payload = json.encodeToJsonElement(payload),
            )

            // Persist the first state before routing so the timeline immediately reflects the attempt.
            messageRepository.saveTextMessage(
                messageId = messageId,
                deviceId = targetDeviceId,
                direction = MessageDirection.Outgoing,
                text = trimmed,
                route = "sending",
                deliveryStatus = MessageDeliveryStatus.Sending,
            )

            val routeResult = runCatching {
                sendBusinessMessage(targetDeviceId, business).getOrThrow()
            }

            val finalRoute = if (routeResult.isSuccess) routeResult.getOrThrow() else "failed"
            val deliveryStatus = if (routeResult.isSuccess) {
                if (peerCannotSendTextMessageReceipt(targetDeviceId)) {
                    MessageDeliveryStatus.ReceiptReceived
                } else {
                    MessageDeliveryStatus.Sent
                }
            } else {
                MessageDeliveryStatus.Sending
            }
            messageRepository.updateOutgoingTextMessageDelivery(
                messageId = messageId,
                deviceId = targetDeviceId,
                route = finalRoute,
                deliveryStatus = deliveryStatus,
            )

            routeResult.getOrThrow()
            Unit
        }

    private suspend fun sendViaLan(
        targetDeviceId: String,
        business: BusinessEnvelope,
        correlationId: String? = null,
        envelopeId: String? = null,
    ): Result<String> =
        runCatching {
            if (isSystemControlCommand(business) && hasLanPeer(targetDeviceId)) {
                requireSystemControlSupport(targetDeviceId, business)
            }
            if (isSystemControlQuery(business) && hasLanPeer(targetDeviceId)) {
                requireSystemControlQuerySupport(targetDeviceId)
            }
            if (trySendViaExistingLan(targetDeviceId, business, correlationId, envelopeId)) {
                return@runCatching "lan"
            }

            val pending = PendingLanSend(
                message = business,
                correlationId = correlationId,
                envelopeId = envelopeId,
                result = CompletableDeferred<Result<Unit>>(),
            )
            val shouldConnect = synchronized(lanPeerLock) {
                pendingLanSends.getOrPut(targetDeviceId) { ArrayDeque() }.addLast(pending)
                lanConnectingPeers.add(targetDeviceId)
            }

            flushPendingLanSends(targetDeviceId)
            if (pending.result.isCompleted) {
                pending.result.await().getOrThrow()
                return@runCatching "lan"
            }

            if (shouldConnect) {
                startOnDemandLanPeerConnection(targetDeviceId)
                    .onFailure { error ->
                        failPendingLanSends(targetDeviceId, error.message ?: "LAN peer connection failed")
                    }
            }

            val result = withTimeoutOrNull(LAN_SEND_TIMEOUT_MILLIS) {
                pending.result.await()
            } ?: run {
                removePendingLanSend(targetDeviceId, pending)
                error("LAN peer connection timed out")
            }
            result.getOrThrow()
            "lan"
        }

    private fun sendViaCloud(
        targetDeviceId: String,
        business: BusinessEnvelope,
        correlationId: String? = null,
        envelopeId: String? = null,
    ): Result<String> =
        runCatching {
            check(_cloudState.value.connected) { "cloud connection is not ready" }
            if (isSystemControlCommand(business)) {
                requireSystemControlSupport(targetDeviceId, business)
            }
            if (isSystemControlQuery(business)) {
                requireSystemControlQuerySupport(targetDeviceId)
            }
            ensureCloudBusinessCompatible(targetDeviceId)
            val envelope = CloudClientEnvelope(
                id = envelopeId ?: UUID.randomUUID().toString(),
                type = "relay",
                to = targetDeviceId,
                correlationId = correlationId,
                payload = json.encodeToJsonElement(business),
            )

            check(cloudWebSocketClient.send(envelope)) { "cloud connection is not ready" }
            "cloud"
        }

    private suspend fun trySendViaExistingLan(
        targetDeviceId: String,
        business: BusinessEnvelope,
        correlationId: String? = null,
        envelopeId: String? = null,
    ): Boolean {
        check(developerFaultManager?.failSend(true, business.type) != true) { "LAN peer connection failed" }
        if (lanWebSocketServer.send(targetDeviceId, business, correlationId, envelopeId)) {
            return true
        }
        return lanWebSocketClient.send(targetDeviceId, business, correlationId, envelopeId)
    }

    private fun hasLanPeer(deviceId: String): Boolean =
        lanWebSocketServer.hasPeer(deviceId) || lanWebSocketClient.hasPeer(deviceId)

    private fun supportsPeerSysInfo(deviceId: String): Boolean {
        val peerVersion = peerBusinessVersion(deviceId)
            ?: return false
        return supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 1)
    }

    fun systemControlSupport(deviceId: String): SystemControlSupport {
        return systemControlSupport(deviceId, SystemControlAction.Sleep)
    }

    fun mediaControlSupport(deviceId: String): SystemControlSupport {
        return systemControlSupport(deviceId, SystemControlAction.Play)
    }

    fun wakeOnLanSupport(deviceId: String): SystemControlSupport {
        return systemControlSupport(deviceId, SystemControlAction.WakeOnLan)
    }

    fun delayedPowerControlSupport(deviceId: String): SystemControlSupport {
        return systemControlSupport(deviceId, SystemControlAction.CancelPower)
    }

    fun displayControlSupport(deviceId: String): SystemControlSupport {
        return systemControlSupport(deviceId, SystemControlAction.DisplayOff)
    }

    fun remoteCameraSupport(deviceId: String): RemoteCameraSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return RemoteCameraSupport.UNKNOWN
        return if (supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 10)) {
            RemoteCameraSupport.SUPPORTED
        } else {
            RemoteCameraSupport.TOO_OLD
        }
    }

    private fun supportsCameraV2(deviceId: String): Boolean =
        peerBusinessVersion(deviceId)?.let {
            supportsBusinessProtocolAtLeast(it, major = 1, minor = 18)
        } == true

    fun cameraTransportHint(deviceId: String): String =
        if (hasLanPeer(deviceId)) "lan" else "relay"

    fun terminalSupport(deviceId: String): SystemControlSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return SystemControlSupport.UNKNOWN
        return if (supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 9)) {
            SystemControlSupport.SUPPORTED
        } else {
            SystemControlSupport.TOO_OLD
        }
    }

    fun systemControlQuerySupport(deviceId: String): SystemControlSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return SystemControlSupport.UNKNOWN
        return if (supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 7)) {
            SystemControlSupport.SUPPORTED
        } else {
            SystemControlSupport.TOO_OLD
        }
    }

    fun pendingPowerQuerySupport(deviceId: String): SystemControlSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return SystemControlSupport.UNKNOWN
        return if (supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 12)) {
            SystemControlSupport.SUPPORTED
        } else {
            SystemControlSupport.TOO_OLD
        }
    }

    private fun systemControlQueryFields(deviceId: String): List<String> =
        if (pendingPowerQuerySupport(deviceId) == SystemControlSupport.SUPPORTED) {
            SYSTEM_CONTROL_QUERY_FIELDS + PENDING_POWER_QUERY_FIELD
        } else {
            SYSTEM_CONTROL_QUERY_FIELDS
        }

    private fun systemControlSupport(
        deviceId: String,
        action: SystemControlAction,
        delay: Int? = null,
    ): SystemControlSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return SystemControlSupport.UNKNOWN
        return if (
            supportsBusinessProtocolAtLeast(
                peerVersion,
                major = 1,
                minor = action.minimumBusinessProtocolMinor(delay),
            )
        ) {
            SystemControlSupport.SUPPORTED
        } else {
            SystemControlSupport.TOO_OLD
        }
    }

    private fun requireSystemControlSupport(
        deviceId: String,
        message: BusinessEnvelope,
    ) {
        val payload = systemControlPayload(message) ?: return
        val action = SystemControlAction.fromWireValue(payload.action) ?: return
        if (systemControlSupport(deviceId, action, payload.delay) != SystemControlSupport.SUPPORTED) {
            throw SystemControlUnsupportedException()
        }
    }

    private fun requireRemoteCameraSupport(deviceId: String) {
        if (remoteCameraSupport(deviceId) != RemoteCameraSupport.SUPPORTED) {
            throw RemoteCameraUnsupportedException()
        }
    }

    private fun requireSystemControlQuerySupport(deviceId: String) {
        if (systemControlQuerySupport(deviceId) == SystemControlSupport.TOO_OLD) {
            throw SystemControlQueryUnsupportedException()
        }
    }

    private fun fileChecksumAllowedForPeer(checksum: String, deviceId: String): Boolean {
        val algorithm = checksum.substringBefore(':', missingDelimiterValue = "").lowercase()
        return algorithm != "none" || peerBusinessVersion(deviceId)
            ?.let { supportsBusinessProtocolAtLeast(it, major = 1, minor = 3) } == true
    }

    fun fileChecksumAlgorithmFor(deviceId: String): String =
        selectFileChecksumAlgorithm(peerBusinessVersion(deviceId))

    private fun fileTransferProtocolFor(deviceId: String): FileTransferProtocol =
        if (
            peerBusinessVersion(deviceId)
                ?.let { supportsBusinessProtocolAtLeast(it, major = 1, minor = 15) } == true
        ) {
            FileTransferProtocol.V3
        } else {
            FileTransferProtocol.V2
        }

    private fun peerBusinessVersion(deviceId: String): String? =
        lanWebSocketServer.peerBusinessVersion(deviceId)
            ?: lanWebSocketClient.peerBusinessVersion(deviceId)
            ?: cloudBusinessVersions[deviceId]
            ?: peerProtocolVersions.value[deviceId]?.businessVersion

    private fun peerCannotSendTextMessageReceipt(deviceId: String): Boolean =
        peerBusinessVersion(deviceId)
            ?.let { !supportsBusinessProtocolAtLeast(it, major = 1, minor = 14) }
            ?: false

    fun requestPeerProtocolVersions(deviceId: String) {
        rememberPeerProtocolVersions(
            deviceId = deviceId,
            businessVersion = cloudBusinessVersions[deviceId],
        )
        val versions = peerProtocolVersions.value[deviceId]
        if (versions?.p2pVersion != null && versions.businessVersion != null) {
            return
        }
        scope.launch {
            if (hasLanPeer(deviceId)) {
                return@launch
            }
            startOnDemandLanPeerConnection(deviceId)
                .onFailure { error ->
                    CoLinkLog.d(
                        "LAN",
                        "protocol version handshake was not started device=${CoLinkLog.shortId(deviceId)} reason=${error.message}",
                    )
                }
        }
    }

    private fun rememberPeerProtocolVersions(
        deviceId: String,
        p2pVersion: String? = null,
        businessVersion: String? = null,
    ) {
        val normalizedP2pVersion = p2pVersion?.trim()?.takeIf(String::isNotEmpty)
        val normalizedBusinessVersion = businessVersion?.trim()?.takeIf(String::isNotEmpty)
        if (deviceId.isBlank() || (normalizedP2pVersion == null && normalizedBusinessVersion == null)) {
            return
        }
        _peerProtocolVersions.update { versions ->
            val current = versions[deviceId] ?: PeerProtocolVersions()
            val updated = current.copy(
                p2pVersion = current.p2pVersion ?: normalizedP2pVersion,
                businessVersion = current.businessVersion ?: normalizedBusinessVersion,
            )
            if (updated == current) versions else versions + (deviceId to updated)
        }
        if (normalizedBusinessVersion != null && peerCannotSendTextMessageReceipt(deviceId)) {
            scope.launch {
                messageRepository.markSentOutgoingTextMessagesReceiptReceived(deviceId)
            }
        }
    }

    private suspend fun startOnDemandLanPeerConnection(deviceId: String): Result<Unit> =
        runCatching {
            if (hasLanPeer(deviceId)) {
                synchronized(lanPeerLock) {
                    lanConnectingPeers.remove(deviceId)
                }
                flushPendingLanSends(deviceId)
                return@runCatching
            }
            val identity = deviceRepository.localDeviceIdentity()
                ?: error("current device is not registered")
            val endpoint = lanRuntimeState.endpoint(deviceId)
                ?: error("LAN peer is not available")
            if (swimMembership.memberState(deviceId) != MemberState.Alive) {
                error("LAN peer is not available")
            }
            if (!lanTrustStore.isTrusted(deviceId)) {
                error("LAN peer is not trusted")
            }
            lanWebSocketClient.connect(
                identity = identity,
                deviceId = deviceId,
                ip = endpoint.ip,
                port = endpoint.port,
                allowPairing = false,
                listener = lanClientListener,
            )
        }

    private suspend fun handleLanPeerConnected(deviceId: String) {
        synchronized(lanPeerLock) {
            lanConnectingPeers.remove(deviceId)
            devicePageLanConnections.remove(deviceId)
        }
        val identity = deviceRepository.localDeviceIdentity()
        if (identity != null && lanWebSocketClient.hasPeer(deviceId) && lanWebSocketServer.hasPeer(deviceId)) {
            if (shouldInitiate(identity.deviceId, deviceId)) {
                CoLinkLog.d("LAN", "closing duplicate inbound peer device=${CoLinkLog.shortId(deviceId)}")
                lanWebSocketServer.disconnect(deviceId)
            } else {
                CoLinkLog.d("LAN", "closing duplicate outbound peer device=${CoLinkLog.shortId(deviceId)}")
                lanWebSocketClient.disconnect(deviceId)
            }
        }
        flushPendingLanSends(deviceId)
        retryFileV3TerminalControls("lan", deviceId)
        deviceRepository.listLocalDevices()
    }

    private suspend fun handleLanPeerDisconnected(deviceId: String) {
        val wasConnecting = synchronized(lanPeerLock) {
            devicePageLanConnections.remove(deviceId)
            lanConnectingPeers.remove(deviceId)
        }
        if (wasConnecting && !hasLanPeer(deviceId)) {
            failPendingLanSends(deviceId, "LAN peer disconnected")
            return
        }
        if (!hasLanPeer(deviceId)) {
            pendingFilesystemUploads.entries.removeIf { it.value.deviceId == deviceId }
            closeCameraSessionsForDevice(deviceId)
        }
        flushPendingLanSends(deviceId)
    }

    private suspend fun closeCameraSessionsForDevice(deviceId: String) {
        activeCameraSessions.entries
            .filter { it.value == deviceId }
            .map { it.key }
            .forEach { sessionId ->
                if (activeCameraSessions.remove(sessionId, deviceId)) {
                    activeCameraCodecs.remove(sessionId)
                    activeCameraV2Sessions.remove(sessionId)
                    cameraOpenRequestIds.remove(sessionId)
                    pendingCameraConfigs.entries.removeIf { (_, pending) ->
                        (pending.sessionId == sessionId).also { if (it) pending.result.cancel() }
                    }
                    lanWebSocketClient.disconnectCamera(sessionId)
                    cameraEventChannel.trySend(
                        CameraEvent.Closed(
                            sessionId,
                            "Camera device disconnected",
                            "colink:camera.device_lost.v1",
                        ),
                    )
                }
            }
        cameraHostDevices.entries
            .filter { it.value == deviceId }
            .map { it.key }
            .forEach { sessionId ->
                cameraHostDevices.remove(sessionId)
                cameraHostTransports.remove(sessionId)
                cameraHostV2Sessions.remove(sessionId)
                lanWebSocketServer.unregisterCamera(sessionId)
            }
        cameraStreamHost.closeForDevice(deviceId)
    }

    private suspend fun flushPendingLanSends(deviceId: String) {
        if (!hasLanPeer(deviceId)) {
            return
        }
        while (true) {
            val pending = synchronized(lanPeerLock) {
                val queue = pendingLanSends[deviceId] ?: return@synchronized null
                if (queue.isEmpty()) {
                    pendingLanSends.remove(deviceId)
                    null
                } else {
                    queue.removeFirst().also {
                        if (queue.isEmpty()) {
                            pendingLanSends.remove(deviceId)
                        }
                    }
                }
            } ?: return

            if (
                isSystemControlCommand(pending.message) &&
                !supportsSystemControlMessage(deviceId, pending.message)
            ) {
                pending.result.complete(Result.failure(SystemControlUnsupportedException()))
            } else if (
                isSystemControlQuery(pending.message) &&
                !supportsSystemControlQueryMessage(deviceId)
            ) {
                pending.result.complete(Result.failure(SystemControlQueryUnsupportedException()))
            } else if (
                isFilesystemRequest(pending.message) &&
                remoteFilesystemSupport(deviceId) == RemoteFilesystemSupport.TOO_OLD
            ) {
                pending.result.complete(Result.failure(RemoteFilesystemUnsupportedException()))
            } else if (trySendViaExistingLan(
                    deviceId,
                    pending.message,
                    pending.correlationId,
                    pending.envelopeId,
                )
            ) {
                pending.result.complete(Result.success(Unit))
            } else {
                pending.result.complete(Result.failure(IllegalStateException("LAN peer is unavailable")))
            }
        }
    }

    private fun removePendingLanSend(deviceId: String, pending: PendingLanSend) {
        synchronized(lanPeerLock) {
            val queue = pendingLanSends[deviceId] ?: return@synchronized
            queue.remove(pending)
            if (queue.isEmpty()) {
                pendingLanSends.remove(deviceId)
                lanConnectingPeers.remove(deviceId)
            }
        }
    }

    private fun failPendingLanSends(reason: String) {
        val pending = synchronized(lanPeerLock) {
            lanConnectingPeers.clear()
            devicePageLanConnections.clear()
            pendingLanSends.values.flatMap { it.toList() }.also {
                pendingLanSends.clear()
            }
        }
        pending.forEach {
            it.result.complete(Result.failure(IllegalStateException(reason)))
        }
    }

    private fun failPendingLanSends(deviceId: String, reason: String) {
        val pending = synchronized(lanPeerLock) {
            lanConnectingPeers.remove(deviceId)
            devicePageLanConnections.remove(deviceId)
            pendingLanSends.remove(deviceId)?.toList() ?: emptyList()
        }
        pending.forEach {
            it.result.complete(Result.failure(IllegalStateException(reason)))
        }
    }

    private suspend fun saveInboundBusinessMessage(
        fromDeviceId: String,
        envelopeId: String?,
        correlationId: String?,
        business: BusinessEnvelope,
        route: String,
    ) {
        if (trafficMonitor.isRecording()) {
            val body = business.payload.toString()
            trafficMonitor.recordMessage(
                direction = "in",
                peerDeviceId = fromDeviceId,
                route = if (route == "cloud") "relay" else route,
                kind = business.type,
                sizeBytes = body.encodeToByteArray().size.toLong(),
                status = "ok",
                durationMs = 0,
                correlationId = correlationId,
                body = body,
            )
        }
        if (isFileV4Control(business.type)) {
            fileV4Coordinator.handle(fromDeviceId, correlationId, business)
            return
        }
        when (business.type) {
            TEXT_MESSAGE_TYPE -> saveInboundTextMessage(fromDeviceId, business, route)
            TEXT_MESSAGE_RECEIPT_TYPE -> handleTextMessageReceipt(fromDeviceId, business, route)
            FILE_OFFER_TYPE -> handleFileOffer(fromDeviceId, envelopeId, correlationId, business, route, FileTransferProtocol.V2)
            FILE_V3_OFFER_TYPE -> {
                val payload = runCatching {
                    json.decodeFromJsonElement(FileV3OfferPayload.serializer(), business.payload)
                }.getOrNull() ?: return
                if (payload.fileSize < 0 || !payload.sessionId.isV4SessionId()) {
                    return
                }
                handleFileOffer(
                    fromDeviceId,
                    envelopeId,
                    correlationId,
                    BusinessEnvelope(
                        type = FILE_V3_OFFER_TYPE,
                        payload = json.encodeToJsonElement(
                            FileOfferPayload(
                                sessionId = payload.sessionId,
                                fileName = payload.fileName,
                                fileSize = payload.fileSize,
                                totalChunks = 0,
                                chunkSize = FILE_CHUNK_SIZE,
                                checksum = payload.checksum,
                            ),
                        ),
                    ),
                    route,
                    FileTransferProtocol.V3,
                )
            }
            FILE_ACCEPT_TYPE -> handleFileAccept(fromDeviceId, business)
            FILE_V3_ACCEPT_TYPE -> handleFileV3Accept(fromDeviceId, business, route)
            FILE_READY_TYPE -> handleFileReady(fromDeviceId, business)
            FILE_V3_READY_TYPE -> handleFileV3Ready(fromDeviceId, business, route)
            FILE_CHUNK_TYPE -> handleFileChunk(fromDeviceId, business, route, FileTransferProtocol.V2)
            FILE_V3_CHUNK_TYPE -> handleFileChunk(fromDeviceId, business, route, FileTransferProtocol.V3)
            FILE_ACK_TYPE -> handleFileAck(fromDeviceId, business, route, FileTransferProtocol.V2)
            FILE_V3_ACK_TYPE -> handleFileAck(fromDeviceId, business, route, FileTransferProtocol.V3)
            FILE_RETRANSMIT_TYPE -> handleFileRetransmit(fromDeviceId, business, route, lan = false, FileTransferProtocol.V2)
            FILE_V3_RETRANSMIT_TYPE -> handleFileRetransmit(fromDeviceId, business, route, lan = false, FileTransferProtocol.V3)
            FILE_REJECT_TYPE -> handleFileReject(fromDeviceId, business, route, FileTransferProtocol.V2)
            FILE_V3_REJECT_TYPE -> handleFileReject(fromDeviceId, business, route, FileTransferProtocol.V3)
            FILE_CANCEL_TYPE -> handleFileCancel(fromDeviceId, business, route, FileTransferProtocol.V2)
            FILE_V3_CANCEL_TYPE -> handleFileCancel(fromDeviceId, business, route, FileTransferProtocol.V3)
            FILE_DONE_TYPE -> handleFileDone(fromDeviceId, business, route, FileTransferProtocol.V2)
            FILE_V3_DONE_TYPE -> handleFileDone(fromDeviceId, business, route, FileTransferProtocol.V3)
            FILE_V3_FINISH_TYPE -> handleFileV3Finish(fromDeviceId, business, route)
            MUSIC_TRACK_TYPE -> runCatching {
                json.decodeFromJsonElement(MusicTrackPayload.serializer(), business.payload)
            }.getOrNull()?.let { musicSyncManager.acceptTrack(fromDeviceId, it) }
            MUSIC_LYRIC_TYPE -> runCatching {
                json.decodeFromJsonElement(MusicLyricPayload.serializer(), business.payload)
            }.getOrNull()?.let { musicSyncManager.acceptLyric(fromDeviceId, it) }
            MUSIC_PROGRESS_TYPE -> runCatching {
                json.decodeFromJsonElement(MusicProgressPayload.serializer(), business.payload)
            }.getOrNull()?.let { musicSyncManager.acceptProgress(fromDeviceId, it) }
            SYSINFO_STATS_TYPE -> runCatching {
                json.decodeFromJsonElement(SysInfoStatsPayload.serializer(), business.payload)
            }.getOrNull()?.let { sysInfoSyncManager.acceptStats(fromDeviceId, it) }
            SYSTEM_CONTROL_COMMAND_TYPE ->
                handleSystemControlCommand(fromDeviceId, envelopeId, route, business)
            SYSTEM_CONTROL_ACK_TYPE -> Unit
            SYSTEM_CONTROL_RESULT_TYPE, SYSTEM_CONTROL_ERROR_TYPE ->
                completeSystemControlQuery(fromDeviceId, correlationId, business)
            TERMINAL_OPEN_TYPE -> rejectTerminalOpen(fromDeviceId, envelopeId, business)
            TERMINAL_OPEN_ACK_TYPE -> handleTerminalOpenAck(fromDeviceId, correlationId, business)
            TERMINAL_DATA_TYPE -> handleTerminalData(fromDeviceId, business)
            TERMINAL_CLOSE_TYPE -> handleTerminalClose(fromDeviceId, business)
            CAMERA_LIST_TYPE -> handleCameraList(fromDeviceId, envelopeId, business)
            CAMERA_OPEN_TYPE -> handleCameraOpen(fromDeviceId, envelopeId, business)
            CAMERA_READY_TYPE -> handleCameraReady(fromDeviceId, business)
            CAMERA_ALIVE_TYPE -> handleCameraAlive(fromDeviceId, business)
            CAMERA_CLOSE_TYPE -> handleCameraClose(fromDeviceId, business)
            CAMERA_CONFIG_TYPE -> handleCameraConfig(fromDeviceId, envelopeId, business)
            CAMERA_LIST_RESULT_TYPE -> handleCameraListResult(fromDeviceId, correlationId, business)
            CAMERA_OPEN_ACK_TYPE -> handleCameraOpenAck(fromDeviceId, correlationId, business)
            CAMERA_FRAME_TYPE -> handleCameraFrame(fromDeviceId, business, v2 = false)
            CAMERA_V2_LIST_TYPE -> handleCameraListV2(fromDeviceId, envelopeId, business)
            CAMERA_V2_OPEN_TYPE -> handleCameraOpenV2(fromDeviceId, envelopeId, business)
            CAMERA_V2_READY_TYPE -> handleCameraReady(fromDeviceId, business, v2 = true)
            CAMERA_V2_ALIVE_TYPE -> handleCameraAlive(fromDeviceId, business, v2 = true)
            CAMERA_V2_CLOSE_TYPE -> handleCameraClose(fromDeviceId, business, v2 = true)
            CAMERA_V2_CONFIG_TYPE -> handleCameraConfigV2(fromDeviceId, envelopeId, business)
            CAMERA_V2_LIST_RESULT_TYPE -> handleCameraListResult(fromDeviceId, correlationId, business)
            CAMERA_V2_OPEN_ACK_TYPE -> handleCameraOpenAckV2(fromDeviceId, correlationId, business)
            CAMERA_V2_CONFIG_ACK_TYPE -> handleCameraConfigAckV2(fromDeviceId, correlationId, business)
            CAMERA_V2_FRAME_TYPE -> handleCameraFrame(fromDeviceId, business, v2 = true)
            FS_ROOTS_TYPE, FS_LIST_TYPE, FS_STAT_TYPE, FS_DOWNLOAD_TYPE, FS_UPLOAD_TYPE ->
                handleFilesystemRequest(fromDeviceId, envelopeId, business)
            FS_ROOTS_RESULT_TYPE, FS_LIST_RESULT_TYPE, FS_STAT_RESULT_TYPE, FS_UPLOAD_READY_TYPE ->
                completeFilesystemRequest(fromDeviceId, correlationId, business)
            FS_ERROR_TYPE -> {
                completeFilesystemRequest(fromDeviceId, correlationId, business)
                completeFilesystemDownloadError(fromDeviceId, correlationId, business)
            }
        }
    }

    fun remoteFilesystemSupport(deviceId: String): RemoteFilesystemSupport {
        val peerVersion = peerBusinessVersion(deviceId) ?: return RemoteFilesystemSupport.UNKNOWN
        return if (supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 4)) {
            RemoteFilesystemSupport.SUPPORTED
        } else {
            RemoteFilesystemSupport.TOO_OLD
        }
    }

    suspend fun listRemoteFilesystemRoots(deviceId: String): Result<FsRootsResultPayload> =
        runCatching {
            requireRemoteFilesystemSupport(deviceId)
            val response = requestFilesystem(
                deviceId = deviceId,
                request = BusinessEnvelope(
                    type = FS_ROOTS_TYPE,
                    payload = json.encodeToJsonElement(FsRootsPayload),
                ),
                expectedResponseType = FS_ROOTS_RESULT_TYPE,
            ).getOrThrow()
            json.decodeFromJsonElement(FsRootsResultPayload.serializer(), response.payload)
        }

    suspend fun listRemoteFilesystem(
        deviceId: String,
        path: String,
        offset: Long = 0L,
    ): Result<FsListResultPayload> =
        runCatching {
            requireRemoteFilesystemSupport(deviceId)
            val response = requestFilesystem(
                deviceId = deviceId,
                request = BusinessEnvelope(
                    type = FS_LIST_TYPE,
                    payload = json.encodeToJsonElement(
                        FsListPayload(
                            path = path,
                            offset = offset,
                        ),
                    ),
                ),
                expectedResponseType = FS_LIST_RESULT_TYPE,
            ).getOrThrow()
            json.decodeFromJsonElement(FsListResultPayload.serializer(), response.payload)
        }

    suspend fun downloadRemoteFilesystemFile(deviceId: String, path: String, expectedKind: String = "file"): Result<Unit> {
        if (remoteFilesystemSupport(deviceId) == RemoteFilesystemSupport.TOO_OLD) {
            return Result.failure(IllegalStateException("Remote device does not support filesystem browsing"))
        }
        val requestId = UUID.randomUUID().toString()
        val download = RemoteFilesystemDownload(
            requestId = requestId,
            deviceId = deviceId,
            remotePath = path,
            expectedKind = expectedKind,
            requestedAt = System.currentTimeMillis(),
        )
        pendingFilesystemDownloads[requestId] = download
        rememberRemoteFilesystemDownload(download)
        val sent = sendBusinessMessage(
            targetDeviceId = deviceId,
            business = BusinessEnvelope(
                type = FS_DOWNLOAD_TYPE,
                payload = json.encodeToJsonElement(FsDownloadPayload(path)),
            ),
            envelopeId = requestId,
        ).map { Unit }
        if (sent.isFailure) {
            pendingFilesystemDownloads.remove(requestId, download)
            removeRemoteFilesystemDownload(requestId)
            return sent
        }
        scope.launch {
            delay(FILE_OFFER_TIMEOUT_MILLIS)
            if (pendingFilesystemDownloads.remove(requestId, download)) {
                updateRemoteFilesystemDownload(requestId) {
                    it.copy(error = "Remote device did not start the download")
                }
            }
        }
        return sent
    }

    suspend fun uploadRemoteFilesystemFile(
        contentResolver: ContentResolver,
        deviceId: String,
        path: String,
        uri: Uri,
    ): Result<Unit> {
        try {
            requireRemoteFilesystemUploadSupport(deviceId)
        } catch (error: Throwable) {
            return Result.failure(error)
        }
        val requestId = UUID.randomUUID().toString()
        rememberRemoteFilesystemUpload(
            RemoteFilesystemUpload(
                requestId = requestId,
                deviceId = deviceId,
                remotePath = path,
                requestedAt = System.currentTimeMillis(),
            ),
        )
        return runCatching {
            val (_, response) = requestFilesystemWithId(
                deviceId = deviceId,
                request = BusinessEnvelope(
                    type = FS_UPLOAD_TYPE,
                    payload = json.encodeToJsonElement(FsUploadPayload(path, kind = "file")),
                ),
                expectedResponseType = FS_UPLOAD_READY_TYPE,
                timeoutMillis = FILESYSTEM_UPLOAD_READY_TIMEOUT_MILLIS,
                requestId = requestId,
            ).getOrThrow()
            check(response.type == FS_UPLOAD_READY_TYPE) { "Remote device did not authorize the upload" }

            if (useFileV4OrThrow(deviceId)) {
                val sessionId = fileV4Coordinator.offerUris(deviceId, listOf(uri), correlationId = requestId).getOrThrow()
                updateRemoteFilesystemUpload(requestId) { it.copy(sessionId = sessionId) }
            } else {
                val prepared = beginOutgoingTransfer(contentResolver, deviceId, uri).getOrThrow()
                updateRemoteFilesystemUpload(requestId) { it.copy(sessionId = prepared.sessionId) }
                val offer = try {
                    buildFileOffer(contentResolver, uri, prepared.algorithm, prepared.sessionId)
                } catch (error: Throwable) {
                    failOutgoingTransfer(prepared.sessionId, error.message)
                    throw error
                }
                sendFileOffer(deviceId, offer, correlationId = requestId).getOrThrow()
            }
        }.onFailure { error ->
            updateRemoteFilesystemUpload(requestId) {
                it.copy(error = error.message ?: "Upload could not start")
            }
        }
    }

    suspend fun uploadRemoteFilesystemDirectory(
        deviceId: String,
        path: String,
        treeUri: Uri,
    ): Result<Unit> {
        try {
            requireRemoteFilesystemUploadSupport(deviceId)
            check(useFileV4OrThrow(deviceId)) { "Directory upload requires file transfer v4" }
        } catch (error: Throwable) {
            return Result.failure(error)
        }
        val requestId = UUID.randomUUID().toString()
        rememberRemoteFilesystemUpload(
            RemoteFilesystemUpload(requestId, deviceId, path, System.currentTimeMillis()),
        )
        return runCatching {
            val (_, response) = requestFilesystemWithId(
                deviceId = deviceId,
                request = BusinessEnvelope(
                    type = FS_UPLOAD_TYPE,
                    payload = json.encodeToJsonElement(FsUploadPayload(path, kind = "directory")),
                ),
                expectedResponseType = FS_UPLOAD_READY_TYPE,
                timeoutMillis = FILESYSTEM_UPLOAD_READY_TIMEOUT_MILLIS,
                requestId = requestId,
            ).getOrThrow()
            check(response.type == FS_UPLOAD_READY_TYPE) { "Remote device did not authorize the upload" }
            val sessionId = fileV4Coordinator.offerTree(deviceId, treeUri, correlationId = requestId).getOrThrow()
            updateRemoteFilesystemUpload(requestId) { it.copy(sessionId = sessionId) }
        }.onFailure { error ->
            updateRemoteFilesystemUpload(requestId) {
                it.copy(error = error.message ?: "Upload could not start")
            }
        }
    }

    private fun rememberRemoteFilesystemDownload(download: RemoteFilesystemDownload) {
        _remoteFilesystemDownloads.update { current ->
            val updated = current + (download.requestId to download)
            if (updated.size <= 100) {
                updated
            } else {
                updated.values
                    .sortedByDescending { it.requestedAt }
                    .take(100)
                    .associateBy { it.requestId }
            }
        }
    }

    private fun updateRemoteFilesystemDownload(
        requestId: String,
        transform: (RemoteFilesystemDownload) -> RemoteFilesystemDownload,
    ) {
        _remoteFilesystemDownloads.update { current ->
            current[requestId]?.let { download ->
                current + (requestId to transform(download))
            } ?: current
        }
    }

    private fun removeRemoteFilesystemDownload(requestId: String) {
        _remoteFilesystemDownloads.update { current -> current - requestId }
    }

    private fun rememberRemoteFilesystemUpload(upload: RemoteFilesystemUpload) {
        _remoteFilesystemUploads.update { current ->
            val updated = current + (upload.requestId to upload)
            if (updated.size <= 100) {
                updated
            } else {
                updated.values
                    .sortedByDescending { it.requestedAt }
                    .take(100)
                    .associateBy { it.requestId }
            }
        }
    }

    private fun updateRemoteFilesystemUpload(
        requestId: String,
        transform: (RemoteFilesystemUpload) -> RemoteFilesystemUpload,
    ) {
        _remoteFilesystemUploads.update { current ->
            current[requestId]?.let { upload ->
                current + (requestId to transform(upload))
            } ?: current
        }
    }

    private suspend fun requestFilesystem(
        deviceId: String,
        request: BusinessEnvelope,
        expectedResponseType: String,
    ): Result<BusinessEnvelope> =
        requestFilesystemWithId(deviceId, request, expectedResponseType, FILESYSTEM_REQUEST_TIMEOUT_MILLIS)
            .map { it.second }

    private suspend fun requestFilesystemWithId(
        deviceId: String,
        request: BusinessEnvelope,
        expectedResponseType: String,
        timeoutMillis: Long,
        requestId: String = UUID.randomUUID().toString(),
    ): Result<Pair<String, BusinessEnvelope>> {
        val pending = PendingFilesystemRequest(
            deviceId = deviceId,
            expectedResponseType = expectedResponseType,
            result = CompletableDeferred(),
        )
        pendingFilesystemRequests[requestId] = pending
        val sent = sendBusinessMessage(
            targetDeviceId = deviceId,
            business = request,
            envelopeId = requestId,
        )
        if (sent.isFailure) {
            pendingFilesystemRequests.remove(requestId, pending)
            return Result.failure(sent.exceptionOrNull() ?: IllegalStateException("Filesystem request failed"))
        }
        return try {
            withTimeoutOrNull(timeoutMillis) {
                pending.result.await()
            }?.map { requestId to it }
                ?: Result.failure(IllegalStateException("Remote device did not respond in time"))
        } finally {
            pendingFilesystemRequests.remove(requestId, pending)
        }
    }

    private fun requireRemoteFilesystemSupport(deviceId: String) {
        if (remoteFilesystemSupport(deviceId) == RemoteFilesystemSupport.TOO_OLD) {
            throw RemoteFilesystemUnsupportedException()
        }
    }

    private fun requireRemoteFilesystemUploadSupport(deviceId: String) {
        val peerVersion = peerBusinessVersion(deviceId)
        if (peerVersion == null || !supportsBusinessProtocolAtLeast(peerVersion, major = 1, minor = 13)) {
            throw RemoteFilesystemUploadUnsupportedException()
        }
    }

    private fun isFilesystemRequest(message: BusinessEnvelope): Boolean =
        message.type in setOf(FS_ROOTS_TYPE, FS_LIST_TYPE, FS_STAT_TYPE, FS_DOWNLOAD_TYPE, FS_UPLOAD_TYPE)

    private fun isSystemControlCommand(message: BusinessEnvelope): Boolean =
        message.type == SYSTEM_CONTROL_COMMAND_TYPE

    private fun isSystemControlQuery(message: BusinessEnvelope): Boolean =
        message.type == SYSTEM_CONTROL_QUERY_TYPE

    private fun supportsSystemControlMessage(
        deviceId: String,
        message: BusinessEnvelope,
    ): Boolean =
        systemControlPayload(message)?.let { payload ->
            SystemControlAction.fromWireValue(payload.action)?.let { action ->
                systemControlSupport(deviceId, action, payload.delay) == SystemControlSupport.SUPPORTED
            }
        } == true

    private fun supportsSystemControlQueryMessage(deviceId: String): Boolean =
        systemControlQuerySupport(deviceId) == SystemControlSupport.SUPPORTED

    private fun systemControlPayload(message: BusinessEnvelope): SystemControlCommandPayload? =
        runCatching {
            json.decodeFromJsonElement(SystemControlCommandPayload.serializer(), message.payload)
        }.getOrNull()

    private suspend fun requestSystemControlState(
        deviceId: String,
        request: BusinessEnvelope,
    ): Result<BusinessEnvelope> {
        val requestId = UUID.randomUUID().toString()
        val pending = PendingSystemControlQuery(
            deviceId = deviceId,
            result = CompletableDeferred(),
        )
        pendingSystemControlQueries[requestId] = pending
        val sent = sendBusinessMessage(
            targetDeviceId = deviceId,
            business = request,
            envelopeId = requestId,
        )
        if (sent.isFailure) {
            pendingSystemControlQueries.remove(requestId, pending)
            return Result.failure(sent.exceptionOrNull() ?: IllegalStateException("System state query failed"))
        }
        return try {
            withTimeoutOrNull(SYSTEM_CONTROL_QUERY_TIMEOUT_MILLIS) {
                pending.result.await()
            } ?: Result.failure(IllegalStateException("Remote device did not respond in time"))
        } finally {
            pendingSystemControlQueries.remove(requestId, pending)
        }
    }

    private suspend fun rejectTerminalOpen(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(TerminalOpenPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val requestId = envelopeId ?: return
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(
                TERMINAL_OPEN_ACK_TYPE,
                json.encodeToJsonElement(
                    TerminalOpenAckPayload(
                        sessionId = payload.sessionId,
                        accepted = false,
                        reason = "colink:terminal.rejected.v1",
                        message = "Android devices do not host terminal sessions",
                    ),
                ),
            ),
            correlationId = requestId,
        )
    }

    private suspend fun handleCameraList(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        if (envelopeId == null || runCatching {
                json.decodeFromJsonElement(CameraListPayload.serializer(), business.payload)
            }.isFailure) return
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(
                CAMERA_LIST_RESULT_TYPE,
                json.encodeToJsonElement(CameraListResultPayload(cameraStreamHost.list())),
            ),
            correlationId = envelopeId,
        )
    }

    private suspend fun handleCameraListV2(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        if (envelopeId == null || runCatching {
                json.decodeFromJsonElement(CameraListPayload.serializer(), business.payload)
            }.isFailure) return
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(
                CAMERA_V2_LIST_RESULT_TYPE,
                json.encodeToJsonElement(CameraListResultPayload(cameraStreamHost.listV2())),
            ),
            correlationId = envelopeId,
        )
    }

    private suspend fun handleCameraOpen(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraOpenPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val requestId = envelopeId ?: return
        var ack = cameraStreamHost.open(fromDeviceId, payload)
        if (ack.accepted) {
            cameraHostTransports[payload.sessionId] = "pending"
            cameraHostDevices[payload.sessionId] = fromDeviceId
            if (hasLanPeer(fromDeviceId) && lanWebSocketServer.isRunning()) {
                val token = UUID.randomUUID().toString().replace("-", "")
                lanWebSocketServer.registerCameraToken(payload.sessionId, token)
                ack = ack.copy(streamToken = token)
            }
            CoLinkLog.i(
                "Camera",
                "host open accepted session=${CoLinkLog.shortId(payload.sessionId)} controller=${CoLinkLog.shortId(fromDeviceId)} " +
                    "codec=${ack.negotiatedCodec} stream=${ack.width}x${ack.height}@${ack.fps} lanToken=${ack.streamToken != null}",
            )
        } else {
            CoLinkLog.w(
                "Camera",
                "host open rejected session=${CoLinkLog.shortId(payload.sessionId)} reason=${ack.reason} message=${ack.message}",
            )
        }
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(CAMERA_OPEN_ACK_TYPE, json.encodeToJsonElement(ack)),
            correlationId = requestId,
        )
    }

    private suspend fun handleCameraOpenV2(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraV2OpenPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val requestId = envelopeId ?: return
        var ack = cameraStreamHost.openV2(fromDeviceId, payload)
        if (ack.accepted) {
            cameraHostTransports[payload.sessionId] = "pending"
            cameraHostDevices[payload.sessionId] = fromDeviceId
            cameraHostV2Sessions.add(payload.sessionId)
            if (hasLanPeer(fromDeviceId) && lanWebSocketServer.isRunning()) {
                runCatching {
                    val token = generateTransferToken()
                    val fingerprint = lanWebSocketServer.registerCameraV2(payload.sessionId, token)
                    ack = ack.copy(streamToken = token, certFingerprint = fingerprint)
                }.onFailure { error ->
                    CoLinkLog.w(
                        "Camera",
                        "unable to register camera v2 data plane session=${CoLinkLog.shortId(payload.sessionId)}",
                        error,
                    )
                }
            }
        }
        val sent = sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(CAMERA_V2_OPEN_ACK_TYPE, json.encodeToJsonElement(ack)),
            correlationId = requestId,
        )
        if (sent.isFailure && ack.accepted) {
            cameraHostTransports.remove(payload.sessionId)
            cameraHostDevices.remove(payload.sessionId)
            cameraHostV2Sessions.remove(payload.sessionId)
            lanWebSocketServer.unregisterCamera(payload.sessionId)
            cameraStreamHost.close(fromDeviceId, payload.sessionId, v2 = true)
        }
    }

    private fun handleCameraReady(fromDeviceId: String, business: BusinessEnvelope, v2: Boolean = false) {
        runCatching { json.decodeFromJsonElement(CameraReadyPayload.serializer(), business.payload) }
            .getOrNull()
            ?.let { payload ->
                // Silently ignore subsequent ready messages once transport is selected.
                val current = cameraHostTransports[payload.sessionId]
                if (current == null || (payload.sessionId in cameraHostV2Sessions) != v2) return
                if (current != "pending") return

                // Protocol: accept transport:lan only after the dedicated data WebSocket is up.
                // Controllers may send ready slightly before the host coroutine records the socket;
                // queue that case and apply when onCameraConnected fires.
                if (payload.transport == "lan" && !cameraHostDataConnections.contains(payload.sessionId)) {
                    cameraPendingLanReady[payload.sessionId] = fromDeviceId to payload
                    CoLinkLog.d(
                        "Camera",
                        "queued lan ready awaiting data connection session=${CoLinkLog.shortId(payload.sessionId)}",
                    )
                    return
                }
                applyCameraReady(fromDeviceId, payload)
            }
    }

    private fun applyCameraReady(fromDeviceId: String, payload: CameraReadyPayload) {
        val current = cameraHostTransports[payload.sessionId]
        if (current != null && current != "pending") return
        cameraPendingLanReady.remove(payload.sessionId)
        cameraHostTransports[payload.sessionId] = payload.transport
        if (payload.transport == "relay") {
            scope.launch { lanWebSocketServer.unregisterCamera(payload.sessionId) }
        }
        CoLinkLog.i(
            "Camera",
            "host ready session=${CoLinkLog.shortId(payload.sessionId)} controller=${CoLinkLog.shortId(fromDeviceId)} transport=${payload.transport}",
        )
        cameraStreamHost.ready(
            fromDeviceId,
            payload,
            v2 = payload.sessionId in cameraHostV2Sessions,
        )
    }

    private fun handleCameraAlive(fromDeviceId: String, business: BusinessEnvelope, v2: Boolean = false) {
        runCatching { json.decodeFromJsonElement(CameraAlivePayload.serializer(), business.payload) }
            .getOrNull()
            ?.let { cameraStreamHost.alive(fromDeviceId, it, v2) }
    }

    private fun handleCameraClose(fromDeviceId: String, business: BusinessEnvelope, v2: Boolean = false) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraClosePayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val remoteMatches = activeCameraSessions[payload.sessionId] == fromDeviceId &&
            (payload.sessionId in activeCameraV2Sessions) == v2
        if (remoteMatches && activeCameraSessions.remove(payload.sessionId, fromDeviceId)) {
            activeCameraCodecs.remove(payload.sessionId)
            activeCameraV2Sessions.remove(payload.sessionId)
            cameraOpenRequestIds.remove(payload.sessionId)
            pendingCameraConfigs.entries.removeIf { (_, pending) ->
                (pending.sessionId == payload.sessionId).also { if (it) pending.result.cancel() }
            }
            lanWebSocketClient.disconnectCamera(payload.sessionId)
            CoLinkLog.i(
                "Camera",
                "viewer closed session=${CoLinkLog.shortId(payload.sessionId)} message=${payload.message ?: payload.reason}",
            )
            cameraEventChannel.trySend(
                CameraEvent.Closed(payload.sessionId, payload.message ?: payload.reason, payload.reason),
            )
        } else if (
            cameraHostDevices[payload.sessionId] == fromDeviceId &&
            (payload.sessionId in cameraHostV2Sessions) == v2
        ) {
            cameraHostTransports.remove(payload.sessionId)
            cameraHostDevices.remove(payload.sessionId)
            cameraHostV2Sessions.remove(payload.sessionId)
            cameraPendingLanReady.remove(payload.sessionId)
            scope.launch { lanWebSocketServer.unregisterCamera(payload.sessionId) }
            cameraStreamHost.close(fromDeviceId, payload.sessionId, v2)
        }
    }

    private fun handleCameraListResult(fromDeviceId: String, correlationId: String?, business: BusinessEnvelope) {
        val requestId = correlationId ?: return
        val payload = runCatching {
            json.decodeFromJsonElement(CameraListResultPayload.serializer(), business.payload)
        }.getOrElse {
            pendingCameraLists.remove(requestId)?.completeExceptionally(
                RemoteCameraProtocolException(message = "Camera list response was invalid"),
            )
            return
        }
        if (payload.reason != null) {
            pendingCameraLists.remove(requestId)?.completeExceptionally(
                RemoteCameraProtocolException(
                    reason = payload.reason,
                    message = payload.message ?: "Remote camera list request failed",
                ),
            )
        } else {
            pendingCameraLists.remove(requestId)?.complete(payload.cameras)
        }
    }

    private suspend fun handleCameraOpenAck(fromDeviceId: String, correlationId: String?, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraOpenAckPayload.serializer(), business.payload)
        }.getOrElse {
            failRemoteCameraOpenRequest(
                fromDeviceId,
                correlationId,
                "Camera open response was invalid",
                REASON_CAMERA_GENERIC,
            )
            return
        }
        if (
            activeCameraSessions[payload.sessionId] != fromDeviceId ||
            cameraOpenRequestIds[payload.sessionId] != correlationId
        ) {
            failRemoteCameraOpenRequest(
                fromDeviceId,
                correlationId,
                "Camera open response did not match the request",
                REASON_CAMERA_GENERIC,
            )
            return
        }
        cameraOpenRequestIds.remove(payload.sessionId, correlationId)
        val codec = payload.negotiatedCodec
        CoLinkLog.i(
            "Camera",
            "viewer open ack session=${CoLinkLog.shortId(payload.sessionId)} device=${CoLinkLog.shortId(fromDeviceId)} " +
                "accepted=${payload.accepted} codec=$codec stream=${payload.width}x${payload.height}@${payload.fps} lanToken=${payload.streamToken != null}",
        )
        if (payload.accepted && codec in setOf("h264", "webp", "jpeg") && payload.width != null && payload.height != null) {
            activeCameraCodecs[payload.sessionId] = requireNotNull(codec)
            val endpoint = lanRuntimeState.endpoint(fromDeviceId)
            val token = payload.streamToken
            if (token != null && endpoint != null) {
                val activated = AtomicBoolean(false)
                val opened = AtomicBoolean(false)
                lanWebSocketClient.connectCamera(
                    payload.sessionId,
                    token,
                    endpoint.ip,
                    endpoint.port,
                    object : LanWebSocketClient.CameraListener {
                        override fun onOpen() {
                            if (!activated.compareAndSet(false, true)) return
                            opened.set(true)
                            activateRemoteCamera(fromDeviceId, payload, codec, "lan")
                        }

                        override fun onFrame(frame: CameraDataFrame) {
                            if (
                                activeCameraSessions[payload.sessionId] == fromDeviceId &&
                                activeCameraCodecs[payload.sessionId] == frame.codec
                            ) {
                                // Pass raw bytes through — avoid Base64 on the hot LAN path.
                                cameraFrameFlow.tryEmit(
                                    CameraEvent.Frame(
                                        payload.sessionId,
                                        frame.codec,
                                        frame.keyframe,
                                        frame.sequence,
                                        frame.timestampMs,
                                        frame.payload,
                                    ),
                                )
                            }
                        }

                        override fun onClosed(reason: String) {
                            if (!activated.compareAndSet(false, true)) {
                                if (opened.get() && activeCameraSessions.remove(payload.sessionId, fromDeviceId)) {
                                    activeCameraCodecs.remove(payload.sessionId)
                                    cameraEventChannel.trySend(CameraEvent.Closed(payload.sessionId, reason))
                                }
                                return
                            }
                            activateRemoteCamera(fromDeviceId, payload, codec, "relay")
                        }
                    },
                )
            } else {
                activateRemoteCamera(fromDeviceId, payload, codec, "relay")
            }
        } else {
            failRemoteCameraSession(
                fromDeviceId,
                payload.sessionId,
                payload.message ?: payload.reason ?: "Camera request rejected",
                payload.reason ?: REASON_CAMERA_GENERIC,
            )
        }
    }

    private suspend fun handleCameraOpenAckV2(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraV2OpenAckPayload.serializer(), business.payload)
        }.getOrElse {
            failRemoteCameraOpenRequest(
                fromDeviceId,
                correlationId,
                "Camera v2 open response was invalid",
                REASON_CAMERA_GENERIC,
            )
            return
        }
        if (
            activeCameraSessions[payload.sessionId] != fromDeviceId ||
            payload.sessionId !in activeCameraV2Sessions ||
            cameraOpenRequestIds[payload.sessionId] != correlationId
        ) {
            failRemoteCameraOpenRequest(
                fromDeviceId,
                correlationId,
                "Camera v2 open response did not match the request",
                REASON_CAMERA_GENERIC,
            )
            return
        }
        cameraOpenRequestIds.remove(payload.sessionId, correlationId)
        val codec = payload.negotiatedCodec
        if (
            !payload.accepted ||
            codec != "h264" ||
            payload.width == null ||
            payload.height == null ||
            payload.fps == null
        ) {
            failRemoteCameraSession(
                fromDeviceId,
                payload.sessionId,
                payload.message ?: payload.reason ?: "Camera request rejected",
                payload.reason ?: REASON_CAMERA_GENERIC,
            )
            return
        }
        activeCameraCodecs[payload.sessionId] = codec
        val endpoint = lanRuntimeState.endpoint(fromDeviceId)
        val token = payload.streamToken
        val fingerprint = payload.certFingerprint
        if (token == null || fingerprint == null || endpoint == null) {
            activateRemoteCameraV2(fromDeviceId, payload, codec, "relay")
            return
        }

        val activated = AtomicBoolean(false)
        val opened = AtomicBoolean(false)
        lanWebSocketClient.connectCameraV2(
            payload.sessionId,
            token,
            endpoint.ip,
            endpoint.port,
            fingerprint,
            object : LanWebSocketClient.CameraListener {
                override fun onOpen() {
                    if (!activated.compareAndSet(false, true)) return
                    opened.set(true)
                    activateRemoteCameraV2(fromDeviceId, payload, codec, "lan")
                }

                override fun onFrame(frame: CameraDataFrame) {
                    if (
                        activeCameraSessions[payload.sessionId] == fromDeviceId &&
                        payload.sessionId in activeCameraV2Sessions &&
                        activeCameraCodecs[payload.sessionId] == frame.codec
                    ) {
                        cameraFrameFlow.tryEmit(
                            CameraEvent.Frame(
                                payload.sessionId,
                                frame.codec,
                                frame.keyframe,
                                frame.sequence,
                                frame.timestampMs,
                                frame.payload,
                            ),
                        )
                    }
                }

                override fun onClosed(reason: String) {
                    if (!activated.compareAndSet(false, true)) {
                        if (opened.get()) {
                            closeRemoteCameraAfterDataPlaneFailure(
                                fromDeviceId,
                                payload.sessionId,
                                reason,
                                v2 = true,
                            )
                        }
                        return
                    }
                    if (reason == CAMERA_TLS_PIN_MISMATCH) {
                        failRemoteCameraSession(
                            fromDeviceId,
                            payload.sessionId,
                            "Camera TLS certificate fingerprint did not match",
                            CAMERA_TLS_PIN_MISMATCH,
                        )
                        scope.launch {
                            sendBusinessMessage(
                                fromDeviceId,
                                BusinessEnvelope(
                                    CAMERA_V2_CLOSE_TYPE,
                                    json.encodeToJsonElement(
                                        CameraClosePayload(
                                            payload.sessionId,
                                            CAMERA_TLS_PIN_MISMATCH,
                                            "Camera TLS certificate fingerprint did not match",
                                        ),
                                    ),
                                ),
                            )
                        }
                    } else {
                        activateRemoteCameraV2(fromDeviceId, payload, codec, "relay")
                    }
                }
            },
        )
    }

    private fun activateRemoteCamera(
        deviceId: String,
        payload: CameraOpenAckPayload,
        codec: String,
        transport: String,
    ) {
        scope.launch {
            val result = sendBusinessMessage(
                deviceId,
                BusinessEnvelope(
                    CAMERA_READY_TYPE,
                    json.encodeToJsonElement(CameraReadyPayload(payload.sessionId, transport)),
                ),
            )
            if (result.isSuccess) {
                CoLinkLog.i(
                    "Camera",
                    "viewer activated session=${CoLinkLog.shortId(payload.sessionId)} device=${CoLinkLog.shortId(deviceId)} " +
                        "transport=$transport codec=$codec stream=${payload.width}x${payload.height}@${payload.fps}",
                )
                cameraEventChannel.trySend(CameraEvent.Opened(
                    payload.sessionId,
                    codec,
                    requireNotNull(payload.width),
                    requireNotNull(payload.height),
                    payload.fps ?: 0,
                    transport,
                ))
            } else {
                failRemoteCameraSession(
                    deviceId,
                    payload.sessionId,
                    result.exceptionOrNull()?.message ?: "Camera transport failed",
                    REASON_CAMERA_GENERIC,
                )
            }
        }
    }

    private fun activateRemoteCameraV2(
        deviceId: String,
        payload: CameraV2OpenAckPayload,
        codec: String,
        transport: String,
    ) {
        scope.launch {
            val result = sendBusinessMessage(
                deviceId,
                BusinessEnvelope(
                    CAMERA_V2_READY_TYPE,
                    json.encodeToJsonElement(CameraReadyPayload(payload.sessionId, transport)),
                ),
            )
            if (result.isSuccess) {
                cameraEventChannel.trySend(
                    CameraEvent.Opened(
                        payload.sessionId,
                        codec,
                        requireNotNull(payload.width),
                        requireNotNull(payload.height),
                        requireNotNull(payload.fps),
                        transport,
                    ),
                )
            } else {
                failRemoteCameraSession(
                    deviceId,
                    payload.sessionId,
                    result.exceptionOrNull()?.message ?: "Camera transport failed",
                    REASON_CAMERA_GENERIC,
                )
            }
        }
    }

    private fun closeRemoteCameraAfterDataPlaneFailure(
        deviceId: String,
        sessionId: String,
        message: String,
        v2: Boolean,
    ) {
        if (
            activeCameraSessions[sessionId] != deviceId ||
            (sessionId in activeCameraV2Sessions) != v2 ||
            !activeCameraSessions.remove(sessionId, deviceId)
        ) return
        activeCameraCodecs.remove(sessionId)
        activeCameraV2Sessions.remove(sessionId)
        cameraOpenRequestIds.remove(sessionId)
        pendingCameraConfigs.entries.removeIf { (_, pending) ->
            (pending.sessionId == sessionId).also { if (it) pending.result.cancel() }
        }
        cameraEventChannel.trySend(
            CameraEvent.Closed(sessionId, message, "colink:camera.data_plane_closed.v1"),
        )
        scope.launch {
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(
                    if (v2) CAMERA_V2_CLOSE_TYPE else CAMERA_CLOSE_TYPE,
                    json.encodeToJsonElement(
                        CameraClosePayload(
                            sessionId,
                            "colink:camera.data_plane_closed.v1",
                            "Camera data connection closed",
                        ),
                    ),
                ),
            )
        }
    }

    private fun handleCameraFrame(fromDeviceId: String, business: BusinessEnvelope, v2: Boolean) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraFramePayload.serializer(), business.payload)
        }.getOrElse {
            failRemoteCameraSessionsForDevice(
                fromDeviceId,
                "Camera frame was invalid",
                REASON_CAMERA_GENERIC,
            )
            return
        }
        if (
            activeCameraSessions[payload.sessionId] == fromDeviceId &&
            (payload.sessionId in activeCameraV2Sessions) == v2 &&
            activeCameraCodecs[payload.sessionId] == payload.codec
        ) {
            val bytes = runCatching { Base64.getDecoder().decode(payload.data) }.getOrElse {
                failRemoteCameraSession(
                    fromDeviceId,
                    payload.sessionId,
                    "Camera frame payload was invalid",
                    REASON_CAMERA_GENERIC,
                )
                return
            }
            cameraFrameFlow.tryEmit(CameraEvent.Frame(
                payload.sessionId,
                payload.codec,
                payload.keyframe,
                payload.sequence,
                payload.timestampMs,
                bytes,
            ))
        }
    }

    private fun failRemoteCameraOpenRequest(
        deviceId: String,
        correlationId: String?,
        message: String,
        reason: String,
    ) {
        val requestId = correlationId ?: return
        val sessionId = cameraOpenRequestIds.entries
            .firstOrNull { it.value == requestId }
            ?.key
            ?: return
        failRemoteCameraSession(deviceId, sessionId, message, reason)
    }

    private fun failRemoteCameraSessionsForDevice(
        deviceId: String,
        message: String,
        reason: String,
    ) {
        activeCameraSessions.entries
            .filter { it.value == deviceId }
            .map { it.key }
            .forEach { sessionId ->
                failRemoteCameraSession(deviceId, sessionId, message, reason)
            }
    }

    private fun failRemoteCameraSession(
        deviceId: String,
        sessionId: String,
        message: String,
        reason: String,
    ) {
        if (!activeCameraSessions.remove(sessionId, deviceId)) return
        activeCameraCodecs.remove(sessionId)
        activeCameraV2Sessions.remove(sessionId)
        cameraOpenRequestIds.remove(sessionId)
        pendingCameraConfigs.entries.removeIf { (_, pending) ->
            (pending.sessionId == sessionId).also { if (it) pending.result.cancel() }
        }
        lanWebSocketClient.disconnectCamera(sessionId)
        cameraEventChannel.trySend(CameraEvent.Failed(sessionId, message, reason))
    }

    private fun enqueueCameraFrame(deviceId: String, frame: EncodedCameraFrame): Boolean {
        val transport = cameraHostTransports[frame.sessionId] ?: return false
        if (transport == "lan") {
            return lanWebSocketServer.sendCameraFrame(
                frame.sessionId,
                CameraDataFrame(
                    frame.codec,
                    frame.keyframe,
                    frame.sequence,
                    frame.timestampMs,
                    frame.bytes,
                ),
            )
        }
        if (transport != "relay") return false
        if (!hasLanPeer(deviceId) && cloudWebSocketClient.queuedBytes() >= CAMERA_CLOUD_QUEUE_LIMIT_BYTES) {
            return false
        }
        if (
            !lanWebSocketServer.hasPeer(deviceId) &&
            lanWebSocketClient.queuedBytes(deviceId) >= CAMERA_LAN_QUEUE_LIMIT_BYTES
        ) {
            return false
        }
        // Relay is expensive (JSON + Base64 + business encryption). Keep single-flight.
        if (!cameraFrameSending.add(frame.sessionId)) {
            return false
        }
        scope.launch {
            try {
                val payload = CameraFramePayload(
                    frame.sessionId,
                    frame.codec,
                    frame.keyframe,
                    frame.sequence,
                    frame.timestampMs,
                    Base64.getEncoder().encodeToString(frame.bytes),
                )
                sendBusinessMessage(
                    deviceId,
                    BusinessEnvelope(
                        if (frame.v2) CAMERA_V2_FRAME_TYPE else CAMERA_FRAME_TYPE,
                        json.encodeToJsonElement(payload),
                    ),
                )
            } finally {
                cameraFrameSending.remove(frame.sessionId)
            }
        }
        return true
    }

    private fun handleHostedCameraClosed(deviceId: String, sessionId: String, reason: String, v2: Boolean) {
        cameraHostTransports.remove(sessionId)
        cameraHostDevices.remove(sessionId)
        cameraHostV2Sessions.remove(sessionId)
        cameraPendingLanReady.remove(sessionId)
        scope.launch {
            lanWebSocketServer.unregisterCamera(sessionId)
            sendBusinessMessage(
                deviceId,
                BusinessEnvelope(
                    if (v2) CAMERA_V2_CLOSE_TYPE else CAMERA_CLOSE_TYPE,
                    json.encodeToJsonElement(
                        CameraClosePayload(
                            sessionId,
                            reason,
                            if (reason == "colink:camera.alive_timeout.v1") {
                                "Camera heartbeat timed out"
                            } else {
                                "Camera device became unavailable"
                            },
                        ),
                    ),
                ),
            )
        }
    }

    private suspend fun handleCameraConfig(fromDeviceId: String, envelopeId: String?, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraConfigPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val requestId = envelopeId ?: return
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(
                CAMERA_CONFIG_ACK_TYPE,
                json.encodeToJsonElement(
                    CameraConfigAckPayload(
                        sessionId = payload.sessionId,
                        applied = false,
                        reason = "colink:camera.config_rejected.v1",
                        message = "Camera stream reconfiguration is not available",
                    ),
                ),
            ),
            correlationId = requestId,
        )
    }

    private suspend fun handleCameraConfigV2(
        fromDeviceId: String,
        envelopeId: String?,
        business: BusinessEnvelope,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(CameraV2ConfigPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val requestId = envelopeId ?: return
        val change = runCatching { cameraStreamHost.configureV2(fromDeviceId, payload) }
        if (
            (change.exceptionOrNull() as? CameraConfigException)?.reason ==
            "colink:camera.session_not_found.v1"
        ) return
        val response = change.fold(
            onSuccess = {
                CameraV2ConfigAckPayload(
                    sessionId = it.sessionId,
                    applied = true,
                    width = it.width,
                    height = it.height,
                    fps = it.fps,
                    effectiveFromSequence = it.effectiveFromSequence,
                )
            },
            onFailure = { error ->
                CameraV2ConfigAckPayload(
                    sessionId = payload.sessionId,
                    applied = false,
                    reason = (error as? CameraConfigException)?.reason
                        ?: "colink:camera.config_rejected.v1",
                    message = error.message ?: "Camera reconfiguration failed",
                )
            },
        )
        val sent = sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(CAMERA_V2_CONFIG_ACK_TYPE, json.encodeToJsonElement(response)),
            correlationId = requestId,
        )
        if (response.applied && response.effectiveFromSequence != null && sent.isSuccess) {
            cameraStreamHost.commitV2Configuration(
                fromDeviceId,
                response.sessionId,
                response.effectiveFromSequence,
            )
        } else if (response.applied) {
            cameraStreamHost.abortV2Configuration(fromDeviceId, response.sessionId)
        }
    }

    private fun handleCameraConfigAckV2(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val requestId = correlationId ?: return
        val pending = pendingCameraConfigs.remove(requestId) ?: return
        val payload = runCatching {
            json.decodeFromJsonElement(CameraV2ConfigAckPayload.serializer(), business.payload)
        }.getOrElse {
            pending.result.completeExceptionally(
                RemoteCameraProtocolException(message = "Camera mode response was invalid"),
            )
            return
        }
        if (pending.deviceId != fromDeviceId || pending.sessionId != payload.sessionId) {
            pending.result.completeExceptionally(
                RemoteCameraProtocolException(message = "Camera mode response did not match the request"),
            )
        } else if (!payload.applied) {
            pending.result.completeExceptionally(
                RemoteCameraProtocolException(
                    reason = payload.reason,
                    message = payload.message ?: "Remote camera rejected the requested mode",
                ),
            )
        } else if (
            payload.width == null ||
            payload.height == null ||
            payload.fps == null ||
            payload.effectiveFromSequence == null
        ) {
            pending.result.completeExceptionally(
                RemoteCameraProtocolException(message = "Camera mode response was incomplete"),
            )
        } else {
            pending.result.complete(payload)
        }
    }

    private fun handleTerminalOpenAck(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(TerminalOpenAckPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (
            activeTerminalSessions[payload.sessionId] != fromDeviceId ||
            terminalOpenRequestIds.remove(payload.sessionId) != correlationId
        ) return
        if (payload.accepted) {
            terminalEventChannel.trySend(TerminalEvent.Opened(payload.sessionId))
        } else {
            activeTerminalSessions.remove(payload.sessionId, fromDeviceId)
            terminalEventChannel.trySend(TerminalEvent.Failed(payload.sessionId, payload.message ?: payload.reason ?: "Terminal request rejected"))
        }
    }

    private fun handleTerminalData(fromDeviceId: String, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(TerminalDataPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (payload.stream != "output" || activeTerminalSessions[payload.sessionId] != fromDeviceId) return
        if (runCatching { Base64.getDecoder().decode(payload.data) }.isFailure) return
        terminalEventChannel.trySend(TerminalEvent.Output(payload.sessionId, payload.data))
    }

    private fun handleTerminalClose(fromDeviceId: String, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(TerminalClosePayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (activeTerminalSessions.remove(payload.sessionId, fromDeviceId)) {
            terminalOpenRequestIds.remove(payload.sessionId)
            terminalEventChannel.trySend(TerminalEvent.Closed(payload.sessionId, payload.exitCode))
        }
    }

    private suspend fun handleSystemControlCommand(
        fromDeviceId: String,
        envelopeId: String?,
        route: String,
        business: BusinessEnvelope,
    ) {
        val requestId = envelopeId
            ?.takeIf { supportsSystemControlCommandAck(fromDeviceId, route) }
        val payload = runCatching {
            json.decodeFromJsonElement(SystemControlCommandPayload.serializer(), business.payload)
        }.getOrNull() ?: run {
            requestId?.let {
                sendSystemControlCommandError(
                    fromDeviceId,
                    it,
                    "colink:system-control.invalid_request.v1",
                    "Invalid system control command",
                )
            }
            return
        }

        val action = SystemControlAction.fromWireValue(payload.action) ?: return
        if (action == SystemControlAction.CancelPower) {
            return
        }
        if (action != SystemControlAction.WakeOnLan) {
            if (requestId != null) {
                val validVolume = when (action) {
                    SystemControlAction.SetVolume -> payload.volume?.let { it in 0..100 } == true
                    SystemControlAction.DisplayOff, SystemControlAction.DisplayOn -> true
                    else -> payload.volume == null
                }
                val validTargetMac = when (action) {
                    SystemControlAction.DisplayOff, SystemControlAction.DisplayOn -> true
                    else -> payload.targetMac == null
                }
                if (!validVolume || !validTargetMac) {
                    sendSystemControlCommandError(
                        fromDeviceId,
                        requestId,
                        "colink:system-control.invalid_request.v1",
                        "Invalid system control command",
                    )
                } else {
                    sendSystemControlCommandError(
                        fromDeviceId,
                        requestId,
                        "colink:system-control.command_rejected.v1",
                        "System control command is unavailable",
                    )
                }
            }
            return
        }

        val targetMac = payload.targetMac ?: return
        if (payload.volume != null || !isValidWakeOnLanMac(targetMac)) {
            return
        }
        runCatching { WakeOnLan.send(targetMac) }
            .onSuccess { destinations ->
                CoLinkLog.i("WakeOnLan", "sent magic packet to $destinations broadcast interface(s)")
                requestId?.let { sendSystemControlCommandAck(fromDeviceId, it) }
            }
            .onFailure { error ->
                CoLinkLog.w("WakeOnLan", "failed to send magic packet", error)
                requestId?.let {
                    sendSystemControlCommandError(
                        fromDeviceId,
                        it,
                        if (error is WakeOnLanUnavailableException) {
                            "colink:system-control.command_rejected.v1"
                        } else {
                            "colink:system-control.command_failed.v1"
                        },
                        "System control command failed",
                    )
                }
            }
    }

    private fun supportsSystemControlCommandAck(deviceId: String, route: String): Boolean {
        val peerVersion = when (route) {
            "lan" -> lanWebSocketServer.peerBusinessVersion(deviceId)
                ?: lanWebSocketClient.peerBusinessVersion(deviceId)
            "cloud" -> cloudBusinessVersions[deviceId]
            else -> null
        }
        return peerVersion?.let {
            supportsBusinessProtocolAtLeast(it, major = 1, minor = 17)
        } == true
    }

    private suspend fun sendSystemControlCommandAck(deviceId: String, requestId: String) {
        sendBusinessMessage(
            deviceId,
            BusinessEnvelope(
                SYSTEM_CONTROL_ACK_TYPE,
                json.encodeToJsonElement(SystemControlAckPayload()),
            ),
            correlationId = requestId,
        ).onFailure { error ->
            CoLinkLog.w("SystemControl", "failed to send command acknowledgement", error)
        }
    }

    private suspend fun sendSystemControlCommandError(
        deviceId: String,
        requestId: String,
        reason: String,
        message: String,
    ) {
        sendBusinessMessage(
            deviceId,
            BusinessEnvelope(
                SYSTEM_CONTROL_ERROR_TYPE,
                json.encodeToJsonElement(
                    SystemControlErrorPayload(reason = reason, message = message),
                ),
            ),
            correlationId = requestId,
        ).onFailure { error ->
            CoLinkLog.w("SystemControl", "failed to send command error", error)
        }
    }

    private fun completeSystemControlQuery(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val requestId = correlationId ?: return
        val pending = pendingSystemControlQueries[requestId] ?: return
        if (pending.deviceId != fromDeviceId || !pendingSystemControlQueries.remove(requestId, pending)) {
            return
        }
        val result = if (business.type == SYSTEM_CONTROL_ERROR_TYPE) {
            val error = runCatching {
                json.decodeFromJsonElement(SystemControlErrorPayload.serializer(), business.payload)
            }.getOrNull()
            Result.failure(IllegalStateException(error?.message ?: "Remote system state query failed"))
        } else {
            Result.success(business)
        }
        pending.result.complete(result)
    }

    private suspend fun handleFilesystemRequest(
        fromDeviceId: String,
        envelopeId: String?,
        business: BusinessEnvelope,
    ) {
        val requestId = envelopeId ?: run {
            CoLinkLog.w("Filesystem", "ignored request without an envelope id from=${CoLinkLog.shortId(fromDeviceId)}")
            return
        }
        when (business.type) {
            FS_ROOTS_TYPE -> {
                if (decodeFilesystemPayload<FsRootsPayload>(business) == null) {
                    sendFilesystemError(fromDeviceId, requestId, "generic", "Invalid roots request")
                    return
                }
                runFilesystemOperation { localFilesystem.roots() }
                    .onSuccess { sendFilesystemResponse(fromDeviceId, requestId, FS_ROOTS_RESULT_TYPE, it) }
                    .onFailure { sendFilesystemOperationError(fromDeviceId, requestId, it) }
            }
            FS_LIST_TYPE -> {
                val request = decodeFilesystemPayload<FsListPayload>(business) ?: run {
                    sendFilesystemError(fromDeviceId, requestId, "generic", "Invalid list request")
                    return
                }
                runFilesystemOperation { localFilesystem.list(request) }
                    .onSuccess { sendFilesystemResponse(fromDeviceId, requestId, FS_LIST_RESULT_TYPE, it) }
                    .onFailure { sendFilesystemOperationError(fromDeviceId, requestId, it) }
            }
            FS_STAT_TYPE -> {
                val request = decodeFilesystemPayload<FsStatPayload>(business) ?: run {
                    sendFilesystemError(fromDeviceId, requestId, "generic", "Invalid stat request")
                    return
                }
                runFilesystemOperation { localFilesystem.stat(request) }
                    .onSuccess { sendFilesystemResponse(fromDeviceId, requestId, FS_STAT_RESULT_TYPE, it) }
                    .onFailure { sendFilesystemOperationError(fromDeviceId, requestId, it) }
            }
            FS_DOWNLOAD_TYPE -> {
                val request = decodeFilesystemPayload<FsDownloadPayload>(business) ?: run {
                    sendFilesystemError(fromDeviceId, requestId, "generic", "Invalid download request")
                    return
                }
                val supportsDirectories = peerBusinessVersion(fromDeviceId)
                    ?.let { supportsBusinessProtocolAtLeast(it, major = 1, minor = FILE_V4_MIN_BUSINESS_MINOR) } == true
                runFilesystemOperation { localFilesystem.download(request, allowDirectory = supportsDirectories) }
                    .onSuccess { file ->
                        when (fileV4Coordinator.selectTransfer(fromDeviceId)) {
                            FileV4Selection.RouteUnavailable -> sendFilesystemError(
                                fromDeviceId,
                                requestId,
                                "transfer_unavailable",
                                "File transfer v4 forced route is unavailable",
                            )
                            FileV4Selection.V4 -> {
                                fileV4Coordinator.offerFiles(fromDeviceId, listOf(file), correlationId = requestId)
                                    .onFailure { error -> sendFilesystemOperationError(fromDeviceId, requestId, error) }
                            }
                            FileV4Selection.Legacy -> {
                                if (file.isDirectory) {
                                    sendFilesystemError(
                                        fromDeviceId,
                                        requestId,
                                        "transfer_unavailable",
                                        "Directory transfer has no available file v4 route",
                                    )
                                } else {
                                    runCatching { buildFileOffer(file, fileChecksumAlgorithmFor(fromDeviceId)) }
                                        .onSuccess { offer ->
                                            sendFileOffer(fromDeviceId, offer, correlationId = requestId)
                                                .onFailure { error -> sendFilesystemOperationError(fromDeviceId, requestId, error) }
                                        }
                                        .onFailure { error -> sendFilesystemOperationError(fromDeviceId, requestId, error) }
                                }
                            }
                        }
                    }
                    .onFailure { sendFilesystemOperationError(fromDeviceId, requestId, it) }
            }
            FS_UPLOAD_TYPE -> {
                val request = decodeFilesystemPayload<FsUploadPayload>(business) ?: run {
                    sendFilesystemError(fromDeviceId, requestId, "invalid_path", "Invalid upload request")
                    return
                }
                if (request.kind !in setOf("file", "directory")) {
                    sendFilesystemError(fromDeviceId, requestId, "invalid_path", "Invalid upload kind")
                    return
                }
                if (request.kind == "directory") {
                    val selection = fileV4Coordinator.selectTransfer(fromDeviceId)
                    if (selection != FileV4Selection.V4) {
                        sendFilesystemError(
                            fromDeviceId,
                            requestId,
                            "transfer_unavailable",
                            if (selection == FileV4Selection.RouteUnavailable) {
                                "File transfer v4 forced route is unavailable"
                            } else {
                                "Directory upload has no available file v4 route"
                            },
                        )
                        return
                    }
                }
                runFilesystemOperation { localFilesystem.authorizeUpload(request.path) }
                    .onSuccess { destination ->
                        val authorization = PendingFilesystemUpload(
                            fromDeviceId,
                            destination,
                            request.kind,
                            System.currentTimeMillis(),
                        )
                        val reserved = synchronized(filesystemUploadLock) {
                            pendingFilesystemUploads.values.none {
                                it.destination.target == destination.target
                            }.also { available ->
                                if (available) {
                                    pendingFilesystemUploads[requestId] = authorization
                                }
                            }
                        }
                        if (!reserved) {
                            sendFilesystemError(fromDeviceId, requestId, "already_exists", "Upload destination is already reserved")
                            return@onSuccess
                        }
                        sendBusinessMessage(
                            targetDeviceId = fromDeviceId,
                            business = BusinessEnvelope(
                                type = FS_UPLOAD_READY_TYPE,
                                payload = json.encodeToJsonElement(FsUploadReadyPayload),
                            ),
                            correlationId = requestId,
                        ).onFailure {
                            pendingFilesystemUploads.remove(requestId, authorization)
                        }.onSuccess {
                            scope.launch {
                                delay(FILESYSTEM_UPLOAD_READY_TIMEOUT_MILLIS)
                                pendingFilesystemUploads.remove(requestId, authorization)
                            }
                        }
                    }
                    .onFailure { sendFilesystemOperationError(fromDeviceId, requestId, it) }
            }
        }
    }

    private fun completeFilesystemRequest(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val requestId = correlationId ?: return
        val pending = pendingFilesystemRequests[requestId] ?: return
        if (pending.deviceId != fromDeviceId) {
            CoLinkLog.w(
                "Filesystem",
                "ignored response from unexpected device=${CoLinkLog.shortId(fromDeviceId)}",
            )
            return
        }
        if (business.type != FS_ERROR_TYPE && business.type != pending.expectedResponseType) {
            return
        }
        if (!pendingFilesystemRequests.remove(requestId, pending)) {
            return
        }
        val result = if (business.type == FS_ERROR_TYPE) {
            val error = decodeFilesystemPayload<FsErrorPayload>(business)
            Result.failure(filesystemRequestError(error))
        } else {
            Result.success(business)
        }
        pending.result.complete(result)
    }

    private fun completeFilesystemDownloadError(
        fromDeviceId: String,
        correlationId: String?,
        business: BusinessEnvelope,
    ) {
        val requestId = correlationId ?: return
        val download = pendingFilesystemDownloads[requestId] ?: return
        if (download.deviceId != fromDeviceId || !pendingFilesystemDownloads.remove(requestId, download)) {
            return
        }
        val error = decodeFilesystemPayload<FsErrorPayload>(business)
        updateRemoteFilesystemDownload(requestId) {
            it.copy(error = filesystemRequestError(error).message ?: "Remote filesystem request failed")
        }
    }

    private suspend fun <T> runFilesystemOperation(operation: () -> T): Result<T> =
        withContext(Dispatchers.IO) { runCatching(operation) }

    private suspend inline fun <reified T> sendFilesystemResponse(
        deviceId: String,
        requestId: String,
        type: String,
        payload: T,
    ) {
        sendBusinessMessage(
            targetDeviceId = deviceId,
            business = BusinessEnvelope(type = type, payload = json.encodeToJsonElement(payload)),
            correlationId = requestId,
        ).onFailure { error ->
            CoLinkLog.w("Filesystem", "failed to send filesystem response", error)
        }
    }

    private suspend fun sendFilesystemOperationError(
        deviceId: String,
        requestId: String,
        error: Throwable,
    ) {
        val filesystemError = error as? LocalFilesystemException
        sendFilesystemError(
            deviceId,
            requestId,
            filesystemError?.reason ?: "io_error",
            filesystemError?.message ?: error.message ?: "Filesystem operation failed",
        )
    }

    private fun filesystemRequestError(error: FsErrorPayload?): Throwable {
        if (error == null) {
            return RemoteFilesystemErrorException("io_error", "Remote filesystem request failed")
        }
        if (error.reason in setOf("general", "generic")) {
            return IllegalStateException(error.message)
        }
        return RemoteFilesystemErrorException(error.reason, error.message)
    }

    private suspend fun sendFilesystemError(
        deviceId: String,
        requestId: String,
        reason: String,
        message: String,
    ) {
        sendFilesystemResponse(
            deviceId,
            requestId,
            FS_ERROR_TYPE,
            FsErrorPayload(reason = reason, message = message),
        )
    }

    private inline fun <reified T> decodeFilesystemPayload(business: BusinessEnvelope): T? =
        runCatching {
            json.decodeFromJsonElement(kotlinx.serialization.serializer<T>(), business.payload)
        }.getOrNull()

    private suspend fun saveInboundTextMessage(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
    ) {
        val textPayload = runCatching {
            json.decodeFromJsonElement(TextMessagePayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val inserted = messageRepository.saveTextMessage(
            messageId = textPayload.messageId,
            deviceId = fromDeviceId,
            direction = MessageDirection.Incoming,
            text = textPayload.text,
            route = route,
            deliveryStatus = MessageDeliveryStatus.Sent,
        )
        sendBusinessMessage(
            fromDeviceId,
            BusinessEnvelope(
                type = TEXT_MESSAGE_RECEIPT_TYPE,
                payload = json.encodeToJsonElement(TextMessageReceiptPayload(textPayload.messageId)),
            ),
        ).onFailure { error ->
            CoLinkLog.w(
                "Message",
                "failed to send text message receipt device=${CoLinkLog.shortId(fromDeviceId)} reason=${error.message}",
            )
        }
        if (inserted) {
            notifier.notifyMessageReceived(
                deviceId = fromDeviceId,
                deviceName = deviceRepository.getDevice(fromDeviceId)?.name ?: fromDeviceId,
                text = textPayload.text,
            )
        }
    }

    private suspend fun handleTextMessageReceipt(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
    ) {
        val receipt = runCatching {
            json.decodeFromJsonElement(TextMessageReceiptPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        messageRepository.markOutgoingTextMessageReceiptReceived(
            messageId = receipt.messageId,
            deviceId = fromDeviceId,
            route = route,
        )
    }

    private fun consumeFilesystemUploadAuthorization(
        fromDeviceId: String,
        correlationId: String?,
    ): PendingFilesystemUpload? {
        val requestId = correlationId ?: return null
        val authorization = pendingFilesystemUploads[requestId] ?: return null
        if (!isFileV4AuthorizationBound(
                authorizedDeviceId = authorization.deviceId,
                authorizedCorrelationId = requestId,
                authorizedAt = authorization.authorizedAt,
                fromDeviceId = fromDeviceId,
                correlationId = correlationId,
                now = System.currentTimeMillis(),
                lifetimeMillis = FILESYSTEM_UPLOAD_READY_TIMEOUT_MILLIS,
            )
        ) {
            pendingFilesystemUploads.remove(requestId, authorization)
            return null
        }
        return pendingFilesystemUploads.remove(requestId, authorization)
            .takeIf { it }
            ?.let { authorization }
    }

    private suspend fun fileV4IncomingOfferPolicy(
        fromDeviceId: String,
        correlationId: String?,
        sessionId: String,
        summary: FileV4Summary,
    ): FileV4IncomingOfferPolicy {
        val upload = consumeFilesystemUploadAuthorization(fromDeviceId, correlationId)
        if (upload != null) {
            val expectedKind = if (upload.kind == "directory") "dir" else "file"
            if (!matchesFileV4TopLevelKind(summary, expectedKind)) {
                return FileV4IncomingOfferPolicy(
                    rejectReason = REASON_TRANSFER_GENERIC,
                    rejectMessage = "The offered item does not match the authorized upload",
                )
            }
            return FileV4IncomingOfferPolicy(autoAccept = true, uploadDestination = upload.destination)
        }
        val requested = correlationId?.let { requestId ->
            val download = pendingFilesystemDownloads[requestId] ?: return@let null
            if (!isFileV4AuthorizationBound(
                    authorizedDeviceId = download.deviceId,
                    authorizedCorrelationId = requestId,
                    authorizedAt = download.requestedAt,
                    fromDeviceId = fromDeviceId,
                    correlationId = correlationId,
                    now = System.currentTimeMillis(),
                    lifetimeMillis = FILE_OFFER_TIMEOUT_MILLIS,
                )
            ) {
                pendingFilesystemDownloads.remove(requestId, download)
                return@let null
            }
            pendingFilesystemDownloads.remove(requestId, download)
            val expectedKind = if (download.expectedKind == "directory") "dir" else "file"
            if (!matchesFileV4TopLevelKind(summary, expectedKind)) {
                updateRemoteFilesystemDownload(requestId) {
                    it.copy(error = "The offered item does not match the requested download")
                }
                return FileV4IncomingOfferPolicy(
                    rejectReason = REASON_TRANSFER_GENERIC,
                    rejectMessage = "The offered item does not match the requested download",
                )
            }
            updateRemoteFilesystemDownload(requestId) {
                it.copy(sessionId = sessionId, error = null)
            }
            download
        }
        return FileV4IncomingOfferPolicy(autoAccept = requested != null)
    }

    private suspend fun handleFileOffer(
        fromDeviceId: String,
        envelopeId: String?,
        correlationId: String?,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileOfferPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (payload.fileSize < 0 || payload.totalChunks < 0 || payload.chunkSize <= 0) {
            return
        }
        val filesystemUpload = consumeFilesystemUploadAuthorization(
            fromDeviceId,
            correlationId,
        )
        val checksumAccepted = runCatching {
            FileChecksumVerifier.from(payload.checksum)
            fileChecksumAllowedForPeer(payload.checksum, fromDeviceId)
        }.getOrDefault(false)
        if (!checksumAccepted) {
            val reject = BusinessEnvelope(
                type = protocol.rejectType,
                payload = json.encodeToJsonElement(
                    FileRejectPayload(
                        sessionId = payload.sessionId,
                        reason = REASON_TRANSFER_GENERIC,
                        message = "Unsupported file checksum algorithm",
                    ),
                ),
            )
            if (protocol == FileTransferProtocol.V3) {
                runCatching { sendFileV3Control(fromDeviceId, route, reject, envelopeId) }
            } else {
                sendBusinessMessage(
                    targetDeviceId = fromDeviceId,
                    business = reject,
                    correlationId = envelopeId,
                )
            }
            return
        }
        val now = System.currentTimeMillis()
        fileTransferRepository.save(
            FileTransfer(
                sessionId = payload.sessionId,
                deviceId = fromDeviceId,
                direction = FileTransferDirection.Incoming,
                fileName = payload.fileName,
                fileSize = payload.fileSize,
                fileCount = 1,
                dirCount = 0,
                topLevelCount = 1,
                topLevelNames = emptyList(),
                transferredBytes = 0,
                totalChunks = payload.totalChunks,
                status = "offered",
                checksum = payload.checksum,
                route = route,
                localUri = null,
                error = null,
                createdAt = now,
                updatedAt = now,
            ),
        )
        fileTransferProtocols[payload.sessionId] = protocol
        envelopeId?.let { incomingFileOfferCorrelationIds[payload.sessionId] = it }
        scheduleOfferExpiry(payload.sessionId)
        val requestedDownload = correlationId?.let { requestId ->
            pendingFilesystemDownloads[requestId]
                ?.takeIf { it.deviceId == fromDeviceId }
                ?.also { download ->
                    pendingFilesystemDownloads.remove(requestId, download)
                    updateRemoteFilesystemDownload(requestId) {
                        it.copy(sessionId = payload.sessionId, error = null)
                    }
                }
        }
        if (requestedDownload != null || filesystemUpload != null || settingsDataStore.currentSettings().autoAcceptFileOffers) {
            acceptFileOffer(payload.sessionId, filesystemUpload?.destination)
                .onFailure { error ->
                    if (requestedDownload != null) {
                        CoLinkLog.w(
                            "Filesystem",
                            "failed to accept requested download session=${CoLinkLog.shortId(payload.sessionId)}",
                            error,
                        )
                        updateRemoteFilesystemDownload(requestedDownload.requestId) {
                            it.copy(error = error.message ?: "Download could not start")
                        }
                    } else {
                        CoLinkLog.w(
                            "Transfer",
                            "failed to automatically accept file offer session=${CoLinkLog.shortId(payload.sessionId)}",
                            error,
                        )
                        rejectFileOffer(payload.sessionId, REASON_TRANSFER_GENERIC)
                    }
                }
        } else {
            notifier.notifyFileOffer(
                sessionId = payload.sessionId,
                deviceId = fromDeviceId,
                deviceName = deviceRepository.getDevice(fromDeviceId)?.name ?: fromDeviceId,
                fileName = payload.fileName,
            )
        }
    }

    suspend fun acceptFileOffer(
        sessionId: String,
        uploadDestination: AuthorizedUploadDestination? = null,
    ): Result<Unit> {
        if (fileV4Coordinator.owns(sessionId)) return fileV4Coordinator.accept(sessionId)
        return runCatching {
            val transfer = fileTransferRepository.get(sessionId) ?: error("transfer not found")
            require(transfer.status == "offered") { "transfer is no longer available" }
            val protocol = fileTransferProtocols[sessionId] ?: FileTransferProtocol.V2
            val transferToken = if (protocol == FileTransferProtocol.V3 && transfer.route == "lan") {
                generateTransferToken()
            } else {
                null
            }
            val v2Token = if (protocol == FileTransferProtocol.V2) {
                UUID.randomUUID().toString().replace("-", "")
            } else {
                null
            }
            val verifier = FileChecksumVerifier.from(transfer.checksum)
            val tempFile = uploadDestination?.let {
                localFilesystem.createUploadTemp(it, transfer.fileSize)
            } ?: File.createTempFile("colink-${sessionId}-", ".part")
            incomingTransfers[sessionId] = IncomingTransferState(
                deviceId = transfer.deviceId,
                expectedChunks = transfer.totalChunks,
                receivedChunks = 0,
                tempFile = tempFile,
                verifier = verifier,
                route = transfer.route,
                protocol = protocol,
                transferToken = transferToken,
                uploadDestination = uploadDestination,
                windowSize = if (protocol == FileTransferProtocol.V3 && transfer.route == "cloud") {
                    FILE_V3_RELAY_SEND_WINDOW_CHUNKS
                } else {
                    LAN_SEND_WINDOW_CHUNKS
                },
            )
            if (protocol == FileTransferProtocol.V2) {
                lanWebSocketServer.registerTransferToken(sessionId, checkNotNull(v2Token))
            }
            val accepted = transfer.copy(
                status = "receiving",
                localUri = tempFile.absolutePath,
                updatedAt = System.currentTimeMillis(),
            )
            fileTransferRepository.save(accepted)
            try {
                val accept = if (protocol == FileTransferProtocol.V3) {
                    BusinessEnvelope(
                        type = protocol.acceptType,
                        payload = json.encodeToJsonElement(
                            FileV3AcceptPayload(
                                sessionId = sessionId,
                                transferToken = transferToken,
                            ),
                        ),
                    )
                } else {
                    BusinessEnvelope(
                        type = protocol.acceptType,
                        payload = json.encodeToJsonElement(
                            FileAcceptPayload(
                                sessionId = sessionId,
                                transferToken = checkNotNull(v2Token),
                            ),
                        ),
                    )
                }
                if (protocol == FileTransferProtocol.V3) {
                    sendFileV3Control(
                        targetDeviceId = transfer.deviceId,
                        controlRoute = transfer.route,
                        business = accept,
                        correlationId = incomingFileOfferCorrelationIds.remove(sessionId),
                    )
                } else {
                    sendBusinessMessage(
                        targetDeviceId = transfer.deviceId,
                        business = accept,
                        correlationId = incomingFileOfferCorrelationIds.remove(sessionId),
                    ).getOrThrow()
                }
            } catch (error: Throwable) {
                incomingTransfers.remove(sessionId)
                cleanupFileTransferEndpoint(sessionId, protocol)
                fileTransferProtocols.remove(sessionId, protocol)
                tempFile.delete()
                fileTransferRepository.save(
                    accepted.copy(
                        status = "failed",
                        error = transferRecordError(REASON_TRANSFER_GENERIC, error.message),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                throw error
            }
            if (protocol == FileTransferProtocol.V2 && transfer.totalChunks == 0L) {
                finishIncomingTransfer(sessionId, incomingTransfers[sessionId] ?: return@runCatching, accepted)
            } else if (protocol == FileTransferProtocol.V3 && transfer.route == "cloud") {
                watchFileV3RelayIncoming(sessionId)
            }
        }
    }

    suspend fun selectFileTransfer(targetDeviceId: String): FileV4Selection =
        fileV4Coordinator.selectTransfer(targetDeviceId)

    private suspend fun useFileV4OrThrow(targetDeviceId: String): Boolean =
        when (selectFileTransfer(targetDeviceId)) {
            FileV4Selection.V4 -> true
            FileV4Selection.Legacy -> false
            FileV4Selection.RouteUnavailable -> error(localizedTransferError(R.string.file_v4_route_unavailable))
        }

    suspend fun sendFileV4(
        targetDeviceId: String,
        uris: List<Uri>,
        correlationId: String? = null,
    ): Result<String> = fileV4Coordinator.offerUris(targetDeviceId, uris, correlationId)

    suspend fun sendFileV4Tree(
        targetDeviceId: String,
        treeUri: Uri,
        correlationId: String? = null,
    ): Result<String> = fileV4Coordinator.offerTree(targetDeviceId, treeUri, correlationId)

    suspend fun beginOutgoingTransfer(
        contentResolver: ContentResolver,
        targetDeviceId: String,
        uri: Uri,
    ): Result<PreparedOutgoingTransfer> =
        runCatching {
            val algorithm = fileChecksumAlgorithmFor(targetDeviceId)
            val metadata = contentResolver.readFileMetadata(uri)
            val sessionId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val route = routeForDevice(targetDeviceId)
            val totalChunks = if (metadata.size == 0L) {
                0
            } else {
                (metadata.size + FILE_CHUNK_SIZE - 1) / FILE_CHUNK_SIZE
            }
            fileTransferRepository.save(
                FileTransfer(
                    sessionId = sessionId,
                    deviceId = targetDeviceId,
                    direction = FileTransferDirection.Outgoing,
                    fileName = metadata.name,
                    fileSize = metadata.size,
                    fileCount = 1,
                    dirCount = 0,
                    topLevelCount = 1,
                    topLevelNames = emptyList(),
                    transferredBytes = 0,
                    totalChunks = totalChunks,
                    status = "computing",
                    checksum = "",
                    route = route,
                    localUri = uri.toString(),
                    error = null,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            PreparedOutgoingTransfer(sessionId = sessionId, algorithm = algorithm)
        }

    suspend fun failOutgoingTransfer(sessionId: String, error: String?) {
        fileTransferRepository.get(sessionId)?.let { transfer ->
            fileTransferRepository.save(
                transfer.copy(
                    status = "failed",
                    error = error,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun sendFileOffer(
        targetDeviceId: String,
        offer: BuiltFileOffer,
        correlationId: String? = null,
    ): Result<Unit> {
        val sessionId = offer.payload.sessionId
        return try {
            val now = System.currentTimeMillis()
            val protocol = fileTransferProtocolFor(targetDeviceId)
            val route = if (protocol == FileTransferProtocol.V3) {
                if (hasLanPeer(targetDeviceId)) "lan" else "cloud"
            } else {
                routeForDevice(targetDeviceId)
            }
            val existing = fileTransferRepository.get(sessionId)
            val base = existing?.copy(
                deviceId = targetDeviceId,
                fileName = offer.payload.fileName,
                fileSize = offer.payload.fileSize,
                totalChunks = offer.payload.totalChunks,
                checksum = offer.payload.checksum,
                route = route,
                localUri = offer.localUri,
            ) ?: FileTransfer(
                sessionId = sessionId,
                deviceId = targetDeviceId,
                direction = FileTransferDirection.Outgoing,
                fileName = offer.payload.fileName,
                fileSize = offer.payload.fileSize,
                fileCount = 1,
                dirCount = 0,
                topLevelCount = 1,
                topLevelNames = emptyList(),
                transferredBytes = 0,
                totalChunks = offer.payload.totalChunks,
                status = "offered",
                checksum = offer.payload.checksum,
                route = route,
                localUri = offer.localUri,
                error = null,
                createdAt = now,
                updatedAt = now,
            )
            fileTransferRepository.save(base.copy(status = "offered", updatedAt = now))
            outgoingTransfers[sessionId] = OutgoingTransferState(
                deviceId = targetDeviceId,
                localUri = offer.localUri,
                chunkSize = offer.payload.chunkSize.toInt(),
                protocol = protocol,
                controlRoute = route,
            )
            fileTransferProtocols[sessionId] = protocol
            scheduleOfferExpiry(sessionId)
            val offerEnvelope = if (protocol == FileTransferProtocol.V3) {
                BusinessEnvelope(
                    type = protocol.offerType,
                    payload = json.encodeToJsonElement(
                        FileV3OfferPayload(
                            sessionId = offer.payload.sessionId,
                            fileName = offer.payload.fileName,
                            fileSize = offer.payload.fileSize,
                            checksum = offer.payload.checksum,
                        ),
                    ),
                )
            } else {
                BusinessEnvelope(
                    type = protocol.offerType,
                    payload = json.encodeToJsonElement(offer.payload),
                )
            }
            val actualRoute = if (protocol == FileTransferProtocol.V3) {
                sendFileV3Control(
                    targetDeviceId = targetDeviceId,
                    controlRoute = route,
                    business = offerEnvelope,
                    correlationId = correlationId,
                )
            } else {
                sendBusinessMessage(
                    targetDeviceId = targetDeviceId,
                    business = offerEnvelope,
                    correlationId = correlationId,
                ).getOrThrow()
            }
            outgoingTransfers[sessionId]?.controlRoute = actualRoute
            fileTransferRepository.get(sessionId)?.let { current ->
                if (current.route != actualRoute) {
                    fileTransferRepository.save(
                        current.copy(
                            route = actualRoute,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            Result.success(Unit)
        } catch (error: Throwable) {
            outgoingTransfers.remove(sessionId)?.transferConnection?.close()
            ackSignals.remove(sessionId)?.complete(Unit)
            fileTransferProtocols.remove(sessionId)
            fileTransferRepository.get(sessionId)?.let { transfer ->
                fileTransferRepository.save(
                    transfer.copy(
                        status = "failed",
                        error = transferRecordError(REASON_TRANSFER_GENERIC, error.message),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            Result.failure(error)
        }
    }

    suspend fun rejectFileOffer(sessionId: String, reason: String = REASON_TRANSFER_USER_REJECTED): Result<Unit> {
        if (fileV4Coordinator.owns(sessionId)) return fileV4Coordinator.reject(sessionId, reason)
        return runCatching {
            val transfer = fileTransferRepository.get(sessionId) ?: error("transfer not found")
            val protocol = fileTransferProtocols[sessionId] ?: FileTransferProtocol.V2
            val message = transferErrorMessage(reason)
            fileTransferRepository.save(
                transfer.copy(
                    status = "rejected",
                    error = transferRecordError(reason, message),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            val reject = BusinessEnvelope(
                type = protocol.rejectType,
                payload = json.encodeToJsonElement(
                    FileRejectPayload(
                        sessionId = sessionId,
                        reason = reason,
                        message = message,
                    ),
                ),
            )
            val correlationId = incomingFileOfferCorrelationIds.remove(sessionId)
            if (protocol == FileTransferProtocol.V3) {
                sendFileV3Control(transfer.deviceId, transfer.route, reject, correlationId)
            } else {
                sendBusinessMessage(
                    targetDeviceId = transfer.deviceId,
                    business = reject,
                    correlationId = correlationId,
                ).getOrThrow()
            }
            fileTransferProtocols.remove(sessionId, protocol)
        }
    }

    fun startLanPairing(deviceId: String) {
        scope.launch {
            val identity = deviceRepository.localDeviceIdentity() ?: return@launch
            val endpoint = lanRuntimeState.endpoint(deviceId) ?: return@launch
            if (swimMembership.memberState(deviceId) != MemberState.Alive || lanTrustStore.isLanTrusted(deviceId)) {
                return@launch
            }
            prepareLanPairing(deviceId)
            lanWebSocketClient.connect(
                identity = identity,
                deviceId = deviceId,
                ip = endpoint.ip,
                port = endpoint.port,
                allowPairing = true,
                listener = lanClientListener,
            )
        }
    }

    suspend fun createPairString(legacy: Boolean = false): Result<String> = runCatching {
        val identity = deviceRepository.localDeviceIdentity()
            ?: error(REASON_PAIR_STRING_LOCAL_IDENTITY_UNAVAILABLE)
        lanWebSocketServer.createPairString(identity, legacy)
    }

    suspend fun startPairStringPairing(value: String): Result<Unit> = runCatching {
        val pairString = pairStringStore.parse(value)
        val identity = deviceRepository.localDeviceIdentity()
            ?: error(REASON_PAIR_STRING_LOCAL_IDENTITY_UNAVAILABLE)
        val endpoint = lanRuntimeState.endpoint(pairString.deviceId)
            ?: error(REASON_PAIR_STRING_DEVICE_UNAVAILABLE)
        check(swimMembership.memberState(pairString.deviceId) == MemberState.Alive) {
            REASON_PAIR_STRING_DEVICE_UNAVAILABLE
        }
        check(!lanTrustStore.isLanTrusted(pairString.deviceId)) {
            REASON_PAIR_STRING_ALREADY_TRUSTED
        }
        prepareLanPairing(pairString.deviceId)
        lanWebSocketClient.connect(
            identity = identity,
            deviceId = pairString.deviceId,
            ip = endpoint.ip,
            port = endpoint.port,
            allowPairing = true,
            pairString = pairString,
            listener = lanClientListener,
        )
    }

    fun cancelLanPairing(deviceId: String) {
        scope.launch {
            disconnectLanPeer(deviceId)
        }
    }

    fun dropCloudForDeveloper(): Boolean = cloudWebSocketClient.dropConnection()

    fun dropLanForDeveloper(deviceId: String): Boolean {
        val client = lanWebSocketClient.dropConnection(deviceId)
        val server = lanWebSocketServer.dropConnection(deviceId)
        return client || server
    }

    suspend fun disconnectLanPeer(deviceId: String) {
        lanWebSocketClient.disconnect(deviceId)
        lanWebSocketServer.disconnect(deviceId)
        handleLanPeerDisconnected(deviceId)
    }

    private suspend fun prepareLanPairing(deviceId: String) {
        disconnectLanPeer(deviceId)
        synchronized(lanPeerLock) {
            devicePageLanConnections.add(deviceId)
        }
    }

    fun clearLanConnectionError() {
        _lanConnectionError.value = null
    }

    private suspend fun handleFileAccept(fromDeviceId: String, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileAcceptPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (transfer.deviceId != fromDeviceId) {
            return
        }
        fileTransferRepository.save(
            transfer.copy(
                status = "accepted",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        val outgoing = outgoingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V2 }
            ?: return
        val endpoint = lanRuntimeState.endpoint(fromDeviceId)
        if (endpoint != null && swimMembership.memberState(fromDeviceId) in setOf(MemberState.Alive, MemberState.Suspect)) {
            var opened = false
            lanWebSocketClient.connectTransfer(
                sessionId = payload.sessionId,
                token = payload.transferToken,
                ip = endpoint.ip,
                port = endpoint.port,
                listener = object : LanWebSocketClient.TransferListener {
                    override fun onOpen(connection: TransferConnection) {
                        opened = true
                        outgoing.transferConnection = connection
                        scope.launch { sendLanFileData(payload.sessionId, outgoing, connection) }
                    }

                    override fun onFrame(frame: FileDataFrame) {
                        scope.launch { handleOutgoingTransferFrame(payload.sessionId, frame) }
                    }

                    override fun onClosed(reason: String) {
                        scope.launch {
                            val transfer = fileTransferRepository.get(payload.sessionId) ?: return@launch
                            if (transfer.status == "completed" || transfer.status == "cancelled") {
                                return@launch
                            }
                            if (!opened || (transfer.status == "sending" && !outgoing.finishSent)) {
                                val message = if (reason.isNotBlank()) {
                                    localizedTransferError(R.string.err_transfer_lan_failed_format, reason)
                                } else {
                                    localizedTransferError(R.string.err_transfer_lan_failed)
                                }
                                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, message)
                            }
                        }
                    }
                },
            )
            return
        }

        sendRelayFileData(payload.sessionId, outgoing)
    }

    private suspend fun handleFileV3Accept(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileV3AcceptPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        val outgoing = outgoingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V3 }
            ?: return
        if (transfer.deviceId != fromDeviceId) {
            return
        }
        if (transfer.status != "offered") {
            return
        }
        if (outgoing.controlRoute != route) {
            cancelTransfer(
                payload.sessionId,
                REASON_TRANSFER_GENERIC,
                localizedTransferError(R.string.err_transfer_route_mismatch),
            )
            return
        }
        fileTransferRepository.save(
            transfer.copy(
                status = "accepted",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        outgoing.lastActivityAt = System.currentTimeMillis()
        if (route == "lan") {
            val token = payload.transferToken?.takeIf(::isValidTransferToken) ?: run {
                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Invalid LAN transfer token")
                return
            }
            val fingerprint = runCatching {
                lanWebSocketServer.registerFileV3Transfer(
                    sessionId = payload.sessionId,
                    token = token,
                    localUri = outgoing.localUri,
                    fileSize = transfer.fileSize,
                    onProgress = { transferredBytes ->
                        scope.launch {
                            reportFileV3LanUploadProgress(payload.sessionId, transferredBytes)
                        }
                    },
                )
            }.getOrElse { error ->
                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, error.message ?: "HTTPS endpoint could not start")
                return
            }
            fileTransferRepository.save(
                transfer.copy(
                    status = "sending",
                    route = "lan",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            runCatching {
                sendFileV3Control(
                    targetDeviceId = fromDeviceId,
                    controlRoute = route,
                    business = BusinessEnvelope(
                        type = FILE_V3_READY_TYPE,
                        payload = json.encodeToJsonElement(
                            FileV3ReadyPayload(
                                sessionId = payload.sessionId,
                                certFingerprint = fingerprint,
                            ),
                        ),
                    ),
                )
            }.onFailure { error ->
                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, error.message ?: "HTTPS endpoint is unavailable")
            }
            scheduleFileV3ReadyTimeout(payload.sessionId)
            return
        }
        if (route != "cloud" || payload.transferToken != null) {
            cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Relay transfer must not include a token")
            return
        }
        runCatching { sendRelayFileData(payload.sessionId, outgoing) }
            .onFailure { error ->
                cancelTransfer(
                    payload.sessionId,
                    REASON_TRANSFER_GENERIC,
                    error.message ?: "Relay transfer could not start",
                )
            }
    }

    private suspend fun sendLanFileData(
        sessionId: String,
        outgoing: OutgoingTransferState,
        connection: TransferConnection,
    ) {
        val transfer = fileTransferRepository.get(sessionId) ?: return
        fileTransferRepository.save(
            transfer.copy(
                status = "sending",
                route = "lan",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        sendBusinessMessage(
            targetDeviceId = outgoing.deviceId,
            business = BusinessEnvelope(
                type = FILE_READY_TYPE,
                payload = json.encodeToJsonElement(FileReadyPayload(sessionId)),
            ),
        ).getOrElse {
            cancelTransfer(sessionId, REASON_TRANSFER_GENERIC, it.message ?: "File route is unavailable")
            return
        }
        val uri = Uri.parse(outgoing.localUri)
        var index = 0u
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(outgoing.chunkSize)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) {
                    break
                }
                if (!waitForSendWindow(sessionId, index.toLong(), LAN_SEND_WINDOW_CHUNKS)) {
                    cancelTransfer(
                        sessionId,
                        REASON_TRANSFER_GENERIC,
                        localizedTransferError(R.string.err_transfer_timeout),
                    )
                    return
                }
                val chunk = buffer.copyOf(read)
                check(connection.send(FileDataFrame.chunk(index, chunk))) { "LAN transfer send failed" }
                index += 1u
            }
        } ?: error("file is unavailable")
        check(connection.send(FileDataFrame.finish(index))) { "LAN transfer finish failed" }
        outgoing.finishSent = true
    }

    private suspend fun sendRelayFileData(sessionId: String, outgoing: OutgoingTransferState) {
        val transfer = fileTransferRepository.get(sessionId) ?: return
        fileTransferRepository.save(
            transfer.copy(
                status = "sending",
                route = "cloud",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        if (outgoing.protocol == FileTransferProtocol.V3) {
            watchFileV3RelayOutgoing(sessionId)
        }
        val encoder = Base64.getEncoder()
        val uri = Uri.parse(outgoing.localUri)
        var index = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(outgoing.chunkSize)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) {
                    break
                }
                val windowSize = if (outgoing.protocol == FileTransferProtocol.V3) {
                    FILE_V3_RELAY_SEND_WINDOW_CHUNKS
                } else {
                    RELAY_SEND_WINDOW_CHUNKS
                }
                if (!waitForSendWindow(sessionId, index, windowSize)) {
                    cancelTransfer(
                        sessionId,
                        REASON_TRANSFER_GENERIC,
                        localizedTransferError(R.string.err_transfer_timeout),
                    )
                    return
                }
                val data = encoder.encodeToString(buffer.copyOf(read))
                sendViaCloud(
                    outgoing.deviceId,
                    BusinessEnvelope(
                        type = outgoing.protocol.chunkType,
                        payload = json.encodeToJsonElement(
                            FileChunkPayload(
                                sessionId = sessionId,
                                chunkIndex = index,
                                data = data,
                            ),
                        ),
                    ),
                ).getOrElse {
                    CoLinkLog.w(
                        "Transfer",
                        "relay chunk send failed session=${CoLinkLog.shortId(sessionId)} index=$index",
                        it,
                    )
                    cancelTransfer(sessionId, REASON_TRANSFER_GENERIC, it.message ?: "Cloud connection is not ready")
                    return
                }
                if (outgoing.protocol == FileTransferProtocol.V3) {
                    outgoing.lastActivityAt = System.currentTimeMillis()
                }
                index += 1
            }
        } ?: error("file is unavailable")
        if (outgoing.protocol == FileTransferProtocol.V3) {
            sendViaCloud(
                outgoing.deviceId,
                BusinessEnvelope(
                    type = FILE_V3_FINISH_TYPE,
                    payload = json.encodeToJsonElement(
                        FileFinishPayload(
                            sessionId = sessionId,
                            totalChunks = index,
                        ),
                    ),
                ),
            ).getOrElse {
                cancelTransfer(sessionId, REASON_TRANSFER_GENERIC, it.message ?: "Cloud connection is not ready")
                return
            }
            outgoing.lastActivityAt = System.currentTimeMillis()
        }
        outgoing.finishSent = true
        if (outgoing.protocol == FileTransferProtocol.V3) {
            scheduleFileV3DoneTimeout(sessionId)
        }
    }

    private suspend fun handleFileReady(fromDeviceId: String, business: BusinessEnvelope) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileReadyPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (transfer.deviceId != fromDeviceId || transfer.status != "receiving") {
            return
        }
        val state = incomingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V2 }
        if (state != null) {
            state.route = "lan"
        }
        fileTransferRepository.save(
            transfer.copy(
                route = "lan",
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun handleFileV3Ready(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
    ) {
        if (route != "lan") {
            return
        }
        val payload = runCatching {
            json.decodeFromJsonElement(FileV3ReadyPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val state = incomingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V3 }
            ?: return
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (
            transfer.deviceId != fromDeviceId ||
            transfer.status != "receiving" ||
            state.route != "lan" ||
            transfer.route != "lan" ||
            state.readyReceived
        ) {
            return
        }
        val endpoint = lanRuntimeState.endpoint(fromDeviceId) ?: run {
            cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "LAN endpoint is unavailable")
            return
        }
        state.readyReceived = true
        state.route = "lan"
        fileTransferRepository.save(
            transfer.copy(
                route = "lan",
                updatedAt = System.currentTimeMillis(),
            ),
        )
        val token = state.transferToken ?: run {
            cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "LAN transfer token is unavailable")
            return
        }
        scope.launch {
            val result = lanWebSocketClient.downloadFileV3(
                sessionId = payload.sessionId,
                token = token,
                ip = endpoint.ip,
                port = endpoint.port,
                certFingerprint = payload.certFingerprint,
                destination = state.tempFile,
                expectedFileSize = transfer.fileSize,
                onProgress = { transferredBytes ->
                    reportFileV3LanDownloadProgress(payload.sessionId, state, transferredBytes)
                },
            )
            result.onSuccess {
                finishIncomingTransfer(payload.sessionId, state, transfer)
            }.onFailure { error ->
                cancelTransfer(
                    payload.sessionId,
                    REASON_TRANSFER_GENERIC,
                    error.message ?: "HTTPS file download failed",
                )
            }
        }
    }

    private suspend fun handleFileV3Finish(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
    ) {
        if (route != "cloud") {
            return
        }
        val payload = runCatching {
            json.decodeFromJsonElement(FileFinishPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        val state = incomingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V3 }
        if (state == null) {
            resendCompletedFileV3Done(payload.sessionId, fromDeviceId, route)
            return
        }
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (transfer.deviceId != fromDeviceId || state.route != "cloud") {
            cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Invalid relay transfer finish")
            return
        }
        if (payload.totalChunks < 0) {
            cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Invalid relay transfer finish")
            return
        }
        state.frameMutex.withLock {
            if (incomingTransfers[payload.sessionId] !== state) {
                return@withLock
            }
            if (state.finishReceived && state.expectedChunks != payload.totalChunks) {
                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Relay transfer finish changed totalChunks")
                return@withLock
            }
            state.expectedChunks = payload.totalChunks
            state.finishReceived = true
            val now = System.currentTimeMillis()
            state.lastActivityAt = now
            if (state.receivedChunks < state.expectedChunks) {
                if (state.gapDetectedAt == null) {
                    state.gapDetectedAt = now
                }
            }
            val updatedTransfer = transfer.copy(
                totalChunks = payload.totalChunks,
                updatedAt = now,
            )
            fileTransferRepository.save(updatedTransfer)
            if (state.receivedChunks == state.expectedChunks) {
                finishIncomingTransfer(payload.sessionId, state, updatedTransfer)
            } else if (state.receivedChunks > state.expectedChunks) {
                cancelTransfer(payload.sessionId, REASON_TRANSFER_GENERIC, "Relay transfer contains too many chunks")
            }
        }
    }

    private suspend fun handleFileChunk(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileChunkPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (protocol == FileTransferProtocol.V3 && route != "cloud") {
            return
        }
        val state = incomingTransfers[payload.sessionId]
            ?.takeIf { it.protocol == protocol }
            ?: return
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (
            transfer.deviceId != fromDeviceId ||
            (protocol == FileTransferProtocol.V3 && state.route != "cloud")
        ) {
            return
        }
        val bytes = runCatching { Base64.getDecoder().decode(payload.data) }.getOrNull() ?: return
        state.frameMutex.withLock {
            if (incomingTransfers[payload.sessionId] !== state) {
                return@withLock
            }
            state.route = route
            processIncomingChunk(
                sessionId = payload.sessionId,
                state = state,
                transfer = transfer,
                chunkIndex = payload.chunkIndex,
                bytes = bytes,
                finishWhenComplete = protocol == FileTransferProtocol.V2,
            )
        }
    }

    private suspend fun handleFileAck(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileAckPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (
            protocol == FileTransferProtocol.V3 &&
            (route != "cloud" || !isValidFileV3OutgoingControl(payload.sessionId, fromDeviceId, route))
        ) {
            return
        }
        processFileAck(payload.sessionId, payload.nextExpectedIndex, protocol)
    }

    private suspend fun handleFileRetransmit(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        lan: Boolean,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileRetransmitPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (
            protocol == FileTransferProtocol.V3 &&
            (route != "cloud" || !isValidFileV3OutgoingControl(payload.sessionId, fromDeviceId, route))
        ) {
            return
        }
        retransmitFileChunk(payload.sessionId, payload.chunkIndex, lan, protocol)
    }

    private suspend fun handleFileReject(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileRejectPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (fileTransferProtocols[payload.sessionId] != protocol) {
            return
        }
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (protocol == FileTransferProtocol.V3 && !isValidFileV3OutgoingControl(payload.sessionId, fromDeviceId, route)) {
            return
        }
        outgoingTransfers.remove(payload.sessionId)?.transferConnection?.close()
        ackSignals.remove(payload.sessionId)?.complete(Unit)
        cleanupFileTransferEndpoint(payload.sessionId, protocol)
        fileTransferProtocols.remove(payload.sessionId, protocol)
        fileTransferRepository.save(
            transfer.copy(
                status = "rejected",
                error = transferRecordError(payload.reason, payload.message),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun handleFileCancel(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileCancelPayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (fileTransferProtocols[payload.sessionId] != protocol) {
            return
        }
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (protocol == FileTransferProtocol.V3 && !isValidFileV3Control(payload.sessionId, fromDeviceId, route)) {
            return
        }
        incomingTransfers.remove(payload.sessionId)?.let { removed ->
            closeIncomingOutput(removed)
            removed.tempFile.delete()
        }
        outgoingTransfers.remove(payload.sessionId)
        ackSignals.remove(payload.sessionId)?.complete(Unit)
        cleanupFileTransferEndpoint(payload.sessionId, protocol)
        fileTransferProtocols.remove(payload.sessionId, protocol)
        fileTransferRepository.save(
            transfer.copy(
                status = "cancelled",
                error = transferRecordError(payload.reason, payload.message),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun handleFileDone(
        fromDeviceId: String,
        business: BusinessEnvelope,
        route: String,
        protocol: FileTransferProtocol,
    ) {
        val payload = runCatching {
            json.decodeFromJsonElement(FileDonePayload.serializer(), business.payload)
        }.getOrNull() ?: return
        if (fileTransferProtocols[payload.sessionId] != protocol) {
            return
        }
        val transfer = fileTransferRepository.get(payload.sessionId) ?: return
        if (protocol == FileTransferProtocol.V3 && !isValidFileV3OutgoingControl(payload.sessionId, fromDeviceId, route)) {
            return
        }
        outgoingTransfers.remove(payload.sessionId)?.transferConnection?.close()
        incomingTransfers.remove(payload.sessionId)
        ackSignals.remove(payload.sessionId)?.complete(Unit)
        cleanupFileTransferEndpoint(payload.sessionId, protocol)
        fileTransferProtocols.remove(payload.sessionId, protocol)
        fileTransferRepository.save(
            transfer.copy(
                status = if (payload.success) "completed" else "failed",
                transferredBytes = if (payload.success) transfer.fileSize else transfer.transferredBytes,
                error = transferRecordError(payload.reason, payload.message),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun localizedTransferError(@StringRes resId: Int, vararg args: Any): String =
        LocaleHelper.localized(context).getString(resId, *args)

    private fun transferErrorMessage(reason: String): String =
        when (reason) {
            REASON_TRANSFER_USER_CANCELLED -> localizedTransferError(R.string.err_transfer_user_cancelled)
            REASON_TRANSFER_USER_REJECTED -> localizedTransferError(R.string.err_transfer_user_rejected)
            REASON_TRANSFER_CHECKSUM_MISMATCH -> localizedTransferError(R.string.err_transfer_checksum_mismatch)
            REASON_TRANSFER_GENERIC -> localizedTransferError(R.string.err_transfer_generic)
            else -> reason
        }

    private fun transferRecordError(reason: String?, message: String?): String? =
        when {
            reason == null -> message
            reason == REASON_TRANSFER_GENERIC -> {
                if (message.isNullOrBlank()) {
                    localizedTransferError(R.string.err_transfer_generic)
                } else {
                    localizedTransferError(R.string.err_transfer_generic_format, message)
                }
            }
            reason.startsWith("colink:") -> reason
            else -> message ?: reason
        }

    private suspend fun sendBusinessMessage(
        targetDeviceId: String,
        business: BusinessEnvelope,
        correlationId: String? = null,
        envelopeId: String? = null,
    ): Result<String> = messageRouter.send(
        targetDeviceId = targetDeviceId,
        business = business,
        sendLan = { sendViaLan(targetDeviceId, business, correlationId, envelopeId) },
        sendCloud = { sendViaCloud(targetDeviceId, business, correlationId, envelopeId) },
    )

    private fun fileV3TerminalKey(type: String, sessionId: String): String = "$type:$sessionId"

    private fun rememberFileV3TerminalControl(
        sessionId: String,
        targetDeviceId: String,
        controlRoute: String,
        business: BusinessEnvelope,
    ) {
        val key = fileV3TerminalKey(business.type, sessionId)
        val expiresAt = System.currentTimeMillis() + FILE_V3_TERMINAL_RETRY_WINDOW_MILLIS
        fileV3TerminalControls[key] = FileV3TerminalControlState(
            sessionId = sessionId,
            deviceId = targetDeviceId,
            route = controlRoute,
            message = business,
            expiresAt = expiresAt,
        )
        scope.launch {
            delay(FILE_V3_TERMINAL_RETRY_WINDOW_MILLIS)
            val pending = fileV3TerminalControls[key]
            if (pending?.expiresAt == expiresAt && fileV3TerminalControls.remove(key, pending)) {
                CoLinkLog.w(
                    "Transfer",
                    "stopped retrying v3 terminal control session=${CoLinkLog.shortId(sessionId)} type=${business.type}",
                )
            }
        }
    }

    private suspend fun sendFileV3TerminalControl(
        sessionId: String,
        targetDeviceId: String,
        controlRoute: String,
        business: BusinessEnvelope,
    ) {
        rememberFileV3TerminalControl(sessionId, targetDeviceId, controlRoute, business)
        runCatching { sendFileV3Control(targetDeviceId, controlRoute, business) }
            .onFailure { error ->
                CoLinkLog.w(
                    "Transfer",
                    "v3 terminal control deferred session=${CoLinkLog.shortId(sessionId)} route=$controlRoute",
                    error,
                )
            }
    }

    private suspend fun retryFileV3TerminalControls(route: String, deviceId: String? = null) {
        val now = System.currentTimeMillis()
        fileV3TerminalControls.entries.removeIf { it.value.expiresAt <= now }
        fileV3TerminalControls.values
            .filter { it.route == route && (deviceId == null || it.deviceId == deviceId) }
            .forEach { pending ->
                runCatching { sendFileV3Control(pending.deviceId, pending.route, pending.message) }
                    .onFailure { error ->
                        CoLinkLog.d(
                            "Transfer",
                            "v3 terminal control retry pending session=${CoLinkLog.shortId(pending.sessionId)} route=${pending.route}: ${error.message}",
                        )
                    }
            }
    }

    private suspend fun resendCompletedFileV3Done(
        sessionId: String,
        deviceId: String,
        route: String,
    ): Boolean {
        val pending = fileV3TerminalControls[fileV3TerminalKey(FILE_V3_DONE_TYPE, sessionId)]
            ?.takeIf {
                it.deviceId == deviceId && it.route == route && it.expiresAt > System.currentTimeMillis()
            }
            ?: return false
        runCatching { sendFileV3Control(deviceId, route, pending.message) }
            .onFailure { error ->
                CoLinkLog.d(
                    "Transfer",
                    "repeated v3 done remains pending session=${CoLinkLog.shortId(sessionId)}: ${error.message}",
                )
            }
        return true
    }

    private suspend fun sendFileV3Control(
        targetDeviceId: String,
        controlRoute: String,
        business: BusinessEnvelope,
        correlationId: String? = null,
    ): String =
        when (controlRoute) {
            "lan" -> {
                check(trySendViaExistingLan(targetDeviceId, business, correlationId)) {
                    "AEAD-protected LAN control connection is unavailable"
                }
                "lan"
            }

            "cloud" -> sendViaCloud(targetDeviceId, business, correlationId).getOrThrow()
            else -> error("invalid file transfer control route")
        }

    private suspend fun cleanupFileTransferEndpoint(
        sessionId: String,
        protocol: FileTransferProtocol,
    ) {
        if (protocol == FileTransferProtocol.V3) {
            lanWebSocketServer.unregisterFileV3Transfer(sessionId)
        } else {
            lanWebSocketServer.unregisterTransfer(sessionId)
        }
    }

    private fun isValidFileV3OutgoingControl(sessionId: String, fromDeviceId: String, route: String): Boolean {
        val outgoing = outgoingTransfers[sessionId] ?: return false
        return outgoing.protocol == FileTransferProtocol.V3 &&
            outgoing.deviceId == fromDeviceId &&
            outgoing.controlRoute == route
    }

    private fun isValidFileV3Control(sessionId: String, fromDeviceId: String, route: String): Boolean {
        if (isValidFileV3OutgoingControl(sessionId, fromDeviceId, route)) {
            return true
        }
        val incoming = incomingTransfers[sessionId] ?: return false
        return incoming.protocol == FileTransferProtocol.V3 &&
            incoming.deviceId == fromDeviceId &&
            incoming.route == route
    }

    private fun generateTransferToken(): String =
        ByteArray(32)
            .also(SecureRandom()::nextBytes)
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun isValidTransferToken(token: String): Boolean =
        token.length == 43 && token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private suspend fun routeForDevice(deviceId: String): String {
        val reachable = lanRuntimeState.peer(deviceId)?.isReachable == true
        return if (reachable) "lan" else "cloud"
    }

    private val lanClientListener =
        object : LanWebSocketClient.Listener {
            override fun onConnected(deviceId: String) {
                CoLinkLog.i("LAN", "outbound peer connected device=${CoLinkLog.shortId(deviceId)}")
                scope.launch {
                    handleLanPeerConnected(deviceId)
                }
            }

            override fun onPeerP2pVersion(deviceId: String, version: String) {
                rememberPeerProtocolVersions(deviceId = deviceId, p2pVersion = version)
            }

            override fun onPeerBusinessVersion(deviceId: String, version: String) {
                rememberPeerProtocolVersions(deviceId = deviceId, businessVersion = version)
            }

            override fun onMessage(
                fromDeviceId: String,
                envelopeId: String,
                correlationId: String?,
                message: BusinessEnvelope,
            ) {
                CoLinkLog.d(
                    "LAN",
                    "received outbound peer message device=${CoLinkLog.shortId(fromDeviceId)} type=${message.type}",
                )
                scope.launch {
                    saveInboundBusinessMessage(fromDeviceId, envelopeId, correlationId, message, "lan")
                }
            }

            override fun onConnectionFailed(deviceId: String, reason: String) {
                CoLinkLog.w("LAN", "outbound peer connection failed device=${CoLinkLog.shortId(deviceId)} reason=$reason")
                val localizedContext = LocaleHelper.localized(context)
                val showDevicePageError = synchronized(lanPeerLock) {
                    devicePageLanConnections.remove(deviceId)
                }
                if (showDevicePageError) {
                    _lanConnectionError.value = localizedContext.getString(
                        R.string.lan_connection_failed_message,
                        lanFailureReasonText(reason),
                    )
                }
                failPendingLanSends(deviceId, reason)
            }

            override fun onDisconnected(deviceId: String) {
                CoLinkLog.w("LAN", "outbound peer disconnected device=${CoLinkLog.shortId(deviceId)}")
                scope.launch {
                    handleLanPeerDisconnected(deviceId)
                }
            }

            override fun onKeyChanged(deviceId: String, name: String) {
                CoLinkLog.w("LAN", "outbound peer key changed device=${CoLinkLog.shortId(deviceId)} name=$name")
                scope.launch { handleLanKeyChanged(deviceId, name) }
            }
        }

    private suspend fun handleTransferFrame(sessionId: String, frame: FileDataFrame) {
        val state = incomingTransfers[sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V2 }
            ?: return
        state.frameMutex.withLock {
            if (incomingTransfers[sessionId] !== state) {
                return
            }
            handleTransferFrameLocked(sessionId, frame, state)
        }
    }

    private suspend fun handleTransferFrameLocked(
        sessionId: String,
        frame: FileDataFrame,
        state: IncomingTransferState,
    ) {
        val transfer = fileTransferRepository.get(sessionId) ?: return
        when (frame.kind) {
            FileDataFrameKind.Chunk -> {
                state.route = "lan"
                processIncomingChunk(
                    sessionId = sessionId,
                    state = state,
                    transfer = transfer.copy(route = "lan"),
                    chunkIndex = frame.index.toLong(),
                    bytes = frame.payload,
                    finishWhenComplete = false,
                )
            }

            FileDataFrameKind.Finish -> {
                state.finishReceived = true
                if (state.receivedChunks < state.expectedChunks) {
                    sendRetransmit(
                        state.deviceId,
                        sessionId,
                        state.receivedChunks,
                        lan = true,
                        protocol = FileTransferProtocol.V2,
                    )
                } else {
                    finishIncomingTransfer(sessionId, state, transfer.copy(route = "lan"))
                }
            }

            FileDataFrameKind.Cancel -> {
                val reason = frame.payload.decodeToString().ifBlank { "cancelled" }
                incomingTransfers.remove(sessionId)
                lanWebSocketServer.unregisterTransfer(sessionId)
                fileTransferProtocols.remove(sessionId, FileTransferProtocol.V2)
                closeIncomingOutput(state)
                state.tempFile.delete()
                fileTransferRepository.save(
                    transfer.copy(
                        status = "cancelled",
                        error = reason,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }

            FileDataFrameKind.Ack -> processFileAck(sessionId, frame.index.toLong(), FileTransferProtocol.V2)
            FileDataFrameKind.Retransmit -> retransmitFileChunk(
                sessionId = sessionId,
                chunkIndex = frame.index.toLong(),
                lan = true,
                protocol = FileTransferProtocol.V2,
            )
        }
    }

    private suspend fun handleOutgoingTransferFrame(sessionId: String, frame: FileDataFrame) {
        if (outgoingTransfers[sessionId]?.protocol != FileTransferProtocol.V2) {
            return
        }
        when (frame.kind) {
            FileDataFrameKind.Ack -> processFileAck(sessionId, frame.index.toLong(), FileTransferProtocol.V2)
            FileDataFrameKind.Retransmit -> retransmitFileChunk(
                sessionId,
                frame.index.toLong(),
                lan = true,
                protocol = FileTransferProtocol.V2,
            )
            FileDataFrameKind.Cancel -> {
                val reason = frame.payload.decodeToString().ifBlank { "cancelled" }
                val transfer = fileTransferRepository.get(sessionId) ?: return
                outgoingTransfers.remove(sessionId)?.transferConnection?.close()
                ackSignals.remove(sessionId)?.complete(Unit)
                fileTransferRepository.save(
                    transfer.copy(
                        status = "cancelled",
                        error = reason,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }

            FileDataFrameKind.Chunk,
            FileDataFrameKind.Finish,
            -> Unit
        }
    }

    private suspend fun finishIncomingTransfer(
        sessionId: String,
        state: IncomingTransferState,
        transfer: FileTransfer,
    ) {
        closeIncomingOutput(state)
        val localizedContext = LocaleHelper.localized(context)
        val dataComplete = if (state.protocol == FileTransferProtocol.V3 && state.route == "lan") {
            state.tempFile.length() == transfer.fileSize
        } else {
            state.receivedChunks == state.expectedChunks && state.receivedBytes == transfer.fileSize
        }
        val verifyingTransfer = if (dataComplete) {
            transfer.copy(
                status = "verifying",
                transferredBytes = transfer.fileSize,
                updatedAt = System.currentTimeMillis(),
            ).also { fileTransferRepository.save(it) }
        } else {
            transfer
        }
        val checksumMatches = dataComplete && runCatching {
            state.tempFile.matchesFileChecksum(transfer.checksum)
        }.getOrDefault(false)
        val success = dataComplete && checksumMatches
        val reason = when {
            success -> null
            !dataComplete -> REASON_TRANSFER_GENERIC
            else -> REASON_TRANSFER_CHECKSUM_MISMATCH
        }
        val message = when {
            success -> null
            !dataComplete -> localizedTransferError(R.string.err_transfer_size_mismatch)
            else -> transferErrorMessage(REASON_TRANSFER_CHECKSUM_MISMATCH)
        }
        var commitError: String? = null
        val finalUri = if (success) {
            runCatching {
                state.uploadDestination?.let { destination ->
                    localFilesystem.commitUpload(destination, state.tempFile)
                } ?: saveReceivedFileToDownloads(state.tempFile, verifyingTransfer.fileName)
                    ?: error("Could not save received file")
            }.onFailure { error ->
                commitError = error.message ?: "Could not save received file"
                state.tempFile.delete()
            }.getOrNull()
        } else {
            state.tempFile.delete()
            null
        }
        val completed = success && finalUri != null
        val finalReason = if (completed) null else reason ?: REASON_TRANSFER_GENERIC
        val finalMessage = if (completed) null else commitError ?: message ?: "Could not save received file"
        fileTransferRepository.save(
            verifyingTransfer.copy(
                status = if (completed) "completed" else "failed",
                transferredBytes = if (completed) verifyingTransfer.fileSize else transfer.transferredBytes,
                localUri = finalUri ?: verifyingTransfer.localUri,
                error = transferRecordError(finalReason, finalMessage),
                updatedAt = System.currentTimeMillis(),
            ),
        )
        incomingTransfers.remove(sessionId)
        cleanupFileTransferEndpoint(sessionId, state.protocol)
        val done = BusinessEnvelope(
            type = state.protocol.doneType,
            payload = json.encodeToJsonElement(
                FileDonePayload(
                    sessionId = sessionId,
                    success = completed,
                    reason = finalReason,
                    message = finalMessage,
                ),
            ),
        )
        if (state.protocol == FileTransferProtocol.V3) {
            sendFileV3TerminalControl(sessionId, state.deviceId, state.route, done)
        } else {
            sendBusinessMessage(targetDeviceId = state.deviceId, business = done)
        }
        fileTransferProtocols.remove(sessionId, state.protocol)
        notifyEvent(
            deviceId = state.deviceId,
            title = if (completed) {
                localizedContext.getString(R.string.notification_file_received_title)
            } else {
                localizedContext.getString(R.string.notification_file_transfer_failed_title)
            },
            text = verifyingTransfer.fileName,
        )
    }

    private val lanListener =
        object : LanWebSocketServer.Listener {
            override fun onConnected(deviceId: String) {
                CoLinkLog.i("LAN", "inbound peer connected device=${CoLinkLog.shortId(deviceId)}")
                scope.launch {
                    handleLanPeerConnected(deviceId)
                }
            }

            override fun onPeerP2pVersion(deviceId: String, version: String) {
                rememberPeerProtocolVersions(deviceId = deviceId, p2pVersion = version)
            }

            override fun onPeerBusinessVersion(deviceId: String, version: String) {
                rememberPeerProtocolVersions(deviceId = deviceId, businessVersion = version)
            }

            override fun onMessage(
                fromDeviceId: String,
                envelopeId: String,
                correlationId: String?,
                message: BusinessEnvelope,
            ) {
                CoLinkLog.d(
                    "LAN",
                    "received inbound peer message device=${CoLinkLog.shortId(fromDeviceId)} type=${message.type}",
                )
                scope.launch {
                    saveInboundBusinessMessage(fromDeviceId, envelopeId, correlationId, message, "lan")
                }
            }

            override fun onDisconnected(deviceId: String) {
                CoLinkLog.w("LAN", "inbound peer disconnected device=${CoLinkLog.shortId(deviceId)}")
                scope.launch {
                    handleLanPeerDisconnected(deviceId)
                }
            }

            override fun onKeyChanged(deviceId: String, name: String) {
                CoLinkLog.w("LAN", "inbound peer key changed device=${CoLinkLog.shortId(deviceId)} name=$name")
                scope.launch { handleLanKeyChanged(deviceId, name) }
            }

            override fun onTransferConnected(sessionId: String) = Unit

            override fun onTransferFrame(sessionId: String, frame: FileDataFrame) {
                CoLinkLog.d("Transfer", "received LAN transfer frame session=${CoLinkLog.shortId(sessionId)} kind=${frame.kind}")
                scope.launch { handleTransferFrame(sessionId, frame) }
            }

            override fun onTransferClosed(sessionId: String) {
                CoLinkLog.w("Transfer", "LAN transfer closed session=${CoLinkLog.shortId(sessionId)}")
                scope.launch {
                    val transfer = fileTransferRepository.get(sessionId) ?: return@launch
                    if (transfer.status == "receiving") {
                        fileTransferRepository.save(
                            transfer.copy(
                                status = "failed",
                                error = localizedTransferError(R.string.err_transfer_connection_closed),
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                    incomingTransfers.remove(sessionId)
                }
            }

            override fun onCameraConnected(sessionId: String) {
                cameraHostDataConnections.add(sessionId)
                cameraPendingLanReady.remove(sessionId)?.let { (deviceId, payload) ->
                    applyCameraReady(deviceId, payload)
                }
            }

            override fun onCameraFrame(sessionId: String, frame: CameraDataFrame) = Unit

            override fun onCameraClosed(sessionId: String) {
                if (!cameraHostDataConnections.remove(sessionId)) return
                val v2 = sessionId in cameraHostV2Sessions
                val transport = cameraHostTransports[sessionId]
                if (v2 && transport != "lan") {
                    CoLinkLog.i(
                        "Camera",
                        "host LAN attempt ended before selection session=${CoLinkLog.shortId(sessionId)} transport=$transport",
                    )
                    return
                }
                cameraHostV2Sessions.remove(sessionId)
                cameraHostTransports.remove(sessionId)
                cameraPendingLanReady.remove(sessionId)
                val deviceId = cameraHostDevices.remove(sessionId) ?: return
                cameraStreamHost.close(deviceId, sessionId, v2)
                scope.launch {
                    sendBusinessMessage(
                        deviceId,
                        BusinessEnvelope(
                            if (v2) CAMERA_V2_CLOSE_TYPE else CAMERA_CLOSE_TYPE,
                            json.encodeToJsonElement(
                                CameraClosePayload(
                                    sessionId,
                                    "colink:camera.data_plane_closed.v1",
                                    "Camera data connection closed",
                                ),
                            ),
                        ),
                    )
                }
            }

            override fun onSwimMessage(message: SwimEnvelope, sourceIp: String?) {
                CoLinkLog.d(
                    "SWIM",
                    "received ${message.type} from=${CoLinkLog.shortId(message.payload.from)} sourceIp=$sourceIp gossip=${message.payload.gossip.size}",
                )
                scope.launch { processSwimMessage(message, sourceIp) }
            }

            override fun currentSwimGossip(localDeviceId: String): List<SwimGossip> =
                gossipBatch(localDeviceId)

            override fun currentSwimIncarnation(localDeviceId: String): Long =
                swimMembership.localIncarnation(localDeviceId)
        }

    private fun startLanDiscovery(identity: DeviceIdentity, port: Int) {
        CoLinkLog.i(
            "LAN",
            "starting discovery device=${CoLinkLog.shortId(identity.deviceId)} name=${identity.name}",
        )
        nsdDiscovery.start(
            serviceName = "colink-${identity.deviceId.take(8)}",
            port = port,
            deviceId = identity.deviceId,
            deviceName = identity.name,
            deviceType = identity.type,
            listener = nsdListener,
        )
    }

    private fun lanFailureReasonText(reason: String): String =
        when (reason) {
            "signature invalid",
            "signature_invalid",
            REASON_AUTH_SIGNATURE_INVALID,
            -> LocaleHelper.localized(context).getString(R.string.lan_connection_failed_signature)

            "key_changed",
            REASON_AUTH_KEY_CHANGED,
            -> LocaleHelper.localized(context).getString(R.string.lan_connection_failed_key_changed)

            "user_rejected",
            REASON_PAIRING_USER_REJECTED,
            -> LocaleHelper.localized(context).getString(R.string.lan_connection_failed_user_rejected)

            REASON_PAIR_STRING_INVALID,
            "colink:pairing.identity_mismatch.v1",
            "Pair string is invalid",
            "Receiver identity does not match the pair string",
            -> LocaleHelper.localized(context).getString(R.string.err_pair_qr_invalid)

            REASON_PAIR_STRING_EXPIRED,
            "Pair string has expired",
            -> LocaleHelper.localized(context).getString(R.string.err_pair_qr_expired)

            REASON_PAIR_STRING_UNAVAILABLE,
            "Pair string is unavailable",
            -> LocaleHelper.localized(context).getString(R.string.err_pair_qr_unavailable)

            REASON_PAIR_STRING_DEVICE_UNAVAILABLE ->
                LocaleHelper.localized(context).getString(R.string.err_pair_qr_device_unavailable)

            REASON_PAIR_STRING_ALREADY_TRUSTED ->
                LocaleHelper.localized(context).getString(R.string.err_pair_qr_already_paired)

            REASON_PAIR_STRING_LOCAL_IDENTITY_UNAVAILABLE ->
                LocaleHelper.localized(context).getString(R.string.err_pair_qr_not_ready)

            "LAN device key is not trusted" -> LocaleHelper.localized(context).getString(R.string.lan_connection_failed_untrusted)
            "LAN handshake timed out" -> LocaleHelper.localized(context).getString(R.string.err_pairing_timeout)
            "LAN connection closed" -> LocaleHelper.localized(context).getString(R.string.err_pairing_connection_closed)
            else -> LocaleHelper.localized(context).getString(R.string.lan_connection_failed_unknown)
        }

    private val nsdListener =
        object : NsdDiscovery.Listener {
            override fun onServiceResolved(
                deviceId: String,
                name: String,
                type: String,
                ip: String,
                port: Int,
            ) {
                CoLinkLog.i(
                    "LAN",
                    "resolved service device=${CoLinkLog.shortId(deviceId)} name=$name type=$type ip=$ip port=$port",
                )
                scope.launch {
                    val identity = deviceRepository.localDeviceIdentity() ?: return@launch
                    if (deviceId == identity.deviceId) {
                        return@launch
                    }
                    val endpoint = LanEndpoint(ip, port)
                    val currentPeer = lanRuntimeState.peer(deviceId)
                    val shouldProbe = currentPeer?.endpoint != endpoint || currentPeer?.isReachable != true
                    val normalizedType = type.normalizedDeviceType()
                    lanRuntimeState.updateDiscovery(
                        deviceId = deviceId,
                        endpoint = endpoint,
                        name = name,
                        type = normalizedType ?: "unknown",
                    )
                    if (peersMissingMdnsEndpoint.remove(deviceId)) {
                        CoLinkLog.i(
                            "LAN",
                            "mDNS endpoint recovered device=${CoLinkLog.shortId(deviceId)} ip=$ip port=$port",
                        )
                    }
                    if (!shouldProbe) {
                        return@launch
                    }
                    val response = lanSwimClient.ping(
                        identity = identity,
                        ip = ip,
                        port = port,
                        incarnation = swimMembership.localIncarnation(identity.deviceId),
                        seq = nextSwimSeq(),
                        gossip = gossipBatch(identity.deviceId),
                    ).onFailure { error ->
                        CoLinkLog.w(
                            "SWIM",
                            "discovery ping failed device=${CoLinkLog.shortId(deviceId)} ip=$ip port=$port",
                            error,
                        )
                    }.getOrNull() ?: return@launch
                    if (response.type == "swim.ack" && response.payload.from == deviceId) {
                        normalizedType?.let { deviceType ->
                            deviceRepository.recordLanDeviceType(deviceId, deviceType)
                        }
                        processSwimMessage(response)
                    }
                }
            }

            override fun onServiceLost(deviceId: String) {
                CoLinkLog.w("LAN", "service lost device=${CoLinkLog.shortId(deviceId)}")
                lanRuntimeState.removeDiscovery(deviceId)
            }
        }

    private suspend fun runCloudLoop() {
        var attempt = 0
        while (scope.isActive) {
            if (settingsDataStore.currentSession() == null) {
                _cloudState.value = CloudConnectionState()
                cloudBusinessVersions.clear()
                connectionJob = null
                return
            }
            val closed = CompletableDeferred<String?>()
            val connectionScope = CoroutineScope(
                SupervisorJob(currentCoroutineContext()[Job]) + Dispatchers.IO,
            )
            _cloudState.value =
                CloudConnectionState(
                    status = if (attempt == 0) CloudStatus.Connecting else CloudStatus.Reconnecting,
                    attempt = attempt,
                )

            val ticketResult = ticketProvider.obtainTicket()
            if (ticketResult.isFailure) {
                val error = ticketResult.exceptionOrNull()
                attempt += 1
                _cloudState.value =
                    CloudConnectionState(CloudStatus.Reconnecting, attempt, error?.message)
                delay(backoffDelay(attempt))
                continue
            }
            val ticket = ticketResult.getOrThrow()

            cloudWebSocketClient.connect(
                url = buildWsUrl(ticket.serverUrl, ticket.ticket),
                listener = object : CloudWebSocketClient.Listener {
                    override fun onOpen() {
                        if (!connectionScope.isActive) {
                            return
                        }
                        attempt = 0
                        _cloudState.value = CloudConnectionState(CloudStatus.Connected)
                        CoLinkLog.i("Cloud", "cloud websocket connected")
                        connectionScope.launch {
                            retryFileV3TerminalControls("cloud")
                            val session = authRepository.currentSession().getOrNull() ?: return@launch
                            deviceRepository.ensureDeviceIdentity(session).getOrThrow()
                            deviceRepository.syncPendingDeviceKey(session)
                            deviceRepository.syncDevices(session)
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, message: CloudServerEnvelope) {
                        if (!connectionScope.isActive) {
                            return
                        }
                        CoLinkLog.d("Cloud", "received cloud message type=${message.type} from=${CoLinkLog.shortId(message.from)}")
                        connectionScope.launch { handleCloudMessage(webSocket, message) }
                    }

                    override fun onClosed(reason: String?) {
                        CoLinkLog.w("Cloud", "cloud websocket closed reason=${reason ?: "unknown"}")
                        if (!closed.isCompleted) {
                            closed.complete(reason)
                        }
                    }
                },
            )

            val pingJob = connectionScope.launch {
                while (isActive) {
                    delay(30_000)
                    cloudWebSocketClient.send(
                        CloudClientEnvelope(
                            id = UUID.randomUUID().toString(),
                            type = "ping",
                        ),
                    )
                }
            }
            val deviceSyncJob = connectionScope.launch {
                while (isActive) {
                    delay(CLOUD_DEVICE_SYNC_INTERVAL_MILLIS)
                    val session = authRepository.currentSession().getOrNull() ?: continue
                    runCatching {
                        deviceRepository.syncPendingDeviceKey(session).getOrThrow()
                        deviceRepository.syncDevices(session).getOrThrow()
                    }.onFailure { error ->
                        CoLinkLog.w("Cloud", "periodic device sync failed", error)
                    }
                }
            }

            val reason = closed.await()
            pingJob.cancel()
            deviceSyncJob.cancel()
            connectionScope.cancel()
            cloudBusinessVersions.clear()
            pendingFilesystemUploads.clear()
            deviceRepository.clearCloudPresence()
            attempt += 1
            CoLinkLog.w("Cloud", "cloud loop reconnecting attempt=$attempt reason=${reason ?: "unknown"}")
            _cloudState.value =
                CloudConnectionState(CloudStatus.Reconnecting, attempt, reason)
            delay(backoffDelay(attempt))
        }
    }

    private suspend fun handleCloudMessage(webSocket: WebSocket, message: CloudServerEnvelope) {
        when (message.type) {
            "device.online" -> {
                val payload = rememberCloudBusinessVersion(message)
                message.from?.let { deviceId ->
                    deviceRepository.markCloudPresence(
                        deviceId = deviceId,
                        online = true,
                        name = payload?.name,
                        deviceType = payload?.type,
                    )
                }
            }
            "device.offline" -> {
                message.from?.let { deviceId ->
                    cloudBusinessVersions.remove(deviceId)
                    pendingFilesystemUploads.entries.removeIf { it.value.deviceId == deviceId }
                    closeCameraSessionsForDevice(deviceId)
                    deviceRepository.markCloudPresence(
                        deviceId = deviceId,
                        online = false,
                    )
                }
            }
            "relay", "broadcast" -> {
                val from = message.from ?: return
                val payload = message.payload ?: return
                val business = runCatching {
                    json.decodeFromJsonElement(BusinessEnvelope.serializer(), payload)
                }.getOrNull() ?: return
                saveInboundBusinessMessage(from, message.id, message.correlationId, business, "cloud")
            }
            "notification.push" -> handleCloudPush(webSocket, message)
        }
    }

    private suspend fun handleCloudPush(webSocket: WebSocket, message: CloudServerEnvelope) {
        val pushId = message.id ?: return
        val payload = message.payload ?: return
        val notification = runCatching {
            json.decodeFromJsonElement(PushNotificationPayload.serializer(), payload)
        }.onFailure { error ->
            CoLinkLog.w("Cloud", "failed to decode cloud push notification", error)
        }.getOrNull() ?: return
        notifier.notifyPush(notification)
        cloudWebSocketClient.send(
            webSocket,
            CloudClientEnvelope(
                id = UUID.randomUUID().toString(),
                type = "notification.push-ack",
                correlationId = pushId,
            ),
        )
    }

    private fun rememberCloudBusinessVersion(message: CloudServerEnvelope): DeviceOnlinePayload? {
        val from = message.from ?: return null
        val payload = message.payload ?: return null
        val online = runCatching {
            json.decodeFromJsonElement(DeviceOnlinePayload.serializer(), payload)
        }.getOrNull() ?: return null
        cloudBusinessVersions[from] = online.businessVersion
        rememberPeerProtocolVersions(deviceId = from, businessVersion = online.businessVersion)
        return online
    }

    private fun ensureCloudBusinessCompatible(targetDeviceId: String) {
        val peerVersion = cloudBusinessVersions[targetDeviceId] ?: return
        val compatibility = checkBusinessProtocolVersion(peerVersion)
        check(compatibility.compatible) {
            compatibility.message ?: compatibility.reason ?: "business protocol version incompatible"
        }
    }

    private fun buildWsUrl(serverUrl: String, ticket: String): String {
        val uri = URI(serverUrl.trim())
        val scheme = if (uri.scheme == "https") "wss" else "ws"
        val basePath = uri.rawPath
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() && it != "/" }
            ?: ""
        val encodedTicket = URLEncoder.encode(ticket, Charsets.UTF_8.name())
        val encodedBusinessVersion = URLEncoder.encode(BUSINESS_PROTOCOL_VERSION, Charsets.UTF_8.name())
        val encodedWsVersion = URLEncoder.encode(CLOUD_WEBSOCKET_PROTOCOL_VERSION, Charsets.UTF_8.name())
        return "$scheme://${uri.rawAuthority}$basePath/ws/v1?ticket=$encodedTicket&businessVersion=$encodedBusinessVersion&wsVersion=$encodedWsVersion"
    }

    private fun backoffDelay(attempt: Int): Long =
        cloudBackoffDelay(attempt)

    private fun shouldInitiate(localDeviceId: String, peerDeviceId: String): Boolean =
        localDeviceId < peerDeviceId

    private suspend fun processIncomingChunk(
        sessionId: String,
        state: IncomingTransferState,
        transfer: FileTransfer,
        chunkIndex: Long,
        bytes: ByteArray,
        finishWhenComplete: Boolean,
    ) {
        if (chunkIndex < 0) {
            return
        }
        val isV3Relay = state.protocol == FileTransferProtocol.V3 && state.route == "cloud"
        val now = System.currentTimeMillis()
        if (isV3Relay) {
            state.lastActivityAt = now
            if (state.finishReceived && chunkIndex >= state.expectedChunks) {
                cancelTransfer(sessionId, REASON_TRANSFER_GENERIC, "Relay transfer contains an out-of-range chunk")
                return
            }
        }
        when {
            chunkIndex < state.receivedChunks -> {
                if (isV3Relay) {
                    maybeSendFileV3RelayAck(sessionId, state)
                } else {
                    sendAck(
                        state.deviceId,
                        sessionId,
                        state.receivedChunks,
                        state.route == "lan",
                        state.protocol,
                    )
                }
            }
            chunkIndex > state.receivedChunks -> {
                if (isV3Relay &&
                    chunkIndex - state.receivedChunks <= state.windowSize &&
                    (state.reorderBuffer.containsKey(chunkIndex) ||
                        state.reorderBuffer.size < state.windowSize)
                ) {
                    state.reorderBuffer.putIfAbsent(chunkIndex, bytes)
                }
                if (isV3Relay) {
                    if (state.gapDetectedAt == null) {
                        state.gapDetectedAt = now
                    }
                } else {
                    sendRetransmit(
                        state.deviceId,
                        sessionId,
                        state.receivedChunks,
                        state.route == "lan",
                        state.protocol,
                    )
                }
            }
            else -> {
                appendIncomingChunk(state, bytes)
                if (isV3Relay) {
                    while (true) {
                        val buffered = state.reorderBuffer.remove(state.receivedChunks) ?: break
                        appendIncomingChunk(state, buffered)
                    }
                    state.gapDetectedAt = if (state.reorderBuffer.isEmpty()) null else now
                }
                val current = fileTransferRepository.get(sessionId) ?: transfer
                val nextBytes = state.receivedBytes.coerceAtMost(current.fileSize)
                val complete = if (isV3Relay) {
                    state.finishReceived && state.receivedChunks == state.expectedChunks
                } else {
                    state.receivedChunks == state.expectedChunks
                }
                val ackDue = if (isV3Relay) {
                    state.receivedChunks - state.lastAcknowledgedChunks >= FILE_V3_RELAY_ACK_INTERVAL_CHUNKS
                } else {
                    shouldSendFileAck(state.receivedChunks, state.expectedChunks)
                }
                if (complete || ackDue) {
                    fileTransferRepository.save(
                        current.copy(
                            transferredBytes = nextBytes,
                            route = state.route,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                if (isV3Relay) {
                    maybeSendFileV3RelayAck(sessionId, state)
                } else if (ackDue) {
                    sendAck(
                        state.deviceId,
                        sessionId,
                        state.receivedChunks,
                        state.route == "lan",
                        state.protocol,
                    )
                }
                if (finishWhenComplete && complete) {
                    finishIncomingTransfer(sessionId, state, current.copy(transferredBytes = nextBytes))
                }
                if (!finishWhenComplete && state.finishReceived && !isV3Relay) {
                    if (complete) {
                        finishIncomingTransfer(sessionId, state, current.copy(transferredBytes = nextBytes))
                    } else {
                        sendRetransmit(
                            state.deviceId,
                            sessionId,
                            state.receivedChunks,
                            state.route == "lan",
                            state.protocol,
                        )
                    }
                } else if (isV3Relay && state.finishReceived && complete) {
                    finishIncomingTransfer(sessionId, state, current.copy(transferredBytes = nextBytes))
                }
            }
        }
    }

    private fun scheduleOfferExpiry(sessionId: String) {
        scope.launch {
            delay(FILE_OFFER_TIMEOUT_MILLIS)
            val transfer = fileTransferRepository.get(sessionId) ?: return@launch
            if (transfer.status != "offered") {
                return@launch
            }
            incomingTransfers.remove(sessionId)?.let { expired ->
                closeIncomingOutput(expired)
                expired.tempFile.delete()
            }
            outgoingTransfers.remove(sessionId)
            ackSignals.remove(sessionId)?.complete(Unit)
            fileTransferProtocols.remove(sessionId)
            fileTransferRepository.save(
                transfer.copy(
                    status = "failed",
                    error = localizedTransferError(R.string.err_transfer_offer_expired),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun reportFileV3LanDownloadProgress(
        sessionId: String,
        state: IncomingTransferState,
        transferredBytes: Long,
    ) {
        val now = System.currentTimeMillis()
        val progress = state.frameMutex.withLock {
            if (
                incomingTransfers[sessionId] !== state ||
                    state.protocol != FileTransferProtocol.V3 ||
                    state.route != "lan"
            ) {
                return@withLock null
            }
            val transfer = fileTransferRepository.get(sessionId) ?: return@withLock null
            if (
                transfer.status != "receiving" ||
                    transfer.route != "lan" ||
                    transferredBytes <= transfer.transferredBytes
            ) {
                return@withLock null
            }
            require(transferredBytes <= transfer.fileSize) {
                "LAN HTTPS download exceeds the offered file size"
            }

            state.receivedBytes = transferredBytes
            state.lastActivityAt = now
            if (
                transferredBytes < transfer.fileSize &&
                    now - state.lastProgressAt < TRANSFER_PROGRESS_INTERVAL_MILLIS
            ) {
                return@withLock null
            }
            transferredBytes to now
        }
        progress?.let { (bytes, updatedAt) ->
            if (fileTransferRepository.updateActiveProgress(sessionId, bytes, updatedAt)) {
                state.frameMutex.withLock {
                    if (incomingTransfers[sessionId] === state) {
                        state.lastProgressAt = updatedAt
                    }
                }
            }
        }
    }

    private suspend fun reportFileV3LanUploadProgress(
        sessionId: String,
        transferredBytes: Long,
    ) {
        val outgoing = outgoingTransfers[sessionId]
            ?.takeIf {
                it.protocol == FileTransferProtocol.V3 && it.controlRoute == "lan"
            }
            ?: return
        val dataSent = outgoing.progressMutex.withLock {
            if (outgoingTransfers[sessionId] !== outgoing) {
                return@withLock false
            }
            val transfer = fileTransferRepository.get(sessionId) ?: return@withLock false
            if (
                transfer.status != "sending" ||
                    transfer.route != "lan" ||
                    transferredBytes < transfer.transferredBytes ||
                    (transferredBytes == transfer.transferredBytes && transfer.fileSize > 0)
            ) {
                return@withLock false
            }
            require(transferredBytes <= transfer.fileSize) {
                "LAN HTTPS upload exceeds the offered file size"
            }
            fileTransferRepository.updateActiveProgress(
                sessionId = sessionId,
                transferredBytes = transferredBytes,
                updatedAt = System.currentTimeMillis(),
            )
            transferredBytes >= transfer.fileSize
        }
        if (dataSent) {
            scheduleFileV3DoneTimeout(sessionId)
        }
    }

    private fun scheduleFileV3DoneTimeout(sessionId: String) {
        val outgoing = outgoingTransfers[sessionId]
            ?.takeIf { it.protocol == FileTransferProtocol.V3 }
            ?: return
        synchronized(outgoing) {
            if (outgoing.completionWaitStarted) {
                return
            }
            outgoing.completionWaitStarted = true
        }
        scope.launch {
            val transfer = fileTransferRepository.get(sessionId) ?: return@launch
            delay(fileV3DoneTimeoutMillis(transfer.fileSize))
            if (outgoingTransfers[sessionId] !== outgoing || !outgoing.completionWaitStarted) {
                return@launch
            }
            val current = fileTransferRepository.get(sessionId) ?: return@launch
            if (current.status != "sending") {
                return@launch
            }
            if (!outgoingTransfers.remove(sessionId, outgoing)) {
                return@launch
            }
            ackSignals.remove(sessionId)?.complete(Unit)
            cleanupFileTransferEndpoint(sessionId, FileTransferProtocol.V3)
            fileTransferProtocols.remove(sessionId, FileTransferProtocol.V3)
            fileTransferRepository.save(
                current.copy(
                    status = "unconfirmed",
                    transferredBytes = current.fileSize,
                    error = localizedTransferError(R.string.err_transfer_unconfirmed),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            CoLinkLog.w(
                "Transfer",
                "v3 completion was not confirmed session=${CoLinkLog.shortId(sessionId)}",
            )
        }
    }

    private fun scheduleFileV3ReadyTimeout(sessionId: String) {
        scope.launch {
            delay(FILE_V3_READY_TIMEOUT_MILLIS)
            val outgoing = outgoingTransfers[sessionId]
                ?.takeIf { it.protocol == FileTransferProtocol.V3 && it.controlRoute == "lan" }
                ?: return@launch
            val transfer = fileTransferRepository.get(sessionId) ?: return@launch
            if (transfer.status == "sending" && !lanWebSocketServer.hasFileV3TransferStarted(sessionId)) {
                cancelTransfer(
                    sessionId,
                    REASON_TRANSFER_GENERIC,
                    localizedTransferError(R.string.err_transfer_https_incomplete),
                )
            }
        }
    }

    private fun watchFileV3RelayOutgoing(sessionId: String) {
        scope.launch {
            while (isActive) {
                delay(FILE_V3_RELAY_ACK_INTERVAL_MILLIS)
                val outgoing = outgoingTransfers[sessionId]
                    ?.takeIf {
                        it.protocol == FileTransferProtocol.V3 && it.controlRoute == "cloud"
                    }
                    ?: return@launch
                if (
                    !outgoing.completionWaitStarted &&
                    System.currentTimeMillis() - outgoing.lastActivityAt >= FILE_V3_RELAY_IDLE_TIMEOUT_MILLIS
                ) {
                    cancelTransfer(
                        sessionId,
                        REASON_TRANSFER_GENERIC,
                        localizedTransferError(R.string.err_transfer_relay_inactive),
                    )
                    return@launch
                }
            }
        }
    }

    private fun watchFileV3RelayIncoming(sessionId: String) {
        scope.launch {
            while (isActive) {
                delay(FILE_V3_RELAY_ACK_INTERVAL_MILLIS)
                val state = incomingTransfers[sessionId]
                    ?.takeIf {
                        it.protocol == FileTransferProtocol.V3 && it.route == "cloud"
                    }
                    ?: return@launch
                var timedOut = false
                var retransmitIndex: Long? = null
                state.frameMutex.withLock {
                    if (incomingTransfers[sessionId] !== state) {
                        return@withLock
                    }
                    val now = System.currentTimeMillis()
                    if (now - state.lastActivityAt >= FILE_V3_RELAY_IDLE_TIMEOUT_MILLIS) {
                        timedOut = true
                        return@withLock
                    }
                    maybeSendFileV3RelayAck(sessionId, state)
                    if (state.gapDetectedAt?.let {
                            now - it >= FILE_V3_RELAY_RETRANSMIT_TIMEOUT_MILLIS
                        } == true
                    ) {
                        state.gapDetectedAt = now
                        retransmitIndex = state.receivedChunks
                    }
                }
                if (timedOut) {
                    cancelTransfer(
                        sessionId,
                        REASON_TRANSFER_GENERIC,
                        localizedTransferError(R.string.err_transfer_relay_inactive),
                    )
                    return@launch
                }
                retransmitIndex?.let { chunkIndex ->
                    sendRetransmit(
                        deviceId = state.deviceId,
                        sessionId = sessionId,
                        chunkIndex = chunkIndex,
                        lan = false,
                        protocol = FileTransferProtocol.V3,
                    )
                }
            }
        }
    }

    private suspend fun maybeSendFileV3RelayAck(
        sessionId: String,
        state: IncomingTransferState,
    ) {
        val now = System.currentTimeMillis()
        if (
            state.receivedChunks <= state.lastAcknowledgedChunks ||
            (
                state.receivedChunks - state.lastAcknowledgedChunks < FILE_V3_RELAY_ACK_INTERVAL_CHUNKS &&
                    now - state.lastAckAt < FILE_V3_RELAY_ACK_INTERVAL_MILLIS
            )
        ) {
            return
        }
        val nextExpectedIndex = state.receivedChunks
        sendAck(
            deviceId = state.deviceId,
            sessionId = sessionId,
            nextExpectedIndex = nextExpectedIndex,
            lan = false,
            protocol = FileTransferProtocol.V3,
        )
        state.lastAcknowledgedChunks = maxOf(state.lastAcknowledgedChunks, nextExpectedIndex)
        state.lastAckAt = now
        fileTransferRepository.get(sessionId)?.let { transfer ->
            fileTransferRepository.save(
                transfer.copy(
                    transferredBytes = state.receivedBytes.coerceAtMost(transfer.fileSize),
                    updatedAt = now,
                ),
            )
        }
    }

    private fun appendIncomingChunk(state: IncomingTransferState, bytes: ByteArray): Int {
        checkNotNull(state.output) { "chunk stream is unavailable for this transfer" }.write(bytes)
        state.verifier.update(bytes)
        state.receivedChunks += 1
        state.receivedBytes += bytes.size
        state.lastActivityAt = System.currentTimeMillis()
        return bytes.size
    }

    private fun closeIncomingOutput(state: IncomingTransferState) {
        state.output?.let { output ->
            runCatching { output.flush() }
            runCatching { output.close() }
            state.output = null
        }
    }

    private suspend fun processFileAck(
        sessionId: String,
        nextExpectedIndex: Long,
        protocol: FileTransferProtocol,
    ) {
        val transfer = fileTransferRepository.get(sessionId) ?: return
        val outgoing = outgoingTransfers[sessionId]?.takeIf { it.protocol == protocol }
        if (outgoing?.let { it.protocol == FileTransferProtocol.V3 && it.controlRoute == "cloud" } == true) {
            outgoing.lastActivityAt = System.currentTimeMillis()
        }
        if (outgoing != null && nextExpectedIndex > outgoing.acknowledgedChunks) {
            outgoing.acknowledgedChunks = nextExpectedIndex.coerceAtMost(transfer.totalChunks)
            ackSignals.remove(sessionId)?.complete(Unit)
        }
        val acknowledgedBytes = acknowledgedBytes(
            fileSize = transfer.fileSize,
            totalChunks = transfer.totalChunks,
            nextExpectedIndex = nextExpectedIndex,
        )
        if (acknowledgedBytes > transfer.transferredBytes) {
            fileTransferRepository.save(
                transfer.copy(
                    transferredBytes = acknowledgedBytes,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun waitForSendWindow(
        sessionId: String,
        nextChunkIndex: Long,
        windowSize: Long,
    ): Boolean {
        while (true) {
            val outgoing = outgoingTransfers[sessionId] ?: return false
            if (nextChunkIndex - outgoing.acknowledgedChunks < windowSize) {
                return true
            }
            val signal = CompletableDeferred<Unit>()
            ackSignals[sessionId] = signal
            val updated = outgoingTransfers[sessionId]
            if (updated == null || nextChunkIndex - updated.acknowledgedChunks < windowSize) {
                ackSignals.remove(sessionId, signal)
                return updated != null
            }
            val signalled = if (
                updated.protocol == FileTransferProtocol.V3 && updated.controlRoute == "cloud"
            ) {
                signal.await()
                true
            } else {
                withTimeoutOrNull(30_000) { signal.await() } != null
            }
            ackSignals.remove(sessionId, signal)
            if (!signalled) {
                return false
            }
        }
    }

    private suspend fun retransmitFileChunk(
        sessionId: String,
        chunkIndex: Long,
        lan: Boolean,
        protocol: FileTransferProtocol,
    ) {
        if (chunkIndex < 0) {
            return
        }
        val outgoing = outgoingTransfers[sessionId]?.takeIf { it.protocol == protocol } ?: return
        val transfer = fileTransferRepository.get(sessionId) ?: return
        if (chunkIndex >= transfer.totalChunks) {
            return
        }
        if (protocol == FileTransferProtocol.V3 && !lan) {
            outgoing.lastActivityAt = System.currentTimeMillis()
        }
        val offset = chunkIndex * outgoing.chunkSize
        val bytes = readChunk(Uri.parse(outgoing.localUri), offset, outgoing.chunkSize) ?: return
        if (lan) {
            val frame = FileDataFrame.chunk(chunkIndex.toUInt(), bytes)
            outgoing.transferConnection?.send(frame)
                ?: lanWebSocketServer.sendTransferFrame(sessionId, frame)
        } else {
            sendViaCloud(
                outgoing.deviceId,
                BusinessEnvelope(
                    type = protocol.chunkType,
                    payload = json.encodeToJsonElement(
                        FileChunkPayload(
                            sessionId = sessionId,
                            chunkIndex = chunkIndex,
                            data = Base64.getEncoder().encodeToString(bytes),
                        ),
                    ),
                ),
            ).onFailure {
                CoLinkLog.w(
                    "Transfer",
                    "relay chunk retransmit failed session=${CoLinkLog.shortId(sessionId)} index=$chunkIndex",
                    it,
                )
            }
            if (protocol == FileTransferProtocol.V3) {
                outgoing.lastActivityAt = System.currentTimeMillis()
            }
        }
    }

    private fun readChunk(uri: Uri, offset: Long, chunkSize: Int): ByteArray? {
        context.contentResolver.openInputStream(uri)?.use { input ->
            skipFully(input, offset)
            val buffer = ByteArray(chunkSize)
            val read = input.read(buffer)
            if (read <= 0) {
                return null
            }
            return buffer.copyOf(read)
        }
        return null
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() == -1) {
                    break
                }
                remaining -= 1
            } else {
                remaining -= skipped
            }
        }
    }

    private suspend fun sendAck(
        deviceId: String,
        sessionId: String,
        nextExpectedIndex: Long,
        lan: Boolean,
        protocol: FileTransferProtocol,
    ) {
        if (lan) {
            lanWebSocketServer.sendTransferFrame(
                sessionId,
                FileDataFrame.ack(nextExpectedIndex.toUInt()),
            )
            return
        }
        val ack = BusinessEnvelope(
            type = protocol.ackType,
            payload = json.encodeToJsonElement(
                FileAckPayload(
                    sessionId = sessionId,
                    nextExpectedIndex = nextExpectedIndex,
                ),
            ),
        )
        if (protocol == FileTransferProtocol.V3) {
            sendViaCloud(deviceId, ack)
        } else {
            sendBusinessMessage(targetDeviceId = deviceId, business = ack)
        }
    }

    private suspend fun sendRetransmit(
        deviceId: String,
        sessionId: String,
        chunkIndex: Long,
        lan: Boolean,
        protocol: FileTransferProtocol,
    ) {
        if (lan) {
            lanWebSocketServer.sendTransferFrame(
                sessionId,
                FileDataFrame.retransmit(chunkIndex.toUInt()),
            )
            return
        }
        val retransmit = BusinessEnvelope(
            type = protocol.retransmitType,
            payload = json.encodeToJsonElement(
                FileRetransmitPayload(
                    sessionId = sessionId,
                    chunkIndex = chunkIndex,
                ),
            ),
        )
        if (protocol == FileTransferProtocol.V3) {
            sendViaCloud(deviceId, retransmit)
        } else {
            sendBusinessMessage(targetDeviceId = deviceId, business = retransmit)
        }
    }

    suspend fun cancelTransfer(
        sessionId: String,
        reason: String = REASON_TRANSFER_USER_CANCELLED,
        message: String = transferErrorMessage(reason),
    ): Result<Unit> {
        if (fileV4Coordinator.owns(sessionId)) return fileV4Coordinator.cancel(sessionId, reason, message)
        return runCatching {
            val transfer = fileTransferRepository.get(sessionId) ?: error("transfer not found")
            val protocol = fileTransferProtocols[sessionId] ?: FileTransferProtocol.V2
            val incoming = incomingTransfers.remove(sessionId)
            val outgoing = outgoingTransfers.remove(sessionId)
            val controlRoute = outgoing?.controlRoute ?: incoming?.route ?: transfer.route
            incoming?.let { removed ->
                closeIncomingOutput(removed)
                removed.tempFile.delete()
            }
            if (protocol == FileTransferProtocol.V2) {
                outgoing?.transferConnection?.send(FileDataFrame.cancel(reason))
            }
            ackSignals.remove(sessionId)?.complete(Unit)
            if (protocol == FileTransferProtocol.V2) {
                lanWebSocketServer.sendTransferFrame(sessionId, FileDataFrame.cancel(reason))
            }
            cleanupFileTransferEndpoint(sessionId, protocol)
            fileTransferProtocols.remove(sessionId, protocol)
            fileTransferRepository.save(
                transfer.copy(
                    status = "cancelled",
                    error = transferRecordError(reason, message),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            val cancel = BusinessEnvelope(
                type = protocol.cancelType,
                payload = json.encodeToJsonElement(
                    FileCancelPayload(
                        sessionId = sessionId,
                        reason = reason,
                        message = message,
                    ),
                ),
            )
            if (protocol == FileTransferProtocol.V3) {
                sendFileV3TerminalControl(sessionId, transfer.deviceId, controlRoute, cancel)
            } else {
                sendBusinessMessage(targetDeviceId = transfer.deviceId, business = cancel).getOrThrow()
            }
        }
    }

    private fun shouldSendFileAck(nextExpectedIndex: Long, totalChunks: Long): Boolean =
        nextExpectedIndex > 0 &&
            (
                (totalChunks > 0 && nextExpectedIndex >= totalChunks) ||
                    nextExpectedIndex % FILE_ACK_INTERVAL_CHUNKS == 0L
            )

    private fun acknowledgedBytes(
        fileSize: Long,
        totalChunks: Long,
        nextExpectedIndex: Long,
    ): Long {
        if (fileSize <= 0 || totalChunks <= 0 || nextExpectedIndex <= 0) {
            return 0
        }
        return (nextExpectedIndex.coerceAtMost(totalChunks) * fileSize / totalChunks)
            .coerceAtMost(fileSize)
    }

    private suspend fun processSwimMessage(
        message: SwimEnvelope,
        sourceIp: String? = null,
    ) {
        val identity = deviceRepository.localDeviceIdentity() ?: return
        sourceIp?.takeIf { message.payload.from != identity.deviceId }?.let { ip ->
            requestMdnsRefresh(message.payload.from, ip)
        }
        observeSwimAlive(identity.deviceId, message.payload.from, message.payload.incarnation)
        message.payload.gossip.forEach { entry ->
            if (entry.deviceId == identity.deviceId && entry.state == MemberState.Suspect.wireValue) {
                CoLinkLog.d("SWIM", "received suspicion for local device; refuting")
                swimMembership.refuteSelf(identity.deviceId, entry.incarnation)
            } else {
                mergeSwimMember(identity.deviceId, message.payload.from, entry)
            }
        }
    }

    private fun requestMdnsRefresh(deviceId: String, sourceIp: String) {
        val now = System.currentTimeMillis()
        val shouldRefresh = synchronized(discoveryRefreshAt) {
            val previous = discoveryRefreshAt[deviceId]
            if (!shouldRefreshMdnsDiscovery(
                    endpointIp = lanRuntimeState.endpoint(deviceId)?.ip,
                    sourceIp = sourceIp,
                    previousRefreshAt = previous,
                    now = now,
                )
            ) {
                false
            } else {
                discoveryRefreshAt[deviceId] = now
                true
            }
        }
        if (!shouldRefresh) {
            return
        }
        CoLinkLog.d(
            "LAN",
            "refreshing discovery after SWIM source address changed device=${CoLinkLog.shortId(deviceId)} ip=$sourceIp",
        )
        nsdDiscovery.refreshDiscovery()
        scope.launch {
            delay(MDNS_REFRESH_ENDPOINT_CHECK_DELAY_MILLIS)
            val peer = lanRuntimeState.peer(deviceId)
            val endpoint = peer?.endpoint
            if (endpoint == null) {
                if (peersMissingMdnsEndpoint.add(deviceId)) {
                    CoLinkLog.w(
                        "LAN",
                        "mDNS endpoint missing after refresh device=${CoLinkLog.shortId(deviceId)} sourceIp=$sourceIp state=${peer?.state ?: "unavailable"}",
                    )
                }
            }
        }
    }

    private suspend fun observeSwimAlive(localDeviceId: String, deviceId: String, incarnation: Long?) {
        swimMembership.observeAlive(localDeviceId, deviceId, incarnation)
            ?.let { applyMemberUpdate(it) }
    }

    private suspend fun mergeSwimMember(
        localDeviceId: String,
        originDeviceId: String,
        entry: SwimGossip,
    ) {
        swimMembership.mergeMember(
            localDeviceId = localDeviceId,
            originDeviceId = originDeviceId,
            entry = entry,
        )?.let { applyMemberUpdate(it) }
    }

    private suspend fun markMember(
        localDeviceId: String,
        deviceId: String,
        state: MemberState,
        incarnation: Long?,
        explicit: Boolean,
    ) {
        swimMembership.markMember(localDeviceId, deviceId, state, incarnation, explicit)
            ?.let { applyMemberUpdate(it) }
    }

    private suspend fun applyMemberUpdate(update: MemberUpdate) {
        val deviceId = update.deviceId
        val state = update.state
        lanRuntimeState.updateMemberState(deviceId, state.wireValue)
        CoLinkLog.i(
            "SWIM",
            "member update device=${CoLinkLog.shortId(deviceId)} state=${state.wireValue} incarnation=${update.incarnation}",
        )
        when (state) {
            MemberState.Alive -> {
                Unit
            }

            MemberState.Dead,
            MemberState.Left,
            -> {
                disconnectLanPeer(deviceId)
            }

            MemberState.Suspect -> {
                Unit
            }
        }
    }

    private suspend fun handleLanKeyChanged(deviceId: String, name: String) {
        val localizedContext = LocaleHelper.localized(context)
        val peerName = name.ifBlank { deviceId }
        notifyEvent(
            title = localizedContext.getString(R.string.notification_lan_key_changed_title),
            text = localizedContext.getString(R.string.notification_lan_key_changed_body, peerName),
        )
    }

    private fun startSwimLoops() {
        CoLinkLog.i("SWIM", "starting SWIM loops")
        swimJob?.cancel()
        suspectJob?.cancel()
        swimJob = scope.launch {
            while (isActive) {
                delay(SWIM_PERIOD_MILLIS)
                probeNextMembers()
            }
        }
        suspectJob = scope.launch {
            while (isActive) {
                delay(500)
                promoteExpiredSuspects()
            }
        }
    }

    private suspend fun probeNextMembers() {
        swimProbeMutex.withLock {
            if (highPrioritySwimRefresh.get()) {
                return@withLock
            }
            val identity = deviceRepository.localDeviceIdentity() ?: return@withLock
            val targets = nextProbeTargets(identity.deviceId)
            for (target in targets) {
                probeMember(identity, target)
            }
        }
    }

    private suspend fun probeMember(identity: DeviceIdentity, target: String) {
        val endpoint = lanRuntimeState.endpoint(target) ?: return
        CoLinkLog.d("SWIM", "probing target=${CoLinkLog.shortId(target)} ip=${endpoint.ip} port=${endpoint.port}")
        val ack = lanSwimClient.ping(
            identity = identity,
            ip = endpoint.ip,
            port = endpoint.port,
            incarnation = swimMembership.localIncarnation(identity.deviceId),
            seq = nextSwimSeq(),
            gossip = gossipBatch(identity.deviceId),
        ).onFailure { error ->
            if (error.isExpectedSwimProbeFailure()) {
                CoLinkLog.d("SWIM", "direct probe timed out target=${CoLinkLog.shortId(target)}")
            } else {
                CoLinkLog.w("SWIM", "direct probe failed target=${CoLinkLog.shortId(target)}", error)
            }
        }.getOrNull()
        if (ack != null) {
            processSwimMessage(ack)
            if (ack.isTargetAck(target)) {
                return
            }
            CoLinkLog.w(
                "SWIM",
                "direct probe identity mismatch target=${CoLinkLog.shortId(target)} from=${CoLinkLog.shortId(ack.payload.from)}",
            )
        }

        val indirectAck = firstSuccessfulIndirectAck(identity, target)
        if (indirectAck != null) {
            processSwimMessage(indirectAck)
        } else {
            val missedProbes = swimMembership.recordProbeMiss(target)
            if (missedProbes < SWIM_SUSPECT_MISSES) {
                CoLinkLog.d(
                    "SWIM",
                    "probe missed; keeping member alive target=${CoLinkLog.shortId(target)} missed=$missedProbes threshold=$SWIM_SUSPECT_MISSES",
                )
                return
            }
            CoLinkLog.w("SWIM", "marking member suspect target=${CoLinkLog.shortId(target)} missed=$missedProbes")
            markMember(identity.deviceId, target, MemberState.Suspect, null, explicit = false)
        }
    }

    private suspend fun firstSuccessfulIndirectAck(
        identity: DeviceIdentity,
        target: String,
    ): SwimEnvelope? = coroutineScope {
        val requests = indirectTargets(identity.deviceId, target)
            .mapNotNull { intermediary ->
                lanRuntimeState.endpoint(intermediary)?.let { endpoint -> intermediary to endpoint }
            }
        if (requests.isEmpty()) {
            return@coroutineScope null
        }

        val results = Channel<Pair<String, Result<SwimEnvelope>>>(Channel.UNLIMITED)
        val jobs = requests.map { (intermediary, endpoint) ->
            launch {
                val result = lanSwimClient.pingReq(
                    identity = identity,
                    ip = endpoint.ip,
                    port = endpoint.port,
                    targetDeviceId = target,
                    incarnation = swimMembership.localIncarnation(identity.deviceId),
                    seq = nextSwimSeq(),
                    gossip = gossipBatch(identity.deviceId),
                )
                results.send(intermediary to result)
            }
        }

        try {
            repeat(jobs.size) {
                val (intermediary, result) = results.receive()
                result.getOrNull()?.let { ack ->
                    if (ack.isTargetAck(target)) {
                        jobs.forEach { it.cancel() }
                        return@coroutineScope ack
                    }
                    CoLinkLog.w(
                        "SWIM",
                        "indirect probe identity mismatch target=${CoLinkLog.shortId(target)} intermediary=${CoLinkLog.shortId(intermediary)} from=${CoLinkLog.shortId(ack.payload.from)}",
                    )
                }
                result.exceptionOrNull()?.let { error ->
                    CoLinkLog.d(
                        "SWIM",
                        "indirect probe failed target=${CoLinkLog.shortId(target)} intermediary=${CoLinkLog.shortId(intermediary)} error=${error.message}",
                    )
                }
            }
            null
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
    }

    private fun nextProbeTargets(localDeviceId: String): List<String> {
        if (highPrioritySwimRefresh.get()) {
            return emptyList()
        }
        val candidates = swimMembership.membersSnapshot()
            .filter { (deviceId, member) ->
                deviceId != localDeviceId &&
                    member.state in setOf(MemberState.Alive, MemberState.Suspect) &&
                    lanRuntimeState.endpoint(deviceId) != null
            }
            .keys
            .sorted()
        if (candidates.isEmpty()) {
            synchronized(swimLock) {
                probeQueue.clear()
                probeRoundCandidates = emptyList()
            }
            return emptyList()
        }
        return synchronized(swimLock) {
            if (probeQueue.isEmpty() || probeRoundCandidates != candidates) {
                probeRoundCandidates = candidates
                probeQueue.clear()
                probeQueue.addAll(candidates.shuffled())
            }
            buildList {
                repeat(SWIM_PROBE_BATCH_SIZE) {
                    if (probeQueue.isNotEmpty()) {
                        add(probeQueue.removeFirst())
                    }
                }
            }
        }
    }

    private fun indirectTargets(localDeviceId: String, targetDeviceId: String): List<String> =
        swimMembership.membersSnapshot()
            .filter { (deviceId, member) ->
                deviceId != localDeviceId &&
                    deviceId != targetDeviceId &&
                    member.state == MemberState.Alive &&
                    lanRuntimeState.endpoint(deviceId) != null
            }
            .keys
            .sorted()
            .take(SWIM_PING_REQ_FANOUT)

    private suspend fun promoteExpiredSuspects() {
        val identity = deviceRepository.localDeviceIdentity() ?: return
        swimMembership
            .promoteExpiredSuspects(identity.deviceId, SWIM_SUSPECT_TIMEOUT_MILLIS)
            .forEach { update ->
                applyMemberUpdate(update)
        }
    }

    private fun gossipBatch(localDeviceId: String): List<SwimGossip> {
        swimMembership.ensureLocalStarted(localDeviceId)
        return swimMembership.gossipBatch()
    }

    private fun nextSwimSeq(): Long =
        synchronized(swimLock) {
            swimSeq += 1
            swimSeq
        }

    private fun broadcastLeft() {
        val targets = lanRuntimeState.peers.value.values.mapNotNull { it.endpoint }
        if (targets.isEmpty()) {
            return
        }
        scope.launch {
            val identity = deviceRepository.localDeviceIdentity() ?: return@launch
            val entry = swimMembership.leaveSelf(identity.deviceId)
            runCatching {
                targets.forEach { endpoint ->
                    lanSwimClient.ping(
                        identity = identity,
                        ip = endpoint.ip,
                        port = endpoint.port,
                        incarnation = swimMembership.localIncarnation(identity.deviceId),
                        seq = nextSwimSeq(),
                        gossip = listOf(entry),
                    )
                }
            }
        }
    }

    private suspend fun saveReceivedFileToDownloads(tempFile: File, fileName: String): String? {
        val safeName = fileName.substringAfterLast('/').ifBlank { "file" }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return null
            context.contentResolver.openOutputStream(uri)?.use { output ->
                tempFile.inputStream().use { input -> input.copyTo(output) }
            } ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            tempFile.delete()
            uri.toString()
        } else {
            val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            directory.mkdirs()
            val target = uniqueFile(directory, safeName)
            tempFile.copyTo(target, overwrite = false)
            tempFile.delete()
            target.absolutePath
        }
    }

    private fun uniqueFile(directory: File, fileName: String): File {
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "")
        var candidate = File(directory, fileName)
        var index = 1
        while (candidate.exists()) {
            val nextName = if (ext.isBlank()) {
                "$base ($index)"
            } else {
                "$base ($index).$ext"
            }
            candidate = File(directory, nextName)
            index += 1
        }
        return candidate
    }

    private suspend fun notifyEvent(title: String, text: String, deviceId: String? = null) {
        notifier.notifyEvent(title, text, deviceId)
    }

    private fun String.normalizedDeviceType(): String? {
        val value = trim().lowercase()
        return value.takeIf { it in knownDeviceTypes }
    }

    private val knownDeviceTypes = setOf("windows", "macos", "linux", "android", "ios")
}

private data class IncomingTransferState(
    val deviceId: String,
    var expectedChunks: Long,
    var receivedChunks: Long,
    val tempFile: File,
    val verifier: FileChecksumVerifier,
    var route: String = "cloud",
    val protocol: FileTransferProtocol,
    val transferToken: String? = null,
    val uploadDestination: AuthorizedUploadDestination? = null,
    val windowSize: Long = LAN_SEND_WINDOW_CHUNKS,
    val reorderBuffer: TreeMap<Long, ByteArray> = TreeMap(),
    var finishReceived: Boolean = false,
    var readyReceived: Boolean = false,
    var gapDetectedAt: Long? = null,
    var lastAckAt: Long = System.currentTimeMillis(),
    var lastAcknowledgedChunks: Long = 0,
    var lastActivityAt: Long = System.currentTimeMillis(),
    var lastProgressAt: Long = 0,
    val frameMutex: Mutex = Mutex(),
) {
    var output: FileOutputStream? =
        if (protocol == FileTransferProtocol.V2 || route == "cloud") FileOutputStream(tempFile) else null
    var receivedBytes: Long = 0
}

private data class OutgoingTransferState(
    val deviceId: String,
    val localUri: String,
    val chunkSize: Int,
    val protocol: FileTransferProtocol,
    @Volatile var controlRoute: String,
    @Volatile var acknowledgedChunks: Long = 0,
    @Volatile var transferConnection: TransferConnection? = null,
    @Volatile var finishSent: Boolean = false,
    @Volatile var completionWaitStarted: Boolean = false,
    @Volatile var lastActivityAt: Long = System.currentTimeMillis(),
    val progressMutex: Mutex = Mutex(),
)

private data class FileV3TerminalControlState(
    val sessionId: String,
    val deviceId: String,
    val route: String,
    val message: BusinessEnvelope,
    val expiresAt: Long,
)

private data class PendingLanSend(
    val message: BusinessEnvelope,
    val correlationId: String? = null,
    val envelopeId: String? = null,
    val result: CompletableDeferred<Result<Unit>>,
)

private data class PendingFilesystemRequest(
    val deviceId: String,
    val expectedResponseType: String,
    val result: CompletableDeferred<Result<BusinessEnvelope>>,
)

private data class PendingFilesystemUpload(
    val deviceId: String,
    val destination: AuthorizedUploadDestination,
    val kind: String = "file",
    val authorizedAt: Long,
)

private data class PendingSystemControlQuery(
    val deviceId: String,
    val result: CompletableDeferred<Result<BusinessEnvelope>>,
)

private fun Throwable.isExpectedSwimProbeFailure(): Boolean =
    this is InterruptedIOException || cause?.isExpectedSwimProbeFailure() == true

private fun String.isV4SessionId(): Boolean =
    runCatching { UUID.fromString(this).version() == 4 }.getOrDefault(false)

private fun SwimEnvelope.isTargetAck(targetDeviceId: String): Boolean =
    type == "swim.ack" && payload.from == targetDeviceId
