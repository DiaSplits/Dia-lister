package shop.diasplits.lister

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * Sends small label images straight to Print Master (the Phomemo app) instead of the share sheet,
 * where it doesn't always show up. If Print Master won't take a shared image, the labels are saved
 * to Photos and Print Master is opened so you can pick them there.
 */
object PrintMaster {
    private val NAME = Regex("print\\s*master|phomemo", RegexOption.IGNORE_CASE)

    /** Print Master's package name, if it's installed. */
    fun pkg(ctx: Context): String? {
        val pm = ctx.packageManager
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launch, 0).firstOrNull { ri ->
            NAME.containsMatchIn(ri.loadLabel(pm).toString()) || NAME.containsMatchIn(ri.activityInfo.packageName)
        }?.activityInfo?.packageName
    }

    /** PNG files -> Print Master. Falls back to the share sheet if Print Master isn't installed. Returns a note for the screen. */
    fun send(ctx: Context, files: List<File>, folder: String = "Pictures/DiaLister Labels"): String? {
        if (files.isEmpty()) return null
        files.forEach { Images.saveToGallery(ctx, it.absolutePath, folder, it.name, "image/png") }
        val uris = ArrayList(files.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) })
        val p = pkg(ctx)
        val pm = ctx.packageManager
        fun prep(i: Intent): Intent = i.apply {
            clipData = ClipData.newUri(ctx.contentResolver, "labels", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val tries = buildList {
            for (type in listOf("image/png", "image/*", "image/jpeg")) {
                add(if (uris.size == 1) Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uris[0])
                    else Intent(Intent.ACTION_SEND_MULTIPLE).setType(type).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris))
            }
            add(Intent(Intent.ACTION_VIEW).setDataAndType(uris[0], "image/png"))
            add(Intent(Intent.ACTION_VIEW).setDataAndType(uris[0], "image/*"))
        }
        if (p != null) {
            for (i in tries) {
                i.setPackage(p)
                if (pm.queryIntentActivities(i, 0).isNotEmpty() && runCatching { ctx.startActivity(prep(i)) }.isSuccess) return null
            }
            // Print Master doesn't take shared images: open it; the labels are waiting in Photos.
            pm.getLaunchIntentForPackage(p)?.let { li ->
                ctx.startActivity(li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val msg = "Saved to Photos (${folder.substringAfter("/")}). In Print Master, add a picture and pick it from there."
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                return msg
            }
        }
        val share = prep(tries[0])
        ctx.startActivity(Intent.createChooser(share, "Print with…").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return null
    }
}
