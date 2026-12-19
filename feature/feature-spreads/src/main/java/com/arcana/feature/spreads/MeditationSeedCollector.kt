package com.arcana.feature.spreads

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.MotionEvent
import com.arcana.core.domain.shuffle.DrawSession
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom

data class TouchSampleRecord(
    val action: Int,
    val eventTimeMs: Long,
    val elapsedRealtimeNanos: Long,
    val pointerIndex: Int,
    val pointerId: Int,
    val xPercent: Float,
    val yPercent: Float,
    val pressure: Float,
    val size: Float,
    val touchMajor: Float,
    val touchMinor: Float,
    val isHistorical: Boolean,
)

data class SensorSampleRecord(
    val sensorType: Int,
    val sensorTimestampNanos: Long,
    val values: FloatArray,
)

data class SensorAccuracyRecord(
    val sensorType: Int?,
    val accuracy: Int,
    val callbackTimestampNanos: Long,
)

data class DrawQuestionInput(
    val originalText: String,
    val capturedAtNano: Long,
)

data class RawHoldCaptureBundle(
    val downNano: Long,
    val upNano: Long,
    val durationNano: Long,
    val touchRecords: List<TouchSampleRecord>,
    val sensorRecords: List<SensorSampleRecord>,
    val accuracyRecords: List<SensorAccuracyRecord>,
    val windowTruncated: Boolean = false,
    val droppedTouchCount: Int = 0,
    val droppedSensorCounts: Map<Int, Int> = emptyMap(),
    val droppedAccuracyCount: Int = 0,
)

data class DrawSeedInput(
    val question: DrawQuestionInput,
    val holdCapture: RawHoldCaptureBundle,
)

/**
 * Rolling 60-second bounded ring buffer preserving the most recent entries
 * and tracking how many older entries were evicted.
 */
internal class RollingRingBuffer<T>(
    private val maxCapacity: Int,
    private val maxWindowNanos: Long,
    private val timestampOf: (T) -> Long,
) {
    private val deque = ArrayDeque<T>(minOf(maxCapacity, 256))
    var expiredCount: Int = 0
        private set
    var capacityEvictedCount: Int = 0
        private set
    val droppedCount: Int
        get() = expiredCount + capacityEvictedCount

    fun add(item: T, nowNano: Long) {
        evictExpired(nowNano)
        while (deque.size >= maxCapacity) {
            deque.removeFirst()
            capacityEvictedCount++
        }
        deque.addLast(item)
    }

    fun snapshot(nowNano: Long): List<T> {
        evictExpired(nowNano)
        return deque.toList()
    }

    fun clear() {
        deque.clear()
        expiredCount = 0
        capacityEvictedCount = 0
    }

    private fun evictExpired(nowNano: Long) {
        val cutoff = nowNano - maxWindowNanos
        while (deque.isNotEmpty() && timestampOf(deque.first()) < cutoff) {
            deque.removeFirst()
            expiredCount++
        }
    }
}

/**
 * Collects touch (including historical points) and available motion/environment
 * sensor events during a long-press meditation hold. Uses a rolling 60-second
 * window with separate per-category ring buffers so long holds cannot exhaust
 * memory. Eviction counts are explicitly recorded in [RawHoldCaptureBundle].
 */
