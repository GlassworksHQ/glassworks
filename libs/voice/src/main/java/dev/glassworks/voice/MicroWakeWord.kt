package dev.glassworks.voice

import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** A loaded wake word model. Not thread-safe: the microphone thread feeds it. */
internal interface WakeDetector : Closeable {
    /** Feeds one microphone frame of 16 kHz mono audio; returns the wake score, 0..1. */
    fun process(frame: ShortArray): Float

    /** Whether it listens to [MicroFeatures], which are computed once for every such model. */
    val usesFeatures: Boolean get() = false

    /** As [process], for a frame whose [features] are there already. One detector gets the one or the other, always. */
    fun process(frame: ShortArray, features: MicroFeatures): Float = process(frame)

    /** How many samples of the last frame had been heard when its score was reached; its size or more for the whole frame. */
    val scoredAt: Int get() = Int.MAX_VALUE
}

/**
 * The input and output quantization of a microWakeWord streaming model: int8 input of [stride]
 * feature rows of 40, uint8 output of one probability.
 */
internal data class MicroTensors(
    val stride: Int,
    val inputScale: Float,
    val inputZeroPoint: Int,
    val outputScale: Float,
    val outputZeroPoint: Int,
)

/**
 * What [MicroFrontend] makes of the microphone, in 10 ms steps: the same for every microWakeWord model, so two words
 * share one ([VoiceEngine]). Not thread-safe.
 */
internal class MicroFeatures {
    private val frontend = MicroFrontend()
    private val pending = ShortArray(MicroFrontend.STEP)
    private var pendingCount = 0

    /** The feature rows of the last [accept], oldest first. */
    val rows = ArrayList<IntArray>()

    /** For each of [rows], how many of the last [accept]'s samples had been heard. */
    val ends = ArrayList<Int>()

    /** How many samples the last [accept] got. */
    var size = 0
        private set

    /** Takes any number of samples. */
    fun accept(samples: ShortArray) {
        rows.clear()
        ends.clear()
        size = samples.size
        var i = 0
        while (i < samples.size) {
            val n = minOf(MicroFrontend.STEP - pendingCount, samples.size - i)
            System.arraycopy(samples, i, pending, pendingCount, n)
            pendingCount += n
            i += n
            if (pendingCount < MicroFrontend.STEP) break
            pendingCount = 0
            // Copied: the frontend writes the next row into the same array.
            rows += (frontend.accept(pending) ?: continue).copyOf()
            ends += i
        }
    }
}

/**
 * microWakeWord's streaming detection, as pymicro-wakeword and ESPHome run it: the audio goes
 * through [MicroFeatures] in 10 ms steps, every [MicroTensors.stride] feature rows are quantized and
 * fed to the model ([invoke]: int8 input -> raw uint8 output), and the score is the mean of the last
 * `window` probabilities (0 until the window is full).
 *
 * Features are quantized like pymicro-wakeword, `round(value * 0.0390625 / scale + zero_point)`
 * (half to even), and clamped to int8 like ESPHome. The model is injected so a JVM test can drive it.
 */
internal class MicroDetector(
    private val tensors: MicroTensors,
    window: Int,
    private val invoke: (ByteArray) -> Int,
) {
    private val own by lazy(LazyThreadSafetyMode.NONE) { MicroFeatures() }
    private val input = ByteArray(tensors.stride * MicroFrontend.CHANNELS)
    private var rows = 0
    private val probabilities = FloatArray(window)
    private var seen = 0

    /** How many samples of the last [accept] led to the score it returned; all of them for 0. */
    var scoredAt = 0
        private set

    /** Feeds any number of samples; returns the highest score reached among them, 0 if none. For a detector on its own. */
    fun accept(samples: ShortArray): Float {
        own.accept(samples)
        return accept(own)
    }

    /** As above, with what the samples' [features] are. */
    fun accept(features: MicroFeatures): Float {
        var best = 0f
        scoredAt = features.size
        for (k in features.rows.indices) {
            val score = step(features.rows[k])
            if (score > best) { best = score; scoredAt = features.ends[k] }
        }
        return best
    }

    private fun step(features: IntArray): Float {
        val base = rows * MicroFrontend.CHANNELS
        for (c in 0 until MicroFrontend.CHANNELS) input[base + c] = quantize(features[c])
        if (++rows < tensors.stride) return 0f
        rows = 0
        val raw = invoke(input)
        probabilities[seen % probabilities.size] = (raw - tensors.outputZeroPoint) * tensors.outputScale
        seen++
        if (seen < probabilities.size) return 0f
        return probabilities.sum() / probabilities.size
    }

    private fun quantize(value: Int): Byte {
        val q = Math.rint(value * 0.0390625 / tensors.inputScale.toDouble() + tensors.inputZeroPoint)
        return q.coerceIn(-128.0, 127.0).toInt().toByte()
    }
}

