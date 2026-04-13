package com.judev.fipperai

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.savedstate.*
import com.judev.fipperai.ui.theme.FipperAiTheme
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.*
import kotlin.math.roundToInt

class FloatingService : Service(), TextToSpeech.OnInitListener {

    private lateinit var windowManager: WindowManager
    private lateinit var composeView: ComposeView
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var geminiManager: GeminiManager
    private lateinit var firebaseManager: FirebaseManager
    private lateinit var database: AppDatabase
    private lateinit var speechRecognizer: SpeechRecognizer
    private var tts: TextToSpeech? = null
    private val cloudSpeechManager = CloudSpeechManager()
    private var ttsPlayer: MediaPlayer? = null
    
    private var mediaProjection: MediaProjection? = null
    private lateinit var mediaProjectionManager: MediaProjectionManager
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var currentSessionId: String? = null
    private var sessionStartTime: Long = 0
    private var lastLocalUsageUpdateRealtime: Long = 0L

    companion object {
        private const val CHANNEL_ID = "fipper_ai_channel"
        private const val NOTIFICATION_ID = 101
        var projectionData: Intent? = null
        var sessionId: String? = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        mediaProjectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        geminiManager = GeminiManager()
        firebaseManager = FirebaseManager()
        database = AppDatabase.getDatabase(this)
        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        
        currentSessionId = sessionId
        sessionStartTime = System.currentTimeMillis()
        lastLocalUsageUpdateRealtime = SystemClock.elapsedRealtime()

        startAsForeground()

        val lifecycleOwner = MyLifecycleOwner()
        lifecycleOwner.performRestore(null)
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 200
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        composeView = ComposeView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setViewTreeViewModelStoreOwner(object : ViewModelStoreOwner {
                override val viewModelStore: ViewModelStore = ViewModelStore()
            })
            setContent {
                val themeManager = remember { ThemeManager(this@FloatingService) }
                val isDarkMode by themeManager.isDarkMode.collectAsStateWithLifecycle(initialValue = true)
                FipperAiTheme(darkTheme = isDarkMode) {
                    FloatingMenu(
                        onDrag = { dx, dy ->
                            params.x += dx.toInt()
                            params.y += dy.toInt()
                            windowManager.updateViewLayout(this, params)
                        },
                        onFocusRequest = { focusable, fullScreen ->
                            updateFocusability(focusable, fullScreen)
                        }
                    )
                }
            }
        }

        windowManager.addView(composeView, params)
        
