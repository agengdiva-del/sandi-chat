package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sqrt

class VoiceAudioEngine(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Voice Note Recording State
    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var recordStartTimeMs: Long = 0L

    // Voice Note Playback State
    private var mediaPlayer: MediaPlayer? = null
    private val _playingMessageId = MutableStateFlow<String?>(null)
    val playingMessageId: StateFlow<String?> = _playingMessageId.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()
    private var playbackProgressJob: Job? = null

    // Live Call Audio State
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var callCaptureJob: Job? = null
    private var toneGenerator: ToneGenerator? = null

    private val _micAmplitude = MutableStateFlow(0f)
    val micAmplitude: StateFlow<Float> = _micAmplitude.asStateFlow()

    @Suppress("DEPRECATION")
    fun startVoiceNoteRecording(): Boolean {
        stopVoiceNoteRecording()
        return try {
            val outFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(16_000)
                setAudioSamplingRate(16_000)
                setMaxDuration(30_000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = recorder
            recordingFile = outFile
            recordStartTimeMs = System.currentTimeMillis()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start voice note recording", e)
            cleanupRecorder()
            false
        }
    }

    fun getCurrentRecordingAmplitude(): Float {
        return try {
            val maxAmp = mediaRecorder?.maxAmplitude ?: 0
            (maxAmp / 32767f).coerceIn(0f, 1f)
        } catch (_: Exception) {
            0f
        }
    }

    fun stopVoiceNoteRecording(): Pair<ByteArray, Int>? {
        val file = recordingFile ?: return null
        val durationSec = ((System.currentTimeMillis() - recordStartTimeMs) / 1000L).toInt().coerceAtLeast(1)
        return try {
            mediaRecorder?.apply {
                stop()
                release()
            }
            mediaRecorder = null
            recordingFile = null
            val bytes = if (file.exists()) file.readBytes() else ByteArray(0)
            file.delete()
            if (bytes.isEmpty()) null else Pair(bytes, durationSec)
        } catch (e: Exception) {
            Log.w(TAG, "Recording stopped early or failed: ${e.message}")
            cleanupRecorder()
            file.delete()
            null
        }
    }

    fun cancelVoiceNoteRecording() {
        cleanupRecorder()
        recordingFile?.delete()
        recordingFile = null
    }

    private fun cleanupRecorder() {
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null
    }

    fun togglePlayVoiceNote(
        messageId: String,
        audioBytes: ByteArray,
        scope: CoroutineScope
    ) {
        if (_playingMessageId.value == messageId) {
            stopVoiceNotePlayback()
            return
        }
        stopVoiceNotePlayback()
        try {
            val tempFile = File(context.cacheDir, "play_$messageId.m4a")
            tempFile.writeBytes(audioBytes)
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(tempFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    stopVoiceNotePlayback()
                    tempFile.delete()
                }
                start()
            }
            mediaPlayer = player
            _playingMessageId.value = messageId
            _playbackProgress.value = 0f

            playbackProgressJob = scope.launch {
                while (isActive && _playingMessageId.value == messageId) {
                    val dur = player.duration.coerceAtLeast(1)
                    val pos = player.currentPosition.coerceAtLeast(0)
                    _playbackProgress.value = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                    delay(80L)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play voice note", e)
            stopVoiceNotePlayback()
        }
    }

    fun stopVoiceNotePlayback() {
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        runCatching {
            mediaPlayer?.stop()
        }
        runCatching {
            mediaPlayer?.release()
        }
        mediaPlayer = null
        _playingMessageId.value = null
        _playbackProgress.value = 0f
    }

    fun startRingbackTone() {
        stopRingbackTone()
        runCatching {
            toneGenerator = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 45).apply {
                startTone(ToneGenerator.TONE_SUP_RINGTONE)
            }
        }
    }

    fun stopRingbackTone() {
        runCatching {
            toneGenerator?.stopTone()
            toneGenerator?.release()
        }
        toneGenerator = null
    }

    fun setSpeakerphone(enabled: Boolean) {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = enabled
        }
    }

    @SuppressLint("MissingPermission")
    fun startLiveCallAudio(
        scope: CoroutineScope,
        isMutedProvider: () -> Boolean,
        onVadAudioChunk: (ByteArray) -> Unit
    ) {
        stopLiveCallAudio()
        val sampleRate = 8000
        val minRecBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val minPlayBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minPlayBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().apply { play() }
        }.onFailure {
            Log.w(TAG, "AudioTrack init unavailable: ${it.message}")
        }

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minRecBuf * 2
            )
        }.getOrNull()

        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord not initialized; mic capture skipped")
            return
        }

        audioRecord = recorder
        recorder.startRecording()

        callCaptureJob = scope.launch(Dispatchers.IO) {
            val readBuf = ShortArray(800) // 100ms at 8kHz
            val chunkBuffer = ByteArrayOutputStream()
            var activeChunks = 0
            var chunkCount = 0

            while (isActive) {
                val read = recorder.read(readBuf, 0, readBuf.size)
                if (read > 0) {
                    val muted = isMutedProvider()
                    if (muted) {
                        _micAmplitude.value = 0f
                        chunkBuffer.reset()
                        chunkCount = 0
                        activeChunks = 0
                        continue
                    }

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = readBuf[i].toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read)
                    val normalized = (rms / 8000.0).toFloat().coerceIn(0f, 1f)
                    _micAmplitude.value = normalized

                    if (rms > 280.0) {
                        activeChunks++
                    }
                    for (i in 0 until read) {
                        val sample = readBuf[i].toInt()
                        chunkBuffer.write(sample and 0xFF)
                        chunkBuffer.write((sample shr 8) and 0xFF)
                    }
                    chunkCount++

                    // Relay ~800ms chunk when voice activity is detected
                    if (chunkCount >= 8) {
                        if (activeChunks >= 2 && chunkBuffer.size() <= 24_000) {
                            onVadAudioChunk(chunkBuffer.toByteArray())
                        }
                        chunkBuffer.reset()
                        chunkCount = 0
                        activeChunks = 0
                    }
                }
            }
        }
    }

    fun playIncomingPcmFrame(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        runCatching {
            audioTrack?.write(pcmBytes, 0, pcmBytes.size)
        }
    }

    fun stopLiveCallAudio() {
        stopRingbackTone()
        callCaptureJob?.cancel()
        callCaptureJob = null
        _micAmplitude.value = 0f

        runCatching {
            audioRecord?.stop()
        }
        runCatching {
            audioRecord?.release()
        }
        audioRecord = null

        runCatching {
            audioTrack?.stop()
        }
        runCatching {
            audioTrack?.release()
        }
        audioTrack = null

        runCatching {
            audioManager.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        }
    }

    fun release() {
        stopVoiceNoteRecording()
        stopVoiceNotePlayback()
        stopLiveCallAudio()
    }

    private companion object {
        const val TAG = "VoiceAudioEngine"
    }
}
