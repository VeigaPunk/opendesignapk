package opd.phone

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController

/** A page of the web in front of the app, in Safari's own sheet with Safari's own sign-ins. Call on the main thread. */
object Browser {
    private var shown: SFSafariViewController? = null

    /** Nothing but https opens this way. */
    fun open(page: String): Boolean {
        val url = NSURL.URLWithString(page)?.takeIf { it.scheme?.lowercase() == "https" && !it.host.isNullOrEmpty() && it.user == null } ?: return false
        val over = top ?: return false
        shown = SFSafariViewController(uRL = url).also { over.presentViewController(it, animated = true, completion = null) }
        return true
    }

    /** Takes the page away, if it is still there. */
    fun close() {
        shown?.takeIf { it.presentingViewController != null }?.dismissViewControllerAnimated(true, null)
        shown = null
    }
}
