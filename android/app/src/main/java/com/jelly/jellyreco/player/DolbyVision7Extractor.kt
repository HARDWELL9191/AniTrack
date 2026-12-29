package com.jelly.jellyreco.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput

/**
 * Dolby Vision profile 7 (UHD discs) is a normal HDR10 film with an extra layer that phones can't use. Media3
 * plays the HDR10 part of profile 8 by itself, but refuses 7: this hands it over as the HDR10 film it also is.
 */
@OptIn(UnstableApi::class)
class DolbyVision7Extractor(private val inner: Extractor) : Extractor by inner {
    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        private val tracks = HashMap<Int, TrackOutput>()
        override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) {
            object : ForwardingTrackOutput(output.track(id, type)) {
                override fun format(format: Format) = super.format(plain(format))
            }
        }
    })

    override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation
    override fun getSniffFailureDetails() = inner.sniffFailureDetails

    companion object {
        fun plain(f: Format): Format =
            if (f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && f.codecs?.let { it.startsWith("dvhe.07") || it.startsWith("dvh1.07") } == true)
                f.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
            else f
    }
}
