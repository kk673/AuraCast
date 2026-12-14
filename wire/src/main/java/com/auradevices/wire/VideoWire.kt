package com.auradevices.wire

import java.io.DataInputStream
import java.io.DataOutputStream

object VideoWire {
    const val PORT = 42424
    const val MAGIC = 0x41555241
    const val VERSION = 2
    private const val FORMAT = 1
    private const val FRAME = 2
    private const val CONTROL = 3
    private const val EDITOR_FOCUS = 4
    private const val AUDIO_FORMAT = 5
    private const val AUDIO_FRAME = 6
    private const val AUDIO_STATUS = 7
    private const val DIMMING_STATE = 8
    private const val QUALITY_REQUEST = 16
    private const val VIDEO_FEEDBACK = 17
    private const val NAVIGATION = 18
    private const val TEXT_INPUT = 19
    private const val DIMMING_REQUEST = 20
    private const val MAX_TEXT_INPUT = 160
    private const val MAX_AUDIO_CONFIG = 128
    private const val MAX_AUDIO_FRAME = 8192
    private const val MAX_CODEC_DATA = 65536
    private const val MAX_FRAME = 4 * 1024 * 1024

    sealed interface Packet

    data class Viewport(val id: Int, val width: Int, val height: Int)

    data class Format(
        val width: Int,
        val height: Int,
        val viewport: Viewport,
        val sps: ByteArray,
        val pps: ByteArray,
        val encoderFps: Int? = null,
    ) : Packet

    data class Frame(val timestampUs: Long, val keyFrame: Boolean, val data: ByteArray) : Packet

    data class Control(val enabled: Boolean) : Packet

    data class EditorFocus(val viewportId: Int, val revision: Int, val editable: Boolean, val multiline: Boolean,
        val directText: Boolean = false) : Packet
    enum class AudioCodec(internal val id: Int) { AAC_LC(1), PCM_16_LE(2) }
    data class AudioFormat(val generation: Int, val sampleRate: Int, val channels: Int, val config: ByteArray,
        val codec: AudioCodec = AudioCodec.AAC_LC) : Packet
    data class AudioFrame(val generation: Int, val timestampUs: Long, val data: ByteArray) : Packet
    enum class AudioStatus : Packet { OFF, WAITING, DENIED, FAILED }
    data class DimmingState(val settings: Dimming, val permitted: Boolean) : Packet

    enum class TouchAction { TAP, DRAG_START, DRAG_MOVE, DRAG_END, CANCEL }

    sealed interface ClientMessage

    data class Touch(val action: TouchAction, val viewportId: Int, val x: Float, val y: Float) : ClientMessage

    data class Quality(val percent: Int, val fps: Int) : ClientMessage {
        init {
            require(percent == 0 || percent == 50 || percent == 70 || percent == 75 || percent == 100)
            require(fps == 30 || fps == 60)
        }

        fun forSender(supports70Percent: Boolean): Quality =
            if (percent == 70 && !supports70Percent) copy(percent = 75) else this
    }

    data class Dimming(val enabled: Boolean = true, val percent: Int = DEFAULT_PERCENT) : ClientMessage {
        init { require(percent in 0..MAX_PERCENT) }

        companion object {
            const val DEFAULT_PERCENT = 10
            const val MAX_PERCENT = 50
        }
    }

    val defaultQuality = Quality(percent = 70, fps = 30)

    data class VideoFeedback(val viewportId: Int, val overdue: Boolean) : ClientMessage
    enum class Navigation : ClientMessage { BACK, HOME, RECENTS }

    data class TextInput(val viewportId: Int, val revision: Int, val operation: TextOperation) : ClientMessage

    sealed interface TextOperation {
        data class Replace(val before: String, val after: String) : TextOperation {
            init {
                require(before.length <= MAX_TEXT_INPUT && after.length <= MAX_TEXT_INPUT && before != after)
            }
        }

        data class Key(val key: EditorKey, val count: Int = 1) : TextOperation {
            init {
                require(count in 1..MAX_TEXT_INPUT && (key == EditorKey.BACKSPACE || count == 1))
            }
        }
    }

    enum class EditorKey { BACKSPACE, DELETE, ENTER, DONE }

    fun writeFormat(out: DataOutputStream, format: Format, navigation: Boolean = false) {
        requireSize(format.width, format.height)
        require(format.sps.isNotEmpty())
        out.writeByte(FORMAT)
        out.writeInt(format.width)
        out.writeInt(format.height)
        requireSize(format.viewport.width, format.viewport.height)
        out.writeInt(format.viewport.id)
        out.writeInt(format.viewport.width)
        out.writeInt(format.viewport.height)
        out.writeBlob(format.sps, MAX_CODEC_DATA)
        out.writeBlob(format.pps, MAX_CODEC_DATA)
        if (navigation) out.writeByte(checkNotNull(format.encoderFps))
        out.flush()
    }

