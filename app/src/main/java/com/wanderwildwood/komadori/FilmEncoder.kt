package com.wanderwildwood.komadori

/** What the export flow needs of an encoder, so a movie and a GIF run the same way. */
interface FilmEncoder {
    /** Set from the main thread to stop the worker at the next picture. */
    var cancelled: Boolean

    /** How many source frames the progress counts through. */
    val frameCount: Int

    /** Called after each source frame, from the worker thread. */
    var onProgress: (done: Int, total: Int) -> Unit

    /** Blocks; run it on a worker thread. */
    fun run(): Mp4Encoder.Result
}
