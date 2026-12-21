package com.prism.music.playback

// The phone's PlaybackService.unavailableHere, word for word, for the shared podcast code (RssPodcasts.episodeFailureText):
// that service is Android's and stays on the phone.

private val UNAVAILABLE = listOf("not available", "unavailable", "isn't available", "in your country")

/**
 * Whether [error] (or what caused it) is YouTube saying the song isn't available, in the listener's country mostly
 * (#93). Not age-restricted or Premium-only songs: those need an account, not another recording.
 */
internal fun unavailableHere(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.any { e ->
        if (e is org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException ||
            e is org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException) return@any false
        e is org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException ||
            e.message?.let { m -> UNAVAILABLE.any { m.contains(it, ignoreCase = true) } } == true
    }
