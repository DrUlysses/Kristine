package dr.ulysses.api.external

import io.ktor.client.request.*
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

// Deezer doesn't let other sites' pages read its answers, except as a script that calls back (JSONP)
internal actual suspend fun getText(request: HttpRequestBuilder): String {
    if (request.url.host != "api.deezer.com") {
        return getTextOverHttp(request)
    }
    request.url.parameters.append(
        name = "output",
        value = "jsonp"
    )
    val url = request.url.buildString()
    val answer = suspendCancellableCoroutine { continuation ->
        loadJsonp(
            url = url,
            onDone = {
                if (continuation.isActive) {
                    continuation.resume(it)
                }
            }
        )
    }
    return checkNotNull(answer) {
        "$url: no answer"
    }
}

/**
 * Runs [url]'s script, which hands its JSON to a function of this page; [onDone] gets null when it doesn't.
 */
private fun loadJsonp(
    url: String,
    onDone: (String?) -> Unit,
): Unit = js(
    """{
    const name = "jsonp" + crypto.getRandomValues(new Uint32Array(2)).join("");
    const script = document.createElement("script");
    let answer = null;
    globalThis[name] = (json) => { answer = JSON.stringify(json); };
    script.onload = script.onerror = () => {
        delete globalThis[name];
        script.remove();
        onDone(answer);
    };
    script.src = url + "&callback=" + name;
    document.head.appendChild(script);
}"""
)
