package dr.ulysses

import platform.Foundation.NSURL
import platform.UIKit.UIApplication

internal actual fun openUrl(url: String?) {
    url?.let(NSURL::URLWithString)?.let {
        UIApplication.sharedApplication.openURL(
            url = it,
            options = emptyMap<Any?, Any>(),
            completionHandler = null
        )
    }
}