    fun writeFrame(out: DataOutputStream, frame: Frame) {
        out.writeByte(FRAME)
        out.writeLong(frame.timestampUs)
        out.writeBoolean(frame.keyFrame)
        out.writeBlob(frame.data, MAX_FRAME)
        out.flush()
    }

    fun writeControl(out: DataOutputStream, enabled: Boolean) {
        out.writeByte(CONTROL)
        out.writeBoolean(enabled)
        out.flush()
    }

    fun writeEditorFocus(out: DataOutputStream, focus: EditorFocus, directText: Boolean = false) {
        out.writeByte(EDITOR_FOCUS)
        out.writeInt(focus.viewportId)
        out.writeInt(focus.revision)
        out.writeBoolean(focus.editable)
        out.writeBoolean(focus.multiline)
        if (directText) out.writeBoolean(focus.directText)
        out.flush()
    }

    fun writeAudio(out: DataOutputStream, packet: Packet) {
        when (packet) {
            is AudioFormat -> {
                checkAudioFormat(packet)
                out.writeByte(AUDIO_FORMAT)
                out.writeInt(packet.generation)
                out.writeByte(packet.codec.id)
                out.writeInt(packet.sampleRate)
                out.writeByte(packet.channels)
                out.writeBlob(packet.config, MAX_AUDIO_CONFIG)
            }
            is AudioFrame -> {
                checkAudioFrame(packet)
                out.writeByte(AUDIO_FRAME)
                out.writeInt(packet.generation)
                out.writeLong(packet.timestampUs)
                out.writeBlob(packet.data, MAX_AUDIO_FRAME)
            }
            is AudioStatus -> {
                out.writeByte(AUDIO_STATUS)
                out.writeByte(packet.ordinal)
            }
            else -> error("Expected an audio packet")
        }
        out.flush()
    }

    fun writeTouch(out: DataOutputStream, touch: Touch) {
        out.writeByte(touch.action.ordinal)
        out.writeInt(touch.viewportId)
        out.writeFloat(touch.x)
        out.writeFloat(touch.y)
        out.flush()
    }

    fun writeQuality(out: DataOutputStream, quality: Quality) {
        out.writeByte(QUALITY_REQUEST)
        out.writeByte(quality.percent)
        out.writeByte(quality.fps)
        out.flush()
    }

    fun writeVideoFeedback(out: DataOutputStream, feedback: VideoFeedback) {
        out.writeByte(VIDEO_FEEDBACK)
        out.writeInt(feedback.viewportId)
        out.writeBoolean(feedback.overdue)
        out.flush()
    }

    fun writeNavigation(out: DataOutputStream, action: Navigation) {
        out.writeByte(NAVIGATION)
        out.writeByte(action.ordinal)
        out.flush()
    }

    fun writeDimming(out: DataOutputStream, settings: Dimming) {
        out.writeByte(DIMMING_REQUEST)
        out.writeDimmingFields(settings)
        out.flush()
    }

    fun writeDimmingState(out: DataOutputStream, state: DimmingState) {
        out.writeByte(DIMMING_STATE)
        out.writeDimmingFields(state.settings)
        out.writeBoolean(state.permitted)
        out.flush()
    }

    private fun DataOutputStream.writeDimmingFields(settings: Dimming) {
        writeBoolean(settings.enabled)
        writeByte(settings.percent)
    }

    private fun DataInputStream.readDimmingFields() = Dimming(readBoolean(), readUnsignedByte())

    fun writeTextInput(out: DataOutputStream, input: TextInput) {
        out.writeByte(TEXT_INPUT)
        out.writeInt(input.viewportId)
        out.writeInt(input.revision)
        when (val operation = input.operation) {
            is TextOperation.Replace -> {
                out.writeByte(0)
                out.writeUTF(operation.before)
                out.writeUTF(operation.after)
            }
            is TextOperation.Key -> {
                out.writeByte(operation.key.ordinal + 1)
                out.writeByte(operation.count)
            }
        }
        out.flush()
    }