/** microWakeWord on TFLite: one streaming model, fed by [MicroDetector]. */
internal class MicroWakeWord private constructor(
    private val interpreter: Interpreter,
    model: MicroModel,
) : WakeDetector {

    companion object {
        /**
         * Loads [file] as [model]. With [sha256], the bytes read must have that hash, and TensorFlow Lite gets those same
         * bytes: a file replaced after the check is refused, never loaded unchecked, and a refused one holds nothing (no
         * mapping left behind for the engine's retries to pile up).
         */
        @Throws(ModelsMissingException::class, WakeEngineException::class)
        fun load(file: File, model: MicroModel, sha256: String? = null): MicroWakeWord {
            if (!file.isFile) throw ModelsMissingException("Wake word model missing: $file")
            val buf: ByteBuffer = if (sha256 == null) {
                try {
                    FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
                } catch (e: Throwable) {
                    throw WakeEngineException("Failed to load $file: ${e.message}", e)
                }
            } else {
                // A custom word's model is at most ModelFetcher.MAX_BYTES; a bigger file can't be the one checked.
                if (file.length() > ModelFetcher.MAX_BYTES) throw ModelsMissingException("$file is larger than a model", ModelFailure.CheckFailed)
                val bytes = try { file.readBytes() } catch (e: java.io.IOException) { throw WakeEngineException("Failed to read $file: ${e.message}", e) }
                if (ModelFetcher.sha256(ByteBuffer.wrap(bytes)) != sha256) {
                    throw ModelsMissingException("$file doesn't match the hash taken when it was added", ModelFailure.CheckFailed)
                }
                ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).apply { rewind() }
            }
            val interpreter = try {
                Interpreter(buf, Interpreter.Options().setNumThreads(1))
            } catch (e: Throwable) {
                throw WakeEngineException("Failed to load $file: ${e.message}", e)
            }
            return try {
                MicroWakeWord(interpreter, model)
            } catch (e: Throwable) {
                interpreter.close()
                throw WakeEngineException("Unexpected microWakeWord model $file: ${e.message}", e)
            }
        }
    }

    private val inTensor = interpreter.getInputTensor(0)
    private val outTensor = interpreter.getOutputTensor(0)
    private val tensors = MicroTensors(
        stride = inTensor.shape()[1],
        inputScale = inTensor.quantizationParams().scale,
        inputZeroPoint = inTensor.quantizationParams().zeroPoint,
        outputScale = outTensor.quantizationParams().scale,
        outputZeroPoint = outTensor.quantizationParams().zeroPoint,
    )

    init {
        require(inTensor.dataType() == DataType.INT8) { "expected int8 input, got ${inTensor.dataType()}" }
        require(outTensor.dataType() == DataType.UINT8) { "expected uint8 output, got ${outTensor.dataType()}" }
        require(inTensor.numElements() == tensors.stride * MicroFrontend.CHANNELS) { "input ${inTensor.shape().contentToString()}" }
        require(outTensor.numElements() == 1) { "output ${outTensor.shape().contentToString()}" }
    }

    private val inBuf = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
    private val outBuf = ByteBuffer.allocateDirect(outTensor.numBytes()).order(ByteOrder.nativeOrder())

    private val detector = MicroDetector(tensors, model.window) { input ->
        inBuf.clear()
        inBuf.put(input)
        inBuf.rewind()
        outBuf.clear()
        interpreter.run(inBuf, outBuf)
        outBuf.get(0).toInt() and 0xFF
    }

    override fun process(frame: ShortArray): Float = detector.accept(frame)

    override val usesFeatures: Boolean get() = true

    override fun process(frame: ShortArray, features: MicroFeatures): Float = detector.accept(features)

    override val scoredAt: Int get() = detector.scoredAt

    override fun close() = interpreter.close()
}