class MeditationSeedCollector(context: Context) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val lock = Any()
    private var active = false
    private var downNano = 0L

    private val touchBuffer = RollingRingBuffer<TouchSampleRecord>(
        maxCapacity = MAX_TOUCH_RECORDS,
        maxWindowNanos = MAX_WINDOW_NANOS,
        timestampOf = { it.elapsedRealtimeNanos },
    )
    private val sensorBuffers = mutableMapOf<Int, RollingRingBuffer<SensorSampleRecord>>()
    private val accuracyBuffer = RollingRingBuffer<SensorAccuracyRecord>(
        maxCapacity = MAX_ACCURACY_RECORDS,
        maxWindowNanos = MAX_WINDOW_NANOS,
        timestampOf = { it.callbackTimestampNanos },
    )

    private val watchedTypes = intArrayOf(
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_MAGNETIC_FIELD,
    )

    fun startHold(event: MotionEvent, widthPx: Float, heightPx: Float) {
        synchronized(lock) {
            if (active) return
            clearBuffersLocked()
            downNano = SystemClock.elapsedRealtimeNanos()
            active = true
            recordMotionEventLocked(event, widthPx, heightPx)
        }
        registerSensors()
    }

    fun recordMove(event: MotionEvent, widthPx: Float, heightPx: Float) {
        synchronized(lock) {
            if (!active) return
            recordMotionEventLocked(event, widthPx, heightPx)
        }
    }

    fun finishHold(event: MotionEvent, widthPx: Float, heightPx: Float): RawHoldCaptureBundle? {
        unregisterSensors()
        synchronized(lock) {
            if (!active) return null
            recordMotionEventLocked(event, widthPx, heightPx)
            val upNano = SystemClock.elapsedRealtimeNanos()
            val touchSnap = touchBuffer.snapshot(upNano)
            val droppedTouch = touchBuffer.droppedCount

            val sensorSnap = mutableListOf<SensorSampleRecord>()
            val droppedSensors = mutableMapOf<Int, Int>()
            for ((type, buf) in sensorBuffers) {
                sensorSnap.addAll(buf.snapshot(upNano))
                if (buf.droppedCount > 0) {
                    droppedSensors[type] = buf.droppedCount
                }
            }
            // Sorting is deferred to DrawSeedBuilder on Dispatchers.Default.
            val accSnap = accuracyBuffer.snapshot(upNano)
            val droppedAcc = accuracyBuffer.droppedCount
            val truncated = droppedTouch > 0 || droppedSensors.isNotEmpty() || droppedAcc > 0

            val bundle = RawHoldCaptureBundle(
                downNano = downNano,
                upNano = upNano,
                durationNano = (upNano - downNano).coerceAtLeast(0L),
                touchRecords = touchSnap,
                sensorRecords = sensorSnap,
                accuracyRecords = accSnap,
                windowTruncated = truncated,
                droppedTouchCount = droppedTouch,
                droppedSensorCounts = droppedSensors.toMap(),
                droppedAccuracyCount = droppedAcc,
            )
            clearLocked()
            return bundle
        }
    }

    fun cancelHold() {
        unregisterSensors()
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun clearLocked() {
        active = false
        downNano = 0L
        clearBuffersLocked()
    }

    private fun clearBuffersLocked() {
        touchBuffer.clear()
        sensorBuffers.values.forEach { it.clear() }
        sensorBuffers.clear()
        accuracyBuffer.clear()
    }

    private fun registerSensors() {
        val manager = sensorManager ?: return
        for (type in watchedTypes) {
            val sensor = manager.getDefaultSensor(type) ?: continue
            manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    private fun unregisterSensors() {
        sensorManager?.unregisterListener(this)
    }

    private fun recordMotionEventLocked(event: MotionEvent, widthPx: Float, heightPx: Float) {
        val safeW = widthPx.coerceAtLeast(1f)
        val safeH = heightPx.coerceAtLeast(1f)
        val nowNano = SystemClock.elapsedRealtimeNanos()
        val action = event.actionMasked
        val pointerCount = event.pointerCount

        val historySize = event.historySize
        val currentEventTimeMs = event.eventTime
        for (h in 0 until historySize) {
            val hTimeMs = event.getHistoricalEventTime(h)
            val sampleNano = nowNano - (currentEventTimeMs - hTimeMs).coerceAtLeast(0L) * 1_000_000L
            for (p in 0 until pointerCount) {
                touchBuffer.add(
                    TouchSampleRecord(
                        action = action,
                        eventTimeMs = hTimeMs,
                        elapsedRealtimeNanos = sampleNano,
                        pointerIndex = p,
                        pointerId = event.getPointerId(p),
                        xPercent = event.getHistoricalX(p, h) / safeW,
                        yPercent = event.getHistoricalY(p, h) / safeH,
                        pressure = event.getHistoricalPressure(p, h),
                        size = event.getHistoricalSize(p, h),
                        touchMajor = event.getHistoricalTouchMajor(p, h),
                        touchMinor = event.getHistoricalTouchMinor(p, h),
                        isHistorical = true,
                    ),
                    nowNano,
                )
            }
        }

        val eventTimeMs = event.eventTime
        for (p in 0 until pointerCount) {
            touchBuffer.add(
                TouchSampleRecord(
                    action = action,
                    eventTimeMs = eventTimeMs,
                    elapsedRealtimeNanos = nowNano,
                    pointerIndex = p,
                    pointerId = event.getPointerId(p),
                    xPercent = event.getX(p) / safeW,
                    yPercent = event.getY(p) / safeH,
                    pressure = event.getPressure(p),
                    size = event.getSize(p),
                    touchMajor = event.getTouchMajor(p),
                    touchMinor = event.getTouchMinor(p),
                    isHistorical = false,
                ),
                nowNano,
            )
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val valuesCopy = event.values.copyOf()
        val sensorType = event.sensor.type
        val sensorTs = event.timestamp
        synchronized(lock) {
            if (!active) return
            val buf = sensorBuffers.getOrPut(sensorType) {
                RollingRingBuffer(
                    maxCapacity = MAX_SENSOR_RECORDS_PER_TYPE,
                    maxWindowNanos = MAX_WINDOW_NANOS,
                    timestampOf = { it.sensorTimestampNanos },
                )
            }
            buf.add(
                SensorSampleRecord(
                    sensorType = sensorType,
                    sensorTimestampNanos = sensorTs,
                    values = valuesCopy,
                ),
                sensorTs,
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        val nowNano = SystemClock.elapsedRealtimeNanos()
        synchronized(lock) {
            if (!active) return
            accuracyBuffer.add(
                SensorAccuracyRecord(
                    sensorType = sensor?.type,
                    accuracy = accuracy,
                    callbackTimestampNanos = nowNano,
                ),
                nowNano,
            )
        }
    }

    companion object {
        const val MAX_WINDOW_NANOS: Long = 60_000_000_000L
        const val MAX_TOUCH_RECORDS: Int = 4_096
        const val MAX_SENSOR_RECORDS_PER_TYPE: Int = 4_096
        const val MAX_ACCURACY_RECORDS: Int = 512
    }
}

/**
 * Derives a single-session 64-byte SHA-512 seed from OS SecureRandom mixed with
 * the canonical encoding of the user's question text and raw hold capture bundle.
 */
object DrawSeedBuilder {
    private val SESSION_DOMAIN_TAG = "Arcana/DrawSession/v1".toByteArray(Charsets.UTF_8)
    private val QUESTION_DOMAIN_TAG = "Arcana/QuestionText/v1".toByteArray(Charsets.UTF_8)

    fun buildSession(input: DrawSeedInput): DrawSession {
        val secureBytes = ByteArray(64)
        SecureRandom().nextBytes(secureBytes)
        return buildSessionWithEntropy(input, secureBytes)
    }

    internal fun buildSessionWithEntropy(input: DrawSeedInput, secureBytes: ByteArray): DrawSession {
        val baos = ByteArrayOutputStream(4096)
        val out = DataOutputStream(baos)

        writeLengthPrefixed(out, SESSION_DOMAIN_TAG)

        out.writeByte(0x01)
        writeLengthPrefixed(out, secureBytes)

        // User question text (UTF-8, unmodified, with domain tag + length prefix)
        out.writeByte(0x02)
        writeLengthPrefixed(out, QUESTION_DOMAIN_TAG)
        out.writeLong(input.question.capturedAtNano)
        writeLengthPrefixed(out, input.question.originalText.toByteArray(Charsets.UTF_8))

        val bundle = input.holdCapture
        out.writeByte(0x03)
        out.writeLong(bundle.downNano)
        out.writeLong(bundle.upNano)
        out.writeLong(bundle.durationNano)
        out.writeBoolean(bundle.windowTruncated)
        out.writeInt(bundle.droppedTouchCount)
        out.writeInt(bundle.droppedAccuracyCount)
        out.writeInt(bundle.droppedSensorCounts.size)
        for ((type, count) in bundle.droppedSensorCounts.entries.sortedBy { it.key }) {
            out.writeInt(type)
            out.writeInt(count)
        }

        out.writeByte(0x04)
        out.writeInt(bundle.touchRecords.size)
        for (t in bundle.touchRecords) {
            out.writeInt(t.action)
            out.writeLong(t.eventTimeMs)
            out.writeLong(t.elapsedRealtimeNanos)
            out.writeInt(t.pointerIndex)
            out.writeInt(t.pointerId)
            out.writeInt(t.xPercent.toRawBits())
            out.writeInt(t.yPercent.toRawBits())
            out.writeInt(t.pressure.toRawBits())
            out.writeInt(t.size.toRawBits())
            out.writeInt(t.touchMajor.toRawBits())
            out.writeInt(t.touchMinor.toRawBits())
            out.writeBoolean(t.isHistorical)
        }

        // Canonicalize sensor ordering off the UI thread; buildSession is called
        // from Dispatchers.Default by ReadingFlowViewModel.
        val sortedSensorRecords = bundle.sensorRecords.sortedBy { it.sensorTimestampNanos }
        out.writeByte(0x05)
        out.writeInt(sortedSensorRecords.size)
        for (s in sortedSensorRecords) {
            out.writeInt(s.sensorType)
            out.writeLong(s.sensorTimestampNanos)
            out.writeInt(s.values.size)
            for (v in s.values) {
                out.writeInt(v.toRawBits())
            }
        }

        out.writeByte(0x06)
        out.writeInt(bundle.accuracyRecords.size)
        for (a in bundle.accuracyRecords) {
            out.writeBoolean(a.sensorType != null)
            out.writeInt(a.sensorType ?: -1)
            out.writeInt(a.accuracy)
            out.writeLong(a.callbackTimestampNanos)
        }

        out.flush()
        val digest = MessageDigest.getInstance("SHA-512")
        val seed = digest.digest(baos.toByteArray())
        return DrawSession(seed)
    }

    private fun writeLengthPrefixed(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}