        projectionData?.let { data ->
            mediaProjection = mediaProjectionManager.getMediaProjection(Activity.RESULT_OK, data)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    super.onStop()
                    mediaProjection = null
                }
            }, Handler(Looper.getMainLooper()))
        }

        startSessionMonitoring()
    }

    private fun updateFocusability(focusable: Boolean, fullScreen: Boolean = false) {
        // Always allow touches outside the overlay to pass through.
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

        if (focusable) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        
        if (fullScreen) {
            params.width = WindowManager.LayoutParams.MATCH_PARENT
            params.height = WindowManager.LayoutParams.MATCH_PARENT
            params.x = 0
            params.y = 0
        } else {
            params.width = WindowManager.LayoutParams.WRAP_CONTENT
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
        }
        
        windowManager.updateViewLayout(composeView, params)
    }

    private fun startAsForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Fipper AI", NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Fipper AI Active")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts?.language = Locale.US
    }

    override fun onDestroy() {
        super.onDestroy()
        // Flush any remaining local usage time on teardown.
        val remaining = SystemClock.elapsedRealtime() - lastLocalUsageUpdateRealtime
        if (remaining > 0) {
            updateLocalUsage(remaining)
        }
        serviceScope.cancel()
        tts?.stop()
        tts?.shutdown()
        speechRecognizer.destroy()
        ttsPlayer?.release()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (::composeView.isInitialized) windowManager.removeView(composeView)
    }

    private fun startSessionMonitoring() {
        serviceScope.launch {
            while (isActive) {
                delay(60000) 
                val sid = currentSessionId ?: continue
                val success = firebaseManager.syncSessionTime(sid, 1)
                if (!success) {
                    forceCloseSession("Insufficient credits! Session closed.")
                    break
                }
                updateLocalUsage(60000L)
            }
        }
    }

    private fun forceCloseSession(message: String) {
        serviceScope.launch {
            val intent = Intent(this@FloatingService, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("force_close_message", message)
            }
            startActivity(intent)
            stopSelf()
        }
    }

    @Composable
    fun FloatingMenu(onDrag: (Float, Float) -> Unit, onFocusRequest: (Boolean, Boolean) -> Unit) {
        var isExpanded by remember { mutableStateOf(true) }
        var isListening by remember { mutableStateOf(false) }
        var isRecordingScreen by remember { mutableStateOf(false) }
        var isSpeakerEnabled by remember { mutableStateOf(false) }
        var aiResponse by remember { mutableStateOf<String?>(null) }
        var generatedBitmap by remember { mutableStateOf<Bitmap?>(null) }
        var voiceInputText by remember { mutableStateOf("") }
        var showHistory by remember { mutableStateOf(false) }
        var showChat by remember { mutableStateOf(false) }
        var isLoading by remember { mutableStateOf(false) }
        var isGeneratingImage by remember { mutableStateOf(false) }
        var imageEditFailed by remember { mutableStateOf(false) }
        var showSaveSuccess by remember { mutableStateOf(false) }
        var showCropTool by remember { mutableStateOf(false) }
        var croppedBitmap by remember { mutableStateOf<Bitmap?>(null) }
        var cropRectOffset by remember { mutableStateOf(IntOffset(120, 220)) }
        var cropRectSize by remember { mutableStateOf(IntOffset(520, 520)) }
        
        val scrollState = rememberScrollState()

        val needsFocus = showChat || showCropTool || croppedBitmap != null || generatedBitmap != null
        val fullScreen = showCropTool || croppedBitmap != null || generatedBitmap != null

        LaunchedEffect(needsFocus, fullScreen) {
            onFocusRequest(needsFocus, fullScreen)
        }

        Box(modifier = if (fullScreen) Modifier.fillMaxSize() else Modifier.wrapContentSize()) {
            if (showCropTool) {
                CropTool(
                    rectOffset = cropRectOffset,
                    rectSize = cropRectSize,
                    onRectChange = { offset, size ->
                        cropRectOffset = offset
                        cropRectSize = size
                    },
                    onCaptureRequest = { offset, size ->
                        showCropTool = false
                        serviceScope.launch {
                            delay(120)
                            val fullBitmap = captureScreen()
                            if (fullBitmap != null) {
                                try {
                                    val cropped = Bitmap.createBitmap(
                                        fullBitmap,
                                        offset.x.coerceIn(0, fullBitmap.width - 1),
                                        offset.y.coerceIn(0, fullBitmap.height - 1),
                                        size.x.coerceAtLeast(1).coerceAtMost(fullBitmap.width - offset.x),
                                        size.y.coerceAtLeast(1).coerceAtMost(fullBitmap.height - offset.y)
                                    )
                                    val scaled = scaleForAi(cropped)
                                    if (scaled !== cropped) {
                                        cropped.recycle()
                                    }
                                    croppedBitmap = scaled
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                } finally {
                                    fullBitmap.recycle()
                                }
                            }
                        }
                    },
                    onCancel = { showCropTool = false }
                )
            }

            if (croppedBitmap != null) {
                AIImageEditOverlay(
                    bitmap = croppedBitmap!!,
                    isGenerating = isGeneratingImage,
                    showRetry = imageEditFailed,
                    onSend = { prompt ->
                        imageEditFailed = false
                        isGeneratingImage = true
                        serviceScope.launch {
                            val formattedPrompt = "Edit the image based on this instruction: \"$prompt\". Return only the edited image."
                            val res = withContext(Dispatchers.IO) {
                                geminiManager.generateImage(formattedPrompt, croppedBitmap!!)
                            }
                            if (res != null) {
                                generatedBitmap = res
                                aiResponse = null
                                croppedBitmap = null
                            } else {
                                aiResponse = "Error: Failed to generate image. Please try a different prompt."
                                imageEditFailed = true
                            }
                            isGeneratingImage = false
                        }
                    },
                    onDismiss = { imageEditFailed = false; croppedBitmap = null }
                )
            }

            if (generatedBitmap != null) {
                AIGeneratedImageOverlay(
                    bitmap = generatedBitmap!!,
                    showSaved = showSaveSuccess,
                    onSave = {
                        saveBitmapToDownloads(generatedBitmap!!)
                        showSaveSuccess = true
                        serviceScope.launch {
                            delay(900)
                            Toast.makeText(this@FloatingService, "Image saved successfully", Toast.LENGTH_SHORT).show()
                            showSaveSuccess = false
                            generatedBitmap = null
                        }
                    },
                    onDismiss = { generatedBitmap = null }
                )
            }

            // Foreground Menu Layer
            Box(
                modifier = Modifier
                    .wrapContentSize()
                    .align(Alignment.TopStart)
                    .offset { IntOffset(0, if (showCropTool || croppedBitmap != null || generatedBitmap != null) 200 else 0) }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .padding(8.dp)
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    if (!showCropTool && croppedBitmap == null && generatedBitmap == null) {
                                        change.consume()
                                        onDrag(dragAmount.x, dragAmount.y)
                                    }
                                }
                            }
                    ) {
                        if (isExpanded) {
                            val colorScheme = MaterialTheme.colorScheme
                            val smokeColors = listOf(colorScheme.primary, colorScheme.secondary)
                            Surface(
                                modifier = Modifier
                                    .widthIn(max = 350.dp)
                                    .clip(RoundedCornerShape(32.dp))
                                    .background(colorScheme.surface.copy(alpha = 0.95f))
                                    .drawBehind {
                                        drawRoundRect(
                                            brush = Brush.sweepGradient(smokeColors, center = center),
                                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(32.dp.toPx())
                                        )
                                    },
                                color = Color.Transparent
                            ) {
                                Row(
                                    modifier = Modifier
                                        .padding(horizontal = 16.dp, vertical = 12.dp)
                                        .horizontalScroll(scrollState),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    FipperIconButton(
                                        icon = if (isListening) Icons.Default.GraphicEq else Icons.Default.Mic,
                                        tint = if (isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        onClick = {
                                            if (isListening) {
                                                speechRecognizer.stopListening()
                                                isListening = false
                                                voiceInputText = ""
                                            } else {
                                                isListening = true
                                                aiResponse = null
                                                voiceInputText = "Preparing..."
                                                serviceScope.launch {
                                                    delay(1200)
                                                    if (isListening) {
                                                        voiceInputText = "Listening..."
                                                        startListening(
                                                            onResult = { text ->
                                                                isListening = false
                                                                voiceInputText = ""
                                                                isLoading = true
                                                                processPrompt(text, isSpeakerEnabled) { res ->
                                                                    aiResponse = res
                                                                    isLoading = false
                                                                }
                                                            },
                                                            onPartial = { partial -> if (isListening) voiceInputText = partial }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    )

                                    FipperIconButton(
                                        icon = if (isRecordingScreen) Icons.Default.RadioButtonChecked else Icons.Default.Videocam,
                                        tint = if (isRecordingScreen) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        onClick = {
                                            isRecordingScreen = !isRecordingScreen
                                            if (isRecordingScreen) {
                                                aiResponse = null
                                                voiceInputText = "Wait for capture..."
                                                serviceScope.launch {
                                                    delay(1000)
                                                    if (isRecordingScreen) {
                                                        val bitmap = withContext(Dispatchers.IO) { captureScreen() }
                                                        if (bitmap != null) {
                                                            saveSnapshot(bitmap)
                                                        }
                                                        voiceInputText = "Listening..."
                                                        startListening(
                                                            onResult = { text ->
                                                                isRecordingScreen = false
                                                                voiceInputText = ""
                                                                isLoading = true
                                                                processVisionPrompt(text, bitmap, isSpeakerEnabled) { res ->
                                                                    aiResponse = res
                                                                    isLoading = false
                                                                }
                                                            },
                                                            onPartial = { partial -> if (isRecordingScreen) voiceInputText = partial }
                                                        )
                                                    }
                                                }
                                            } else {
                                                speechRecognizer.stopListening()
                                                voiceInputText = ""
                                            }
                                        }
                                    )

                                    FipperIconButton(
                                        icon = Icons.Default.Crop,
                                        tint = MaterialTheme.colorScheme.primary,
                                        onClick = { showCropTool = true }
                                    )

                                    FipperIconButton(
                                        icon = if (isSpeakerEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                        onClick = { isSpeakerEnabled = !isSpeakerEnabled }
                                    )

                                    FipperIconButton(
                                        icon = Icons.AutoMirrored.Filled.Chat,
                                        tint = if (showChat) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        onClick = { 
                                            showChat = !showChat
                                            showHistory = false 
                                        }
                                    )
                                    
                                    FipperIconButton(
                                        icon = Icons.Default.History,
                                        tint = if (showHistory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        onClick = { showHistory = !showHistory; showChat = false }
                                    )

                                    FipperIconButton(Icons.Default.Stop, tint = MaterialTheme.colorScheme.error, onClick = {
                                        stopSelf()
                                        val intent = Intent(this@FloatingService, MainActivity::class.java).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                        }
                                        startActivity(intent)
                                    })
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 6.dp, y = (-6).dp)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                                        )
                                    )
                                    .clickable { isExpanded = false },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Remove,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else {
                            Box(modifier = Modifier.size(60.dp).clickable { isExpanded = true }, contentAlignment = Alignment.Center) {
                                AIStarIcon()
                            }
                        }
                    }

                    val displayMessage = if (voiceInputText.isNotEmpty()) voiceInputText else aiResponse
                    AnimatedVisibility(visible = !displayMessage.isNullOrEmpty() && isExpanded && !showChat && !showHistory) {
                        Surface(
                            modifier = Modifier
                                .padding(top = 4.dp, start = 16.dp, end = 16.dp)
                                .widthIn(max = 280.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)),
                            color = Color.Transparent
                        ) {
                            Text(
                                text = displayMessage ?: "",
                                color = if (displayMessage?.startsWith("Error:") == true) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    
                    if (showChat && isExpanded) {
                        ChatOverlay(
                            aiResponse = aiResponse,
                            isLoading = isLoading,
                            onSend = { text ->
                                isLoading = true
                                aiResponse = null
                                processPrompt(text, isSpeakerEnabled) { res -> 
                                    aiResponse = res
                                    isLoading = false
                                }
                            },
                            onNewChat = {
                                aiResponse = null
                                isLoading = false
                            }
                        )
                    }

                    if (showHistory && isExpanded) {
                        HistoryOverlay(database) { showHistory = false }
                    }
                }
            }
        }
    }

    @Composable
    fun CropTool(
        rectOffset: IntOffset,
        rectSize: IntOffset,
        onRectChange: (IntOffset, IntOffset) -> Unit,
        onCaptureRequest: (IntOffset, IntOffset) -> Unit,
        onCancel: () -> Unit
    ) {
        var localOffset by remember { mutableStateOf(rectOffset) }
        var localSize by remember { mutableStateOf(rectSize) }
        val density = LocalDensity.current

        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
        ) {
            val maxWidthPx = with(density) { maxWidth.toPx() }.toInt()
            val maxHeightPx = with(density) { maxHeight.toPx() }.toInt()
            val minSizePx = with(density) { 120.dp.toPx() }.toInt()
            val overlayColor = MaterialTheme.colorScheme.background.copy(alpha = 0.65f)

            val clampedOffset = IntOffset(
                localOffset.x.coerceIn(0, (maxWidthPx - localSize.x).coerceAtLeast(0)),
                localOffset.y.coerceIn(0, (maxHeightPx - localSize.y).coerceAtLeast(0))
            )
            if (clampedOffset != localOffset) localOffset = clampedOffset

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.65f))
                    .graphicsLayer {
                        alpha = 0.99f
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
            ) {
                Text(
                    text = "Adjust crop area",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 24.dp)
                )
                Text(
                    text = "Drag to move • Pull corner to resize",
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 50.dp)
                )

                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Dim overlay with clear window for crop area
                    drawRect(overlayColor)
                    drawRect(
                        color = Color.Transparent,
                        topLeft = androidx.compose.ui.geometry.Offset(localOffset.x.toFloat(), localOffset.y.toFloat()),
                        size = androidx.compose.ui.geometry.Size(localSize.x.toFloat(), localSize.y.toFloat()),
                        blendMode = BlendMode.Clear
                    )
                }

                // Crop frame
                Box(
                    modifier = Modifier
                        .offset { localOffset }
                        .size(
                            with(density) { localSize.x.toDp() },
                            with(density) { localSize.y.toDp() }
                        )
                        .border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(6.dp))
                        .background(Color.Transparent)
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                localOffset = IntOffset(
                                    (localOffset.x + dragAmount.x).toInt(),
                                    (localOffset.y + dragAmount.y).toInt()
                                )
                            }
                        }
                ) {
                    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
                    // Grid lines
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val thirdW = size.width / 3
                        val thirdH = size.height / 3
                        drawLine(gridColor, start = androidx.compose.ui.geometry.Offset(thirdW, 0f), end = androidx.compose.ui.geometry.Offset(thirdW, size.height))
                        drawLine(gridColor, start = androidx.compose.ui.geometry.Offset(thirdW * 2, 0f), end = androidx.compose.ui.geometry.Offset(thirdW * 2, size.height))
                        drawLine(gridColor, start = androidx.compose.ui.geometry.Offset(0f, thirdH), end = androidx.compose.ui.geometry.Offset(size.width, thirdH))
                        drawLine(gridColor, start = androidx.compose.ui.geometry.Offset(0f, thirdH * 2), end = androidx.compose.ui.geometry.Offset(size.width, thirdH * 2))
                    }

                    // Resize handle
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .size(26.dp)
                            .background(MaterialTheme.colorScheme.onSurface, CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.background, CircleShape)
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    localSize = IntOffset(
                                        (localSize.x + dragAmount.x).toInt().coerceAtLeast(minSizePx),
                                        (localSize.y + dragAmount.y).toInt().coerceAtLeast(minSizePx)
                                    ).let { size ->
                                        IntOffset(
                                            size.x.coerceAtMost(maxWidthPx - localOffset.x),
                                            size.y.coerceAtMost(maxHeightPx - localOffset.y)
                                        )
                                    }
                                }
                            }
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 32.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f).height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            onRectChange(localOffset, localSize)
                            onCaptureRequest(localOffset, localSize)
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Capture", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    @Composable
    fun AIImageEditOverlay(
        bitmap: Bitmap,
        isGenerating: Boolean,
        showRetry: Boolean,
        onSend: (String) -> Unit,
        onDismiss: () -> Unit
    ) {
        var prompt by remember { mutableStateOf("") }
        var lastPrompt by remember { mutableStateOf("") }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.6f))
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .clickable(enabled = false) {},
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "Edit Image",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                    Text(
                        text = "Describe the change you want",
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                RoundedCornerShape(18.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = bitmap,
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .then(if (isGenerating) Modifier.blur(8.dp) else Modifier),
                            contentScale = ContentScale.Fit
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 2.dp
                    ) {
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            label = { Text("Type your edit prompt", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(2.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                cursorColor = MaterialTheme.colorScheme.primary
                            ),
                            maxLines = 3
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (showRetry) {
                            OutlinedButton(
                                onClick = { if (lastPrompt.isNotBlank()) onSend(lastPrompt) },
                                modifier = Modifier.weight(1f).height(48.dp),
                                enabled = lastPrompt.isNotBlank() && !isGenerating,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                            ) {
                                Text("Retry")
                            }
                        }
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).height(48.dp),
                            enabled = !isGenerating,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { lastPrompt = prompt; onSend(prompt) },
                            modifier = Modifier.weight(1f).height(48.dp),
                            enabled = prompt.isNotBlank() && !isGenerating,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text("Edit AI", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (isGenerating) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f))
                ) {
                    BlinkingStars(modifier = Modifier.fillMaxSize())
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(90.dp)
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f), CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            AIStarIcon()
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Generating with AI...", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    @Composable
    fun BlinkingStars(modifier: Modifier = Modifier) {
        val infinite = rememberInfiniteTransition(label = "stars")
        val alpha1 by infinite.animateFloat(
            initialValue = 0.2f,
            targetValue = 0.9f,
            animationSpec = infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "alpha1"
        )
        val alpha2 by infinite.animateFloat(
            initialValue = 0.1f,
            targetValue = 0.7f,
            animationSpec = infiniteRepeatable(tween(2000, easing = LinearEasing), RepeatMode.Reverse),
            label = "alpha2"
        )
        val starColor = MaterialTheme.colorScheme.onSurface
        Canvas(modifier = modifier) {
            val w = size.width
            val h = size.height
            drawCircle(starColor.copy(alpha = alpha1), radius = 2f, center = androidx.compose.ui.geometry.Offset(w * 0.2f, h * 0.2f))
            drawCircle(starColor.copy(alpha = alpha2), radius = 1.5f, center = androidx.compose.ui.geometry.Offset(w * 0.8f, h * 0.25f))
            drawCircle(starColor.copy(alpha = alpha1), radius = 1.5f, center = androidx.compose.ui.geometry.Offset(w * 0.65f, h * 0.7f))
            drawCircle(starColor.copy(alpha = alpha2), radius = 2.5f, center = androidx.compose.ui.geometry.Offset(w * 0.3f, h * 0.75f))
        }
    }

    @Composable
    fun AIGeneratedImageOverlay(bitmap: Bitmap, showSaved: Boolean, onSave: () -> Unit, onDismiss: () -> Unit) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.8f))
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .clickable(enabled = false) {},
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Generated by AI", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(modifier = Modifier.height(16.dp))
                    AsyncImage(
                        model = bitmap,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(350.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Fit
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Text("Close", color = MaterialTheme.colorScheme.onSurface)
                        }
                        Button(
                            onClick = onSave,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                        ) {
                            Text("Save Image", color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                    if (showSaved) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            "Image saved successfully",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }

    private fun saveBitmapToDownloads(bitmap: Bitmap) {
        val filename = "FipperAI_${System.currentTimeMillis()}.jpg"
        var fos: OutputStream? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val imageUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
            fos = resolver.openOutputStream(imageUri!!)
        } else {
            val imagesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val image = File(imagesDir, filename)
            fos = FileOutputStream(image)
        }
        fos?.use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)
        }
    }

    private fun startListening(onResult: (String) -> Unit, onPartial: (String) -> Unit) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                onPartial("Error: Speech recognition failed")
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) onResult(matches[0])
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                if (!matches.isNullOrEmpty()) onPartial(matches[0])
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    private fun processPrompt(prompt: String, speak: Boolean, onDone: (String) -> Unit) {
        serviceScope.launch {
            val response = geminiManager.generateResponse(prompt) ?: "Error: No response from AI"
            onDone(response)
            val sid = currentSessionId
            if (!response.startsWith("Error:") && sid != null) {
                saveToHistory(prompt, response)
                firebaseManager.saveHistoryToCloud(sid, prompt, response)
            }
            if (speak && !response.startsWith("Error:")) speakCloud(response)
        }
    }

    private fun processVisionPrompt(prompt: String, bitmap: Bitmap?, speak: Boolean, onDone: (String) -> Unit) {
        serviceScope.launch {
            val response = if (bitmap != null) {
                geminiManager.generateVisionResponse(prompt, bitmap)
            } else {
                geminiManager.generateResponse(prompt)
            } ?: "Error: No response from AI"
            onDone(response)
            val sid = currentSessionId
            if (!response.startsWith("Error:") && sid != null) {
                saveToHistory("[Vision] $prompt", response)
                firebaseManager.saveHistoryToCloud(sid, "[Vision] $prompt", response)
            }
            if (speak && !response.startsWith("Error:")) speakCloud(response)
        }
    }

    private fun saveToHistory(prompt: String, response: String) {
        val sid = currentSessionId ?: return
        serviceScope.launch(Dispatchers.IO) {
            database.historyDao().insertHistory(HistoryItem(sessionId = sid, prompt = prompt, response = response))
        }
    }

    private fun updateLocalUsage(deltaMillis: Long) {
        val sid = currentSessionId ?: return
        lastLocalUsageUpdateRealtime = SystemClock.elapsedRealtime()
        serviceScope.launch(Dispatchers.IO) {
            val session = database.historyDao().getSession(sid) ?: return@launch
            val previousTotal = session.totalUsageTime
            val newTotal = previousTotal + deltaMillis

            val prevMinutes = previousTotal / 60000
            val newMinutes = newTotal / 60000
            val crossedBoundary = (newMinutes / 30) > (prevMinutes / 30)

            val newPurchasedMinutes = if (crossedBoundary) {
                session.purchasedMinutes + 30
            } else {
                session.purchasedMinutes
            }

            database.historyDao().updateSessionUsage(
                sessionId = sid,
                totalUsageTime = newTotal,
                purchasedMinutes = newPurchasedMinutes
            )
        }
    }

    private fun saveSnapshot(bitmap: Bitmap) {
        val sid = currentSessionId ?: return
        serviceScope.launch(Dispatchers.IO) {
            try {
                val file = File(getExternalFilesDir(null), "snapshot_${System.currentTimeMillis()}.jpg")
                val fos = FileOutputStream(file)
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                fos.flush()
                fos.close()
                database.historyDao().insertSnapshot(SnapshotEntity(sessionId = sid, localPath = file.absolutePath))
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun scaleForAi(bitmap: Bitmap, maxDim: Int = 1024): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val maxSide = maxOf(w, h)
        if (maxSide <= maxDim) return bitmap
        val scale = maxDim.toFloat() / maxSide.toFloat()
        val newW = (w * scale).toInt().coerceAtLeast(1)
        val newH = (h * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun speakCloud(text: String) {
        serviceScope.launch(Dispatchers.IO) {
            val audioBytes = cloudSpeechManager.synthesize(text)
            if (audioBytes == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@FloatingService, "Cloud voice failed", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val file = File(cacheDir, "tts_${System.currentTimeMillis()}.mp3")
                file.writeBytes(audioBytes)
                ttsPlayer?.release()
                ttsPlayer = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    setOnCompletionListener {
                        it.release()
                        file.delete()
                    }
                    prepare()
                    start()
                }
            }
        }
    }



    private fun captureScreen(): Bitmap? {
        val projection = mediaProjection ?: return null
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "FipperScreenCapture", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC,
            imageReader?.surface, null, null
        )

        Thread.sleep(1000)

        val image = imageReader?.acquireLatestImage() ?: return null
        val planes = image.planes
        val buffer: ByteBuffer = planes[0].buffer
        val pixelStride = planes[0].pixelStride
        val rowStride = planes[0].rowStride
        val rowPadding = rowStride - pixelStride * width

        val bitmap = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        image.close()
        
        virtualDisplay?.release()
        imageReader?.close()
        
        return Bitmap.createBitmap(bitmap, 0, 0, width, height)
    }

    @Composable
    fun FipperIconButton(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit = {}) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
    }

    @Composable
    fun AIStarIcon() {
        val infiniteTransition = rememberInfiniteTransition(label = "star")
        val rotation by infiniteTransition.animateFloat(
            initialValue = 0f, targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(3000, easing = LinearEasing), RepeatMode.Restart),
            label = "rotation"
        )
        val colorScheme = MaterialTheme.colorScheme
        val starBrush = Brush.linearGradient(listOf(colorScheme.primary, colorScheme.secondary))
        Canvas(modifier = Modifier.size(45.dp)) {
            val path = Path().apply {
                val cx = size.width / 2
                val cy = size.height / 2
                moveTo(cx, 0f)
                quadraticTo(cx, cy, size.width, cy)
                quadraticTo(cx, cy, cx, size.height)
                quadraticTo(cx, cy, 0f, cy)
                quadraticTo(cx, cy, cx, 0f)
                close()
            }
            rotate(rotation) {
                drawPath(path, starBrush)
            }
        }
    }
    
    @Composable
    fun ChatOverlay(aiResponse: String?, isLoading: Boolean, onSend: (String) -> Unit, onNewChat: () -> Unit) {
        var text by remember { mutableStateOf("") }
        Surface(
            modifier = Modifier
                .padding(8.dp)
                .width(300.dp)
                .clip(RoundedCornerShape(24.dp)),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Chat Assistant",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { 
                        text = "" 
                        onNewChat()
                    }) {
                        Text("New Chat", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                    }
                }
                
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .heightIn(min = 40.dp, max = 200.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isLoading) {
                        AIStarIcon()
                    } else if (aiResponse != null) {
                        androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            item {
                                Text(
                                    text = aiResponse,
                                    color = if (aiResponse.startsWith("Error:")) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    fontSize = 14.sp
                                )
                            }
                        }
                    } else {
                        Text("Ready to help!", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    }
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Type something...", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) },
                    trailingIcon = {
                        androidx.compose.material3.IconButton(onClick = {
                            if (text.isNotBlank() && !isLoading) {
                                onSend(text)
                                text = ""
                            }
                        }) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                null,
                                tint = if (isLoading) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    ),
                    shape = RoundedCornerShape(16.dp),
                    maxLines = 3
                )
            }
        }
    }

    @Composable
    fun HistoryOverlay(database: AppDatabase, onClose: () -> Unit) {
        val history by database.historyDao().getAllHistory().collectAsStateWithLifecycle(initialValue = emptyList())
        Surface(
            modifier = Modifier.padding(8.dp).width(300.dp).heightIn(max = 400.dp).clip(RoundedCornerShape(24.dp)),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("History", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { 
                        serviceScope.launch(Dispatchers.IO) { database.historyDao().clearHistory() }
                    }) {
                        Text("Clear All", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                    Icon(
                        Icons.Default.Close,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { onClose() }.padding(start = 8.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyColumn {
                    items(history.size) { index ->
                        val item = history[index]
                        Column(modifier = Modifier.padding(vertical = 8.dp)) {
                            Text("Q: ${item.prompt}", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                            Text("A: ${item.response}", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                            androidx.compose.material3.HorizontalDivider(
                                modifier = Modifier.padding(top = 4.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                            )
                        }
                    }
                }
            }
        }
    }

    internal class MyLifecycleOwner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateRegistryController = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = lifecycleRegistry
        override val viewModelStore: ViewModelStore = ViewModelStore()
        override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
        fun handleLifecycleEvent(event: Lifecycle.Event) = lifecycleRegistry.handleLifecycleEvent(event)
        fun performRestore(savedState: android.os.Bundle?) = savedStateRegistryController.performRestore(savedState)
    }
}
