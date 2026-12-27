package dr.ulysses.entities

import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array
import org.khronos.webgl.toByteArray
import org.khronos.webgl.toInt8Array
import org.w3c.files.File
import kotlin.js.Promise

// TagLib in the browser (taglib-wasm), loaded the first time a file is read

/**
 * An audio file TagLib has open; it holds memory until [dispose].
 */
internal external interface AudioFile : JsAny {
    fun getFileBuffer(): Uint8Array
    fun save(): Boolean
    fun dispose()
}

/**
 * Throws when [file] is broken or no audio. Unless [whole], which saving needs, only its start and end are read where
 * that is enough.
 */
internal fun openAudio(
    file: File,
    whole: Boolean = false,
): Promise<AudioFile> = openWithTagLib(
    file = file,
    partial = !whole
)

private fun openWithTagLib(
    file: File,
    partial: Boolean,
): Promise<AudioFile> = js(
    """(globalThis.kristineTagLib ??= import("taglib-wasm").then(({ TagLib }) => TagLib.initialize()))
    .then(async (tagLib) => {
        // From a server, first what most files need, more for big covers, and only at last the whole file
        for (const maxHeaderSize of partial && file.isPeek ? [131072, 524288, 2097152] : []) {
            try {
                return await tagLib.open(file, { partial, maxHeaderSize, maxFooterSize: 65536 });
            } catch (error) {
                if (!file.isShort) throw error;
                file.isShort = false;
            }
        }
        file.whole = true;
        return tagLib.open(file, { partial });
    })"""
)

/**
 * The first value of the tag [name], e.g. "title"; null without one.
 */
internal fun tagOf(
    audio: AudioFile,
    name: String,
): String? = js("audio.getProperty(name)?.[0]")

internal fun setTagOf(
    audio: AudioFile,
    name: String,
    value: String,
): Unit = js("audio.setProperty(name, value)")

/**
 * In seconds.
 */
internal fun durationOf(audio: AudioFile): Double = js("audio.audioProperties()?.duration ?? 0")

/**
 * The front cover, else the first picture; null without one.
 */
internal fun coverOf(audio: AudioFile): Uint8Array? = js(
    """{
    const pictures = audio.getPictures();
    return (pictures.find((picture) => picture.type === "FrontCover") ?? pictures[0])?.data;
}"""
)

/**
 * Makes [cover] the file's only picture.
 */
internal fun setCoverOf(
    audio: AudioFile,
    cover: Uint8Array,
): Unit = js(
    """{
    const mimeType = { 0x89: "image/png", 0x52: "image/webp", 0x47: "image/gif" }[cover[0]] ?? "image/jpeg";
    audio.setPictures(cover.length ? [{ mimeType, data: cover, type: "FrontCover" }] : []);
}"""
)

internal fun ByteArray.toJs(): Uint8Array = toInt8Array().let {
    Uint8Array(
        buffer = it.buffer,
        byteOffset = it.byteOffset,
        length = it.length
    )
}

internal fun Uint8Array.toBytes(): ByteArray = Int8Array(
    buffer = buffer,
    byteOffset = byteOffset,
    length = length
).toByteArray()