    fun readClientMessage(input: DataInputStream, quality: Boolean, navigation: Boolean = false,
        directText: Boolean = false, screenDimming: Boolean = false): ClientMessage {
        val type = input.readUnsignedByte()
        if (quality) {
            when (type) {
                QUALITY_REQUEST -> return Quality(input.readUnsignedByte(), input.readUnsignedByte())
                VIDEO_FEEDBACK -> return VideoFeedback(input.readInt(), input.readBoolean())
                NAVIGATION -> if (navigation) return Navigation.entries[input.readUnsignedByte()]
                DIMMING_REQUEST -> if (screenDimming) return input.readDimmingFields()
                TEXT_INPUT -> if (directText) {
                    val viewport = input.readInt()
                    val revision = input.readInt()
                    val type = input.readUnsignedByte()
                    val operation = if (type == 0) {
                        TextOperation.Replace(input.readUTF(), input.readUTF())
                    } else {
                        TextOperation.Key(EditorKey.entries[type - 1], input.readUnsignedByte())
                    }
                    return TextInput(viewport, revision, operation)
                }
            }
        }
        val action = TouchAction.entries.getOrNull(type)
            ?: throw IllegalArgumentException("잘못된 조작 메시지입니다.")
        val viewportId = input.readInt()
        val x = input.readFloat()
        val y = input.readFloat()
        require(x in 0f..1f && y in 0f..1f) { "조작 위치가 화면 범위를 벗어났습니다." }
        return Touch(action, viewportId, x, y)
    }

    fun readTouch(input: DataInputStream): Touch = readClientMessage(input, quality = false) as Touch

    fun read(input: DataInputStream, audio: Boolean = false, navigation: Boolean = false,
        pcmAudio: Boolean = false, directText: Boolean = false, screenDimming: Boolean = false): Packet =
        when (input.readUnsignedByte()) {
        FORMAT -> {
            val width = input.readInt()
            val height = input.readInt()
            requireSize(width, height)
            val viewport = Viewport(input.readInt(), input.readInt(), input.readInt())
            requireSize(viewport.width, viewport.height)
            val sps = input.readBlob(MAX_CODEC_DATA)
            require(sps.isNotEmpty())
            val pps = input.readBlob(MAX_CODEC_DATA)
            val fps = if (navigation) input.readUnsignedByte().also { require(it == 30 || it == 60) } else null
            Format(width, height, viewport, sps, pps, fps)
        }
        FRAME -> Frame(input.readLong(), input.readBoolean(), input.readBlob(MAX_FRAME))
        CONTROL -> Control(input.readBoolean())
        EDITOR_FOCUS -> EditorFocus(input.readInt(), input.readInt(), input.readBoolean(), input.readBoolean(),
            directText && input.readBoolean())
        DIMMING_STATE -> {
            require(screenDimming)
            DimmingState(input.readDimmingFields(), input.readBoolean())
        }
        AUDIO_FORMAT -> {
            require(audio)
            val generation = input.readInt()
            val codecId = input.readUnsignedByte()
            val codec = AudioCodec.entries.firstOrNull { it.id == codecId } ?: error("Unknown audio codec")
            require(codec != AudioCodec.PCM_16_LE || pcmAudio)
            AudioFormat(generation, input.readInt(), input.readUnsignedByte(), input.readBlob(MAX_AUDIO_CONFIG), codec)
                .also(::checkAudioFormat)
        }
        AUDIO_FRAME -> {
            require(audio)
            AudioFrame(input.readInt(), input.readLong(), input.readBlob(MAX_AUDIO_FRAME)).also(::checkAudioFrame)
        }
        AUDIO_STATUS -> {
            require(audio)
            AudioStatus.entries.getOrNull(input.readUnsignedByte()) ?: error("Unknown audio status")
        }
        else -> throw IllegalArgumentException("잘못된 영상 메시지입니다.")
    }

    private fun checkAudioFormat(format: AudioFormat) {
        require(format.generation > 0 && format.channels in 1..2 && format.sampleRate in 8000..96000)
        when (format.codec) {
            AudioCodec.AAC_LC -> require(format.config.size in 2..MAX_AUDIO_CONFIG)
            AudioCodec.PCM_16_LE -> require(format.config.isEmpty())
        }
    }

    private fun checkAudioFrame(frame: AudioFrame) {
        require(frame.generation > 0 && frame.timestampUs >= 0 && frame.data.size in 1..MAX_AUDIO_FRAME)
    }

    private fun requireSize(width: Int, height: Int) {
        require(width in 16..4096 && height in 16..4096) { "지원하지 않는 영상 크기입니다." }
    }

    private fun DataOutputStream.writeBlob(data: ByteArray, max: Int) {
        require(data.size <= max)
        writeInt(data.size)
        write(data)
    }

    private fun DataInputStream.readBlob(max: Int): ByteArray {
        val size = readInt()
        require(size in 0..max) { "영상 데이터 길이가 올바르지 않습니다." }
        return ByteArray(size).also(::readFully)
    }
}
