package com.zhixu.app.feature.schedule.easteregg

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Low-latency audio controller dedicated to schedule easter egg characters:
 * - Uses [AudioAttributes.USAGE_MEDIA] so sounds follow the standard media volume stream and remain
 *   audible regardless of system touch-sound or silent-ringer toggles.
 * - Preloads both character clips asynchronously into a low-latency [SoundPool].
 * - Automatically falls back to [MediaPlayer] (with explicit error logging, never silent failure)
 *   if [SoundPool] has not yet finished decoding on a cold tap, fails to decode a container/format,
 *   exceeds OEM sample buffer limits, or returns `0` from `SoundPool.play`.
 * - Requests lightweight transient duck audio focus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) without
 *   blocking playback, stops previous active playback cleanly on rapid clicks, and releases all
 *   native handles on lifecycle pause/dispose.
 */
class EasterEggSoundPlayer(context: Context) {

    private enum class LoadState { LOADING, LOADED, FAILED }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val released = AtomicBoolean(false)
    private val lastStreamId = AtomicInteger(0)
    private val playbackLock = Any()

    private val soundIdByChar = ConcurrentHashMap<ScheduleEasterEggCharacter, Int>()
    private val charBySoundId = ConcurrentHashMap<Int, ScheduleEasterEggCharacter>()
    private val loadStateByChar = ConcurrentHashMap<ScheduleEasterEggCharacter, LoadState>()

    private var activeMediaPlayer: MediaPlayer? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val soundPool: SoundPool? = try {
        SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(audioAttributes)
            .build()
            .apply {
                setOnLoadCompleteListener { _, sampleId, status ->
                    val character = charBySoundId[sampleId]
                    if (released.get()) return@setOnLoadCompleteListener
                    if (status == 0) {
                        if (character != null) {
                            loadStateByChar[character] = LoadState.LOADED
                        }
                        Log.d(TAG, "SoundPool loaded character=${character?.id} sampleId=$sampleId")
                    } else {
                        if (character != null) {
                            loadStateByChar[character] = LoadState.FAILED
                        }
                        Log.e(
                            TAG,
                            "SoundPool load failed for character=${character?.id} " +
                                "res=${character?.soundRes} sampleId=$sampleId status=$status; " +
                                "MediaPlayer fallback enabled"
                        )
                    }
                }
            }
    } catch (e: Throwable) {
        Log.e(TAG, "Failed to initialize SoundPool; will use MediaPlayer fallback", e)
        null
    }

    init {
        val pool = soundPool
        if (pool != null) {
            for (character in ScheduleEasterEggCharacter.entries) {
                loadStateByChar[character] = LoadState.LOADING
                try {
                    val sid = pool.load(appContext, character.soundRes, 1)
                    if (sid > 0) {
                        soundIdByChar[character] = sid
                        charBySoundId[sid] = character
                    } else {
                        loadStateByChar[character] = LoadState.FAILED
                        Log.e(
                            TAG,
                            "SoundPool.load returned invalid id=$sid for character=${character.id} res=${character.soundRes}"
                        )
                    }
                } catch (e: Throwable) {
                    loadStateByChar[character] = LoadState.FAILED
                    Log.e(
                        TAG,
                        "Exception loading SoundPool resource for character=${character.id} res=${character.soundRes}",
                        e
                    )
                }
            }
        } else {
            for (character in ScheduleEasterEggCharacter.entries) {
                loadStateByChar[character] = LoadState.FAILED
            }
        }
    }

    fun play(character: ScheduleEasterEggCharacter) {
        if (released.get()) {
            Log.w(TAG, "Ignoring play(${character.id}): EasterEggSoundPlayer already released")
            return
        }
        requestTransientAudioFocus()
        stopActivePlaybackLocked()

        val pool = soundPool
        val sid = soundIdByChar[character] ?: 0
        val state = loadStateByChar[character]
        if (pool != null && sid > 0 && state == LoadState.LOADED) {
            try {
                val streamId = pool.play(sid, 1f, 1f, 1, 0, 1f)
                if (streamId != 0) {
                    lastStreamId.set(streamId)
                    return
                }
                Log.w(
                    TAG,
                    "SoundPool.play returned 0 for character=${character.id} sid=$sid res=${character.soundRes}; falling back to MediaPlayer"
                )
            } catch (e: Throwable) {
                Log.e(
                    TAG,
                    "SoundPool.play threw for character=${character.id} sid=$sid; falling back to MediaPlayer",
                    e
                )
            }
        } else {
            Log.d(
                TAG,
                "Using MediaPlayer fallback for character=${character.id} (soundPoolReady=${pool != null}, sid=$sid, loadState=$state)"
            )
        }

        playWithMediaPlayerFallback(character)
    }

