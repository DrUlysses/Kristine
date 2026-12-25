package dr.ulysses.entities

import com.sun.jna.NativeLibrary
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import dr.ulysses.Logger

/**
 * glibc keeps about 60 MB of each tagging run, in another place every time, so the memory would grow with each run.
 */
internal actual fun returnFreedMemory() {
    if (!Platform.isLinux()) {
        return
    }
    runCatching {
        NativeLibrary.getInstance("c").getFunction("malloc_trim").invokeInt(arrayOf(NativeLong(0)))
    }.onFailure {
        Logger.e(it) {
            "Returning freed memory failed"
        }
    }
}

/**
 * ONNX Runtime sends usage data to Microsoft on Linux and macOS, and its own setting doesn't stop that. It reads this
 * variable when it loads, so call this before the first model is opened.
 */
fun stopUsageData() {
    if (Platform.isWindows()) {
        return
    }
    runCatching {
        NativeLibrary.getInstance("c").getFunction("setenv").invokeInt(arrayOf<Any>("ORT_DISABLE_TELEMETRY", "1", 1))
    }.onFailure {
        Logger.e(it) {
            "Turning off ONNX Runtime's usage data failed"
        }
    }
}
