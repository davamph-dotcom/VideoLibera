package javax.sound.sampled

/**
 * Implementazione minima originale di javax.sound.sampled.AudioFormat,
 * assente su Android ma richiesta da jump3r (encoder MP3 LGPL).
 * Solo l'API effettivamente usata da jump3r 1.0.5.
 */
class AudioFormat(
    private val encoding: Encoding,
    private val sampleRate: Float,
    private val sampleSizeInBits: Int,
    private val channels: Int,
    private val frameSize: Int,
    private val frameRate: Float,
    private val bigEndian: Boolean,
    private val props: Map<String, Any> = emptyMap(),
) {
    class Encoding(private val name: String) {
        override fun toString(): String = name
        override fun equals(other: Any?): Boolean =
            other is Encoding && name == other.name
        override fun hashCode(): Int = name.hashCode()
        companion object {
            @JvmField val PCM_SIGNED = Encoding("PCM_SIGNED")
            @JvmField val PCM_UNSIGNED = Encoding("PCM_UNSIGNED")
            @JvmField val PCM_FLOAT = Encoding("PCM_FLOAT")
            @JvmField val ULAW = Encoding("ULAW")
            @JvmField val ALAW = Encoding("ALAW")
        }
    }

    constructor(sampleRate: Float, sampleSizeInBits: Int, channels: Int,
                signed: Boolean, bigEndian: Boolean) : this(
        if (signed) Encoding.PCM_SIGNED else Encoding.PCM_UNSIGNED,
        sampleRate, sampleSizeInBits, channels,
        channels * ((sampleSizeInBits + 7) / 8), sampleRate, bigEndian)

    fun getEncoding(): Encoding = encoding
    fun getSampleRate(): Float = sampleRate
    fun getSampleSizeInBits(): Int = sampleSizeInBits
    fun getChannels(): Int = channels
    fun getFrameSize(): Int = frameSize
    fun getFrameRate(): Float = frameRate
    fun isBigEndian(): Boolean = bigEndian
    fun properties(): Map<String, Any> = props
}
