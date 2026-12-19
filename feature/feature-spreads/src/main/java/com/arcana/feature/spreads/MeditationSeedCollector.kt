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
)

data class DrawSeedInput(
    val question: DrawQuestionInput,
    val holdCapture: RawHoldCaptureBundle,
)

/**
 * Collects raw touch (including historical points) and available motion/environment
 * sensor events during a single long-press meditation hold. All records live strictly
 * in memory for the current session and are discarded on cancel/finish.
 */
class MeditationSeedCollector(context: Context) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val lock = Any()
    private var active = false
    private var downNano = 0L
    private val touchRecords = mutableListOf<TouchSampleRecord>()
    private val sensorRecords = mutableListOf<SensorSampleRecord>()
    private val accuracyRecords = mutableListOf<SensorAccuracyRecord>()

    private val watchedTypes = intArrayOf(
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_GYROSCOPE,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_MAGNETIC_FIELD,
    )

    fun startHold(event: MotionEvent, widthPx: Float, heightPx: Float) {
        synchronized(lock) {
            if (active) return
            touchRecords.clear()
            sensorRecords.clear()
            accuracyRecords.clear()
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
            val bundle = RawHoldCaptureBundle(
                downNano = downNano,
                upNano = upNano,
                durationNano = (upNano - downNano).coerceAtLeast(0L),
                touchRecords = touchRecords.toList(),
                sensorRecords = sensorRecords.toList(),
                accuracyRecords = accuracyRecords.toList(),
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
        touchRecords.clear()
        sensorRecords.clear()
        accuracyRecords.clear()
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

        // Historical samples first, preserving their own timestamps
        val historySize = event.historySize
        for (h in 0 until historySize) {
            val hTimeMs = event.getHistoricalEventTime(h)
            for (p in 0 until pointerCount) {
                touchRecords.add(
                    TouchSampleRecord(
                        action = action,
                        eventTimeMs = hTimeMs,
                        elapsedRealtimeNanos = nowNano,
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
                )
            }
        }

        // Current samples
        val eventTimeMs = event.eventTime
        for (p in 0 until pointerCount) {
            touchRecords.add(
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
            )
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val valuesCopy = event.values.copyOf()
        synchronized(lock) {
            if (!active) return
            sensorRecords.add(
                SensorSampleRecord(
                    sensorType = event.sensor.type,
                    sensorTimestampNanos = event.timestamp,
                    values = valuesCopy,
                ),
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        val nowNano = SystemClock.elapsedRealtimeNanos()
        synchronized(lock) {
            if (!active) return
            accuracyRecords.add(
                SensorAccuracyRecord(
                    sensorType = sensor?.type,
                    accuracy = accuracy,
                    callbackTimestampNanos = nowNano,
                ),
            )
        }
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

        // Session domain tag
        writeLengthPrefixed(out, SESSION_DOMAIN_TAG)

        // OS SecureRandom entropy bytes
        out.writeByte(0x01)
        writeLengthPrefixed(out, secureBytes)

        // User question text (UTF-8, unmodified, with domain tag + length prefix)
        out.writeByte(0x02)
        writeLengthPrefixed(out, QUESTION_DOMAIN_TAG)
        out.writeLong(input.question.capturedAtNano)
        writeLengthPrefixed(out, input.question.originalText.toByteArray(Charsets.UTF_8))

        // Hold timing
        val bundle = input.holdCapture
        out.writeByte(0x03)
        out.writeLong(bundle.downNano)
        out.writeLong(bundle.upNano)
        out.writeLong(bundle.durationNano)

        // Touch samples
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

        // Sensor samples
        out.writeByte(0x05)
        out.writeInt(bundle.sensorRecords.size)
        for (s in bundle.sensorRecords) {
            out.writeInt(s.sensorType)
            out.writeLong(s.sensorTimestampNanos)
            out.writeInt(s.values.size)
            for (v in s.values) {
                out.writeInt(v.toRawBits())
            }
        }

        // Sensor accuracy events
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
