package com.wanderwildwood.komadori

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/**
 * The system file pickers this app hands work to, through the Storage Access
 * Framework, the same way Import images already does. Nothing here needs a storage
 * permission: the picker grants access to exactly the one document chosen.
 */
object Pickers {

    /** Request codes. */
    const val REQ_IMPORT = 41
    const val REQ_EXPORT_MP4 = 42
    const val REQ_SOUND = 43
    const val REQ_EXPORT_GIF = 44
    const val REQ_EXPORT_DARK = 48
    const val REQ_EXPORT_BRIGHT = 49

    /**
     * Every picker's request code, each answered by exactly one handler. The
     * reference picture once shared 44 with the GIF export, so a picked picture was
     * taken for the place to write a GIF; a test keeps these apart.
     */
    val ALL: List<Int> get() = listOf(
        REQ_IMPORT, REQ_EXPORT_MP4, REQ_SOUND, REQ_EXPORT_GIF, REQ_EXPORT_DARK, REQ_EXPORT_BRIGHT,
        ReferenceStill.REQUEST, ReferenceVideo.REQUEST,
    )

    const val MP4 = "video/mp4"
    const val GIF = "image/gif"

    /** Where the finished film should go, chosen by the animator, named after the film. */
    fun createMp4(title: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = MP4
            putExtra(Intent.EXTRA_TITLE, title)
        }

    /** Where the finished GIF should go, chosen by the animator, named after the film. */
    fun createGif(title: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = GIF
            putExtra(Intent.EXTRA_TITLE, title)
        }

    /** One audio file to become the film's sound track. */
    fun openAudio(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/" + "*"
        }

    /**
     * Hand a saved film to another app. The read grant goes with it, so the receiver
     * can open the document without any permission of its own.
     */
    fun share(uri: Uri, chooserTitle: String, mimeType: String = MP4): Intent =
        Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, chooserTitle).apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }

    /**
     * Hand several of the app's own text files to another app at once. Every file is
     * named in the clip data as well as in the extra, because the read grant covers
     * what the clip data names and nothing else.
     */
    fun shareText(uris: ArrayList<Uri>, chooserTitle: String): Intent =
        Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            if (uris.isNotEmpty()) clipData = ClipData.newRawUri("", uris[0]).apply {
                for (u in uris.drop(1)) addItem(ClipData.Item(u))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, chooserTitle).apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
}
