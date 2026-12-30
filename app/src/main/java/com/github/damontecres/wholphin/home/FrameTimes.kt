@file:OptIn(markerClass = [UnstableApi::class])

package com.github.damontecres.wholphin.home

import android.media.MediaCodec
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import timber.log.Timber
import java.util.TreeSet

/**
 * Puts right the times of films whose file lost them.
 *
 * Some files were repackaged without the offsets that say when each frame is shown, so every frame carries the time it
 * is *decoded* instead. The decoder still hands the frames over in the right order, but with their times shuffled, and
 * the player then throws away the ones that seem late: about half of the film.
 *
 * The set of times is right, only who has which is wrong. So once a time runs backwards, each frame that comes out gets
 * the earliest time not used yet. A sound file never runs backwards and is left exactly as it is.
 */
internal class FrameTimes {
    /** Times that went in and have not been given to a frame. */
    private val unused = TreeSet<Long>()

    /** Times whose own frame has not come out, and how many frames had come out when it went in. */
    private val inside = LinkedHashMap<Long, Int>()
    private var count = 0
    private var last = Long.MIN_VALUE

    /** Stays set through seeking: the file doesn't get better. */
    var repairing = false
        private set

    fun goesIn(timeUs: Long) {
        unused.add(timeUs)
        inside[timeUs] = count
    }

    fun comesOut(timeUs: Long): Long {
        count++
        if (!repairing && timeUs < last) repairing = true
        last = timeUs
        inside.remove(timeUs)
        if (!repairing) {
            unused.remove(timeUs)
            return timeUs
        }
        // The decoder drops some frames after a seek. As many times must go too, or the picture would lag behind the sound.
        // The earliest go: a dropped frame's own time has usually been given to another by now
        val oldest = inside.values.iterator()
        while (oldest.hasNext() && count - oldest.next() > LONGEST_STAY) {
            oldest.remove()
            unused.pollFirst()
        }
        return unused.pollFirst() ?: timeUs
    }

    fun flush() {
        unused.clear()
        inside.clear()
        count = 0
        last = Long.MIN_VALUE
    }

    companion object {
        /** More frames than any decoder holds back: 16 is the most H.264 and HEVC allow, and it may work a few ahead. */
        const val LONGEST_STAY = 32
    }
}

class FrameTimesCodecAdapterFactory(
    private val delegate: MediaCodecAdapter.Factory,
) : MediaCodecAdapter.Factory {
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter =
        FrameTimesCodecAdapter(delegate.createAdapter(configuration), configuration.surface, configuration.format.width)
}

private class FrameTimesCodecAdapter(
    delegate: MediaCodecAdapter,
    private var surface: Surface?,
    private val width: Int,
) : ForwardingMediaCodecAdapter(delegate) {
    private val times = FrameTimes()

    init {
        Picture.on(surface, width)
    }

    override fun setOutputSurface(surface: Surface) {
        super.setOutputSurface(surface)
        this.surface = surface
        Picture.on(surface, width)
    }

    override fun release() {
        Picture.off(surface)
        super.release()
    }

    override fun queueInputBuffer(
        index: Int,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        flags: Int,
    ) {
        if (size > 0 && (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) times.goesIn(presentationTimeUs)
        super.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
    }

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        val index = super.dequeueOutputBufferIndex(bufferInfo)
        if (index >= 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) {
            val before = times.repairing
            bufferInfo.presentationTimeUs = times.comesOut(bufferInfo.presentationTimeUs)
            if (times.repairing && !before) Timber.i("This file's frame times are shuffled: putting them in order")
        }
        return index
    }

    override fun flush() {
        times.flush()
        super.flush()
    }
}
