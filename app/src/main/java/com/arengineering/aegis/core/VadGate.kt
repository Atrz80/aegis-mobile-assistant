package com.arengineering.aegis.core

/**
 * Energy/ZCR voice-activity gate in front of the recogniser.
 *
 * Owner complaint (2026-12-26): the mic stayed on continuously and
 * any noise kept it going. Root cause: the Vosk SpeechService ran
 * open-ended and blank finals were ignored, so a burst never ended.
 *
 * Fix, reusing existing components only (sherpa-onnx KWS/VAD is
 * still blocked, see [SherpaKws.BLOCKER]): the existing
 * AudioRecord pipeline probes in short duty-cycled windows, this
 * pure gate decides speech vs non-speech, and Vosk is started only
 * after consecutive speech-like frames. Ambient noise therefore
 * never starts the recogniser, never stores anything and never
 * shows the avatar; the mic is closed between probes, so the
 * system mic indicator appears only in short probe/speech bursts.
 * Honest limit: wake-word listening cannot be zero-mic; duty
 * cycling trades a possible missed wake during sleep for not
 * holding the mic open.
 */
data class FrameStats(val rms: Float, val zeroCrossingRate: Float) {
    companion object {
        fun of(samples: FloatArray): FrameStats {
            if (samples.isEmpty()) return FrameStats(0f, 0f)
            var crossings = 0
            for (i in 1 until samples.size) {
                if ((samples[i - 1] < 0f) != (samples[i] < 0f)) crossings++
            }
            return FrameStats(
                AudioConfig.rmsLevel(samples),
                crossings.toFloat() / samples.size,
            )
        }
    }
}

class EnergyVad {
    private var noiseFloor = INITIAL_FLOOR
    private var consecutiveSpeech = 0
    private var consecutiveSilence = 0

    /** Speech-like: loud enough vs adaptive floor, voice-like ZCR. */
    fun isSpeech(frame: FrameStats): Boolean {
        val threshold = maxOf(MIN_RMS, noiseFloor * FLOOR_MULTIPLIER)
        val speech = frame.rms > threshold &&
            frame.zeroCrossingRate in MIN_ZCR..MAX_ZCR
        if (!speech) {
            // Adapt only on non-speech so steady ambient noise
            // (fan, TV hum, street) raises the floor and stops
            // retriggering instead of keeping the mic busy.
            noiseFloor = (noiseFloor * 0.9f + frame.rms * 0.1f)
                .coerceIn(0.001f, 0.2f)
        }
        return speech
    }

    /** True once [REQUIRED_SPEECH_FRAMES] speech frames in a row. */
    fun feed(frame: FrameStats): Boolean {
        if (isSpeech(frame)) {
            consecutiveSpeech++
            consecutiveSilence = 0
        } else {
            consecutiveSpeech = 0
            consecutiveSilence++
        }
        return consecutiveSpeech >= REQUIRED_SPEECH_FRAMES
    }

    /** Endpoint: enough trailing silence after speech started. */
    fun silenceEnded(): Boolean = consecutiveSilence >= SILENCE_FRAMES

    fun reset() {
        consecutiveSpeech = 0
        consecutiveSilence = 0
    }

    companion object {
        const val INITIAL_FLOOR = 0.008f
        const val MIN_RMS = 0.025f
        const val FLOOR_MULTIPLIER = 3f
        const val MIN_ZCR = 0.01f
        const val MAX_ZCR = 0.35f
        const val REQUIRED_SPEECH_FRAMES = 3 // 300 ms at 100 ms frames
        const val SILENCE_FRAMES = 8 // 800 ms hangover
    }
}

enum class VadAction { NONE, START_RECOGNIZER, SLEEP_MIC, START_PROBE, STOP_RECOGNIZER, GIVE_UP }

/**
 * Duty-cycle controller: probe -> (speech? recogniser : sleep) ->
 * probe ... -> give up. Pure and clock-injected for tests; the
 * Android layer only opens/closes AudioRecord and Vosk per action.
 */
class DutyCycleVad(
    private val vad: EnergyVad = EnergyVad(),
) {
    enum class State { PROBING, SLEEPING, RECOGNIZING, DONE }

    var state: State = State.PROBING
        private set
    var recognizerStarts: Int = 0
        private set
    private var probeFrames = 0
    private var probes = 0
    private var sleepUntilMs = 0L
    private var recognizingSinceMs = 0L

    fun feed(frame: FrameStats, nowMs: Long): VadAction = when (state) {
        State.PROBING -> {
            probeFrames++
            when {
                vad.feed(frame) -> {
                    state = State.RECOGNIZING
                    recognizingSinceMs = nowMs
                    recognizerStarts++
                    VadAction.START_RECOGNIZER
                }
                probeFrames >= PROBE_FRAMES -> {
                    probes++
                    probeFrames = 0
                    vad.reset()
                    if (probes >= MAX_PROBES) {
                        state = State.DONE
                        VadAction.GIVE_UP
                    } else {
                        state = State.SLEEPING
                        sleepUntilMs = nowMs + SLEEP_MS
                        VadAction.SLEEP_MIC
                    }
                }
                else -> VadAction.NONE
            }
        }
        State.RECOGNIZING -> {
            vad.feed(frame)
            if (vad.silenceEnded() || nowMs - recognizingSinceMs >= MAX_SPEECH_MS) {
                state = State.DONE
                VadAction.STOP_RECOGNIZER
            } else {
                VadAction.NONE
            }
        }
        State.SLEEPING, State.DONE -> VadAction.NONE
    }

    fun tick(nowMs: Long): VadAction {
        if (state == State.SLEEPING && nowMs >= sleepUntilMs) {
            state = State.PROBING
            return VadAction.START_PROBE
        }
        return VadAction.NONE
    }

    companion object {
        const val PROBE_FRAMES = 8 // 800 ms mic-on probe
        const val SLEEP_MS = 700L // mic closed between probes
        const val MAX_PROBES = 14 // ~21 s, then burst ends as a miss
        const val MAX_SPEECH_MS = 8_000L
    }
}