    private fun playWithMediaPlayerFallback(character: ScheduleEasterEggCharacter) {
        synchronized(playbackLock) {
            if (released.get()) return
            releaseActiveMediaPlayerLocked()

            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(audioAttributes)
                mp.setVolume(1f, 1f)
                val afd = appContext.resources.openRawResourceFd(character.soundRes)
                if (afd == null) {
                    Log.e(
                        TAG,
                        "openRawResourceFd returned null for character=${character.id} res=${character.soundRes}"
                    )
                    mp.release()
                    return
                }
                afd.use {
                    mp.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                }
                mp.setOnErrorListener { player, what, extra ->
                    Log.e(
                        TAG,
                        "MediaPlayer error for character=${character.id} res=${character.soundRes}: what=$what extra=$extra"
                    )
                    synchronized(playbackLock) {
                        if (activeMediaPlayer === player) {
                            activeMediaPlayer = null
                        }
                    }
                    try {
                        player.release()
                    } catch (e: Throwable) {
                        Log.w(TAG, "MediaPlayer release after error failed", e)
                    }
                    true
                }
                mp.setOnCompletionListener { player ->
                    synchronized(playbackLock) {
                        if (activeMediaPlayer === player) {
                            activeMediaPlayer = null
                        }
                    }
                    try {
                        player.release()
                    } catch (e: Throwable) {
                        Log.w(TAG, "MediaPlayer release on completion failed", e)
                    }
                    abandonAudioFocus()
                }
                mp.prepare()
                mp.start()
                activeMediaPlayer = mp
            } catch (e: Throwable) {
                Log.e(
                    TAG,
                    "MediaPlayer fallback playback failed for character=${character.id} res=${character.soundRes}",
                    e
                )
                try {
                    mp.release()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun stopActivePlaybackLocked() {
        val prevStream = lastStreamId.getAndSet(0)
        if (prevStream != 0) {
            try {
                soundPool?.stop(prevStream)
            } catch (e: Throwable) {
                Log.w(TAG, "SoundPool.stop failed for stream=$prevStream", e)
            }
        }
        synchronized(playbackLock) {
            releaseActiveMediaPlayerLocked()
        }
    }

    private fun releaseActiveMediaPlayerLocked() {
        val prevMp = activeMediaPlayer
        activeMediaPlayer = null
        if (prevMp != null) {
            try {
                if (prevMp.isPlaying) {
                    prevMp.stop()
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Stopping previous fallback MediaPlayer failed", e)
            }
            try {
                prevMp.release()
            } catch (e: Throwable) {
                Log.w(TAG, "Releasing previous fallback MediaPlayer failed", e)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun requestTransientAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = activeFocusRequest ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(audioAttributes)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .build()
                    .also { activeFocusRequest = it }
                val res = am.requestAudioFocus(request)
                if (res != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    Log.w(TAG, "Transient audio focus not granted (result=$res); continuing playback")
                }
            } else {
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Audio focus request threw exception; continuing playback", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                am.abandonAudioFocus(null)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Abandon audio focus threw exception", e)
        }
    }

    fun pause() {
        if (released.get()) return
        stopActivePlaybackLocked()
        abandonAudioFocus()
    }

    fun resume() {
        // Intentionally no-op: stopping active streams on pause avoids stuck SoundPool autoPause state.
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        stopActivePlaybackLocked()
        abandonAudioFocus()
        try {
            soundPool?.release()
        } catch (e: Throwable) {
            Log.w(TAG, "SoundPool.release threw exception", e)
        }
        soundIdByChar.clear()
        charBySoundId.clear()
        loadStateByChar.clear()
    }

    companion object {
        private const val TAG = "EasterEggSoundPlayer"
    }
}

/**
 * Lifecycle-scoped [EasterEggSoundPlayer] mounted ONLY when [enabled] is true and released
 * immediately when disabled or when the Schedule screen leaves composition.
 */
@Composable
fun rememberEasterEggSoundPlayer(enabled: Boolean): EasterEggSoundPlayer? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(enabled, context) {
        if (enabled) EasterEggSoundPlayer(context) else null
    }

    DisposableEffect(player, lifecycleOwner) {
        if (player == null) {
            onDispose {}
        } else {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> player.pause()
                    Lifecycle.Event.ON_RESUME -> player.resume()
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                player.release()
            }
        }
    }

    return player
}

/**
 * Soft plush-doll interactive button rendered inside an unoccupied blank schedule slot:
 * - Asymmetric volume-preserving compression on press (`scaleX = 1.16f`, `scaleY = 0.76f`,
 *   bottom-anchored `TransformOrigin(0.5f, 0.80f)`, subtle downward sink + alternating wobble).
 * - Elastic spring overshoot rebound on release (`dampingRatio = 0.36f`, `stiffness = 380f`).
 * - Sound triggers directly from pointer input (on verified press-hold at 90ms or immediately on
 *   tap release) and NEVER depends on animation completion callbacks; scroll/week-swipe drags cancel
 *   cleanly without accidental audio playback.
 * - Uses `graphicsLayer { clip = false }` and `ContentScale.Fit` so character artwork stays intact
 *   with zero edge clipping or surrounding layout jitter.
 */
@Composable
fun PlushEasterEggButton(
    placement: ScheduleEasterEggPlacement,
    isDark: Boolean,
    onPlaySound: (ScheduleEasterEggCharacter) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnPlaySound by rememberUpdatedState(onPlaySound)

    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    val scaleXAnim = remember(placement.id) { Animatable(1f) }
    val scaleYAnim = remember(placement.id) { Animatable(1f) }
    val offsetYDpAnim = remember(placement.id) { Animatable(0f) }
    val rotationAnim = remember(placement.id) { Animatable(0f) }
    var tapParity by remember(placement.id) { mutableIntStateOf(0) }

    val tintColor = when (placement.character) {
        ScheduleEasterEggCharacter.TAFFY -> if (isDark) Color(0xFFFF8EC6) else Color(0xFFFF69B4)
        ScheduleEasterEggCharacter.NAIWA -> if (isDark) Color(0xFFFFCA4F) else Color(0xFFF5A623)
    }
    val cardBg = tintColor.copy(alpha = if (isDark) 0.14f else 0.10f)
    val cardBorder = tintColor.copy(alpha = if (isDark) 0.28f else 0.20f)
    val shape = RoundedCornerShape(8.dp)

    suspend fun animateSquish(wobbleDir: Float) {
        if (!animationsEnabled) return
        coroutineScope {
            launch {
                scaleXAnim.animateTo(1.16f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
            }
            launch {
                scaleYAnim.animateTo(0.76f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
            }
            launch {
                offsetYDpAnim.animateTo(4.2f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
            }
            launch {
                rotationAnim.animateTo(wobbleDir * 3.4f, tween(durationMillis = 80, easing = FastOutSlowInEasing))
            }
        }
    }

    suspend fun animatePlushRebound() {
        if (!animationsEnabled) {
            scaleXAnim.snapTo(1f)
            scaleYAnim.snapTo(1f)
            offsetYDpAnim.snapTo(0f)
            rotationAnim.snapTo(0f)
            return
        }
        val plushSpring = spring<Float>(
            dampingRatio = 0.36f,
            stiffness = 380f
        )
        val tiltSpring = spring<Float>(
            dampingRatio = 0.42f,
            stiffness = 320f
        )
        coroutineScope {
            launch { scaleXAnim.animateTo(1f, plushSpring) }
            launch { scaleYAnim.animateTo(1f, plushSpring) }
            launch { offsetYDpAnim.animateTo(0f, plushSpring) }
            launch { rotationAnim.animateTo(0f, tiltSpring) }
        }
    }

    Box(
        modifier = modifier
            .semantics {
                contentDescription = "${placement.character.displayName}彩蛋"
                role = Role.Button
            }
            .pointerInput(placement.id, placement.character, animationsEnabled) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val wobbleDir = if (tapParity % 2 == 0) 1f else -1f
                    var soundTriggered = false
                    val squishJob = scope.launch {
                        animateSquish(wobbleDir)
                    }
                    // If the user presses and holds the plush without dragging for 90ms, trigger audio
                    // right at peak squish (independent of animation callbacks).
                    val pressAudioJob = scope.launch {
                        delay(90L)
                        if (!soundTriggered) {
                            soundTriggered = true
                            currentOnPlaySound(placement.character)
                        }
                    }
                    val up = waitForUpOrCancellation()
                    pressAudioJob.cancel()
                    if (up != null) {
                        up.consume()
                        tapParity++
                        if (!soundTriggered) {
                            soundTriggered = true
                            currentOnPlaySound(placement.character)
                        }
                        scope.launch {
                            // Ensure even a very quick tap visibly completes the soft plush compression before bouncing back
                            if (animationsEnabled && scaleYAnim.value > 0.86f) {
                                squishJob.cancel()
                                animateSquish(wobbleDir)
                            } else {
                                squishJob.join()
                            }
                            animatePlushRebound()
                        }
                    } else {
                        // Gesture cancelled by parent scroll / week swipe: gently restore
                        squishJob.cancel()
                        scope.launch { animatePlushRebound() }
                    }
                }
            }
            .graphicsLayer {
                clip = false
            },
        contentAlignment = Alignment.Center
    ) {
        // Soft subtle tinted cell backdrop that harmonizes with course cards without altering slot size
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(cardBg, shape)
                .border(0.75.dp, cardBorder, shape)
        )

        // Whole-character plush artwork transformed seamlessly on GPU with zero edge clipping
        Image(
            painter = painterResource(id = placement.character.drawableRes),
            contentDescription = placement.character.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 2.dp, vertical = 3.dp)
                .graphicsLayer {
                    clip = false
                    transformOrigin = TransformOrigin(0.5f, 0.80f)
                    scaleX = scaleXAnim.value
                    scaleY = scaleYAnim.value
                    translationY = with(density) { offsetYDpAnim.value.dp.toPx() }
                    rotationZ = rotationAnim.value
                }
        )
    }
}
