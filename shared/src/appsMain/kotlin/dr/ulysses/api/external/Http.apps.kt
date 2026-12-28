package dr.ulysses.api.external

import io.ktor.client.request.*

internal actual suspend fun getText(request: HttpRequestBuilder): String = getTextOverHttp(request)
