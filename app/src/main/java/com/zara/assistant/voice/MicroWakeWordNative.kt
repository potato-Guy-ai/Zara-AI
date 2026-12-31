
package com.zara.assistant.voice

import java.io.Closeable
import java.nio.ByteBuffer

class MicroWakeWordNative(
    modelBuffer: ByteBuffer,
    featureStepSizeMs: Int = 10,
    probabilityCutoff: Float = 0.97f,
    slidingWindowSize: Int = 5
) : Closeable {

    private var nativeHandle: Long = 0

    init {
        require(modelBuffer.isDirect) {
            "Model buffer must be direct"
        }
        require(featureStepSizeMs > 0)
        require(slidingWindowSize > 0)
        require(probabilityCutoff in 0f..1f)

        ensureLibraryLoaded()

        nativeHandle = nativeCreate(
            modelBuffer,
            16000,
            featureStepSizeMs,
            probabilityCutoff,
            slidingWindowSize
        )

        check(nativeHandle != 0L) {
            "Failed to create MicroWakeWord engine"
        }
    }

    @Synchronized
    fun processAudio(samples: ShortArray): Boolean {
        check(nativeHandle != 0L) { "Engine is closed" }
        return nativeProcessAudio(nativeHandle, samples)
    }

    @Synchronized
    override fun close() {
        if (nativeHandle != 0L) {
            nativeDestroy(nativeHandle)
            nativeHandle = 0
        }
    }

    private companion object {

        private val libraryLoaded: Unit by lazy {
            System.loadLibrary("microwakeword")
        }

        private fun ensureLibraryLoaded() {
            libraryLoaded
        }
        @JvmStatic
        private external fun nativeReset(handle: Long)
        
        @JvmStatic
        private external fun nativeCreate(
            modelBuffer: ByteBuffer,
            sampleRate: Int,
            featureStepSizeMs: Int,
            probabilityCutoff: Float,
            slidingWindowSize: Int
        ): Long

        @JvmStatic
        private external fun nativeProcessAudio(
            handle: Long,
            samples: ShortArray
        ): Boolean

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }
}
