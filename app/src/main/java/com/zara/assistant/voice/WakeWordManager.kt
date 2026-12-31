
package com.zara.assistant.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.zara.assistant.utils.ZaraLogger
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WakeWordManager(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val READ_SIZE = 1600 // 100 ms of audio
        private const val MODEL_PATH = "microwakeword/hey_jarvis.tflite"
    }

    @Volatile
    private var paused = false

    @Volatile
    private var running = false

    @Volatile
    private var recorder: AudioRecord? = null

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var callback: (() -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    @Synchronized
    fun start(onDetected: () -> Unit) {
        callback = onDetected
        paused = false
        startCapture()
    }

    @Synchronized
    fun pause() {
        paused = true
        stopCapture()
    }

    @Synchronized
    fun resume() {
        paused = false
        startCapture()
    }

    @Synchronized
    fun stop() {
        paused = true
        callback = null
        stopCapture()
    }

    private fun startCapture() {
        if (paused || callback == null) return
        if (worker?.isAlive == true) return

        running = true

        worker = Thread({
            runWakeWordDetection()
        }, "Zara-WakeWord").also {
            it.start()
        }
    }

    private fun stopCapture() {
        running = false

        try {
            recorder?.stop()
        } catch (_: Exception) {
        }

        val currentWorker = worker

        if (currentWorker != null && currentWorker !== Thread.currentThread()) {
            try {
                currentWorker.join(2000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun runWakeWordDetection() {
        var audioRecord: AudioRecord? = null
        var engine: MicroWakeWordNative? = null

        try {
            ZaraLogger.d("Loading Hey Jarvis model")

            val modelBytes = context.assets.open(MODEL_PATH).use {
                it.readBytes()
            }

            val modelBuffer = ByteBuffer
                .allocateDirect(modelBytes.size)
                .order(ByteOrder.nativeOrder())

            modelBuffer.put(modelBytes)
            modelBuffer.flip()

            engine = MicroWakeWordNative(
                modelBuffer = modelBuffer,
                featureStepSizeMs = 10,
                probabilityCutoff = 0.97f,
                slidingWindowSize = 5
            )

            ZaraLogger.d("Hey Jarvis engine initialized")

            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            check(minBufferSize > 0) {
                "Invalid AudioRecord buffer size: $minBufferSize"
            }

            val bufferBytes = maxOf(minBufferSize, READ_SIZE * 2)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )

            check(audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                "AudioRecord initialization failed"
            }

            recorder = audioRecord

            audioRecord.startRecording()

            check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord failed to start"
            }

            ZaraLogger.d("Wake word microphone recording started")

            val samples = ShortArray(READ_SIZE)

            while (running) {
                val count = audioRecord.read(
                    samples,
                    0,
                    samples.size,
                    AudioRecord.READ_BLOCKING
                )

                if (!running) break

                if (count > 0) {
                    if (engine.processAudio(
                            if (count == samples.size) samples
                            else samples.copyOf(count)
                        )
                    ) {
                        ZaraLogger.d("Hey Jarvis detected")

                        running = false

                        val detectedCallback = callback

                        mainHandler.post {
                            if (!paused) {
                                detectedCallback?.invoke()
                            }
                        }

                        break
                    }
                } else if (count < 0) {
                    ZaraLogger.e("AudioRecord read error: $count")
                    break
                }
            }

        } catch (e: Throwable) {
            ZaraLogger.e("Wake word engine error: ${e.message}")
        } finally {
            running = false

            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }

            audioRecord?.release()
            engine?.close()

            recorder = null

            ZaraLogger.d("Wake word microphone released")
        }
    }
}
