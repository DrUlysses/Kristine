package dr.ulysses.entities

import org.w3c.files.File
import kotlin.js.Promise

// What browsers offer for a folder on the computer, as plain JavaScript; [MusicFolder] is its only user.
// Chrome and Edge give a handle of the folder: it can be kept for the next visit and written to. Firefox and Safari
// give the files as they are when picked, to read only. A folder on a WebDAV server works like such a handle and has a
// "login" (WebDav.kt).

internal fun canKeepFolder(): Boolean = js("'showDirectoryPicker' in globalThis")

/**
 * The picked folder's handle; null when the user cancels.
 */
internal fun pickFolderHandle(): Promise<JsAny?> = js(
    """showDirectoryPicker({ id: "music", startIn: "music" }).catch((error) => {
    if (error.name === "AbortError") return null;
    throw error;
})"""
)

/**
 * The picked folder's files by path, "/Music/Artist/Song.mp3"; null when the user cancels.
 */
internal fun pickFolderFiles(): Promise<JsAny?> = js(
    """new Promise((resolve) => {
    const input = document.createElement("input");
    input.type = "file";
    input.webkitdirectory = true;
    input.style.display = "none";
    // Out of the page, some browsers forget an input with an open dialog
    document.body.append(input);
    const done = (files) => {
        input.remove();
        resolve(files);
    };
    input.oncancel = () => done(null);
    input.onchange = () => done(new Map([...input.files].map((file) => ["/" + file.webkitRelativePath, file])));
    input.click();
})"""
)

internal fun nameOf(handle: JsAny): String = js("handle.name")

/**
 * The files of the folder [handle] and below by path, "/Music/Artist/Song.mp3"; a folder inside that can't be read is
 * left out.
 */
internal fun filesIn(handle: JsAny): Promise<JsAny> = js(
    """(async () => {
    if (handle.login) return handle.files();
    const files = new Map();
    const walk = async (folder, path) => {
        for await (const entry of folder.values()) {
            const entryPath = path + "/" + entry.name;
            if (entry.kind === "file") {
                files.set(entryPath, entry);
            } else {
                await walk(entry, entryPath).catch((error) => console.warn("Skipped " + entryPath, error));
            }
        }
    };
    await walk(handle, "/" + handle.name);
    return files;
})()"""
)

/**
 * Stands in for the file at [path] on a server to read its tags: only the parts needed are loaded. Null for a file on
 * the computer.
 */
internal fun peekAt(
    files: JsAny,
    path: String,
): File? = js("files.get(path)?.peek?.()")

internal fun pathsOf(files: JsAny): JsArray<JsString> = js("[...files.keys()]")

internal fun hasPath(
    files: JsAny,
    path: String,
): Boolean = js("files.has(path)")

/**
 * The file at [path], as it is now where the browser gave a handle.
 */
internal fun fileAt(
    files: JsAny,
    path: String,
): Promise<File> = js(
    """(async () => {
    const entry = files.get(path);
    if (!entry) throw new DOMException("No file " + path, "NotFoundError");
    if (entry.url) return entry.getFile();
    const file = entry.getFile ? await entry.getFile() : entry;
    // A file gone since it was picked still looks fine until it's read
    await file.slice(0, 1).arrayBuffer();
    return file;
})()"""
)

/**
 * Whether the folder [handle] is still there.
 */
internal fun isThere(handle: JsAny): Promise<JsBoolean> =
    js("handle.values().next().then(() => true, () => false)")

/**
 * "granted", "denied", or "prompt" when [requestAccess] has to ask.
 */
internal fun accessTo(
    handle: JsAny,
    mode: String,
): Promise<JsString> = js("handle.queryPermission({ mode })")

/**
 * Asks the user; browsers allow it only right after a click.
 */
internal fun requestAccess(
    handle: JsAny,
    mode: String,
): Promise<JsString> = js("handle.requestPermission({ mode })")

/**
 * Writes [content], a buffer or a stream, to [path], creating its folders. The file changes only once all is written.
 */
internal fun writeAt(
    root: JsAny,
    files: JsAny,
    path: String,
    content: JsAny,
): Promise<JsAny?> = js(
    """(async () => {
    const names = path.split("/").slice(2);
    const name = names.pop();
    let folder = root;
    for (const each of names) {
        folder = await folder.getDirectoryHandle(each, { create: true });
    }
    const isNew = !files.has(path);
    const file = await folder.getFileHandle(name, { create: true });
    // Came to the server since the folder was read
    if (root.login && isNew && file.size !== undefined) throw new Error(path + " is taken");
    try {
        const writable = await file.createWritable();
        if (content instanceof ReadableStream) {
            await content.pipeTo(writable);
        } else {
            await writable.write(content);
            await writable.close();
        }
    } catch (error) {
        // A server keeps nothing of a file that didn't arrive whole
        if (isNew && !root.login) await folder.removeEntry(name).catch(() => {});
        throw error;
    }
    files.set(path, file);
})()"""
)

/**
 * A new file at [path], with its folders, for [appendTo], then [finish] or [giveUp]; null when one is there already.
 */
internal fun newFileAt(
    root: JsAny,
    files: JsAny,
    path: String,
): Promise<JsAny?> = js(
    """(async () => {
    const names = path.split("/").slice(2);
    const name = names.pop();
    let folder = root;
    for (const each of names) {
        folder = await folder.getDirectoryHandle(each, { create: true });
    }
    const isThere = await folder.getFileHandle(name).then(() => true, (error) => {
        if (error.name === "NotFoundError") return false;
        throw error;
    });
    if (isThere) return null;
    const file = await folder.getFileHandle(name, { create: true });
    // A server keeps nothing of a file that didn't arrive whole, and may have got another one meanwhile
    const remove = async () => {
        if (!root.login) await folder.removeEntry(name).catch(() => {});
    };
    try {
        const writable = await file.createWritable();
        return { writable, remove, done: () => files.set(path, file) };
    } catch (error) {
        await remove();
        throw error;
    }
})()"""
)

internal fun appendTo(
    file: JsAny,
    bytes: JsAny,
): Promise<JsAny?> = js("file.writable.write(bytes)")

internal fun finish(file: JsAny): Promise<JsAny?> = js("file.writable.close().then(() => { file.done(); })")

internal fun giveUp(file: JsAny): Promise<JsAny?> = js("file.writable.abort().catch(() => {}).then(file.remove)")

/**
 * Whether a file or folder is at [path] on the disk, also under another spelling where names ignore case.
 */
internal fun isTaken(
    root: JsAny,
    path: String,
): Promise<JsBoolean> = js(
    """(async () => {
    const names = path.split("/").slice(2);
    const name = names.pop();
    let folder = root;
    try {
        for (const each of names) {
            folder = await folder.getDirectoryHandle(each);
        }
        await folder.getFileHandle(name);
        return true;
    } catch (error) {
        if (error.name === "NotFoundError") return false;
        throw error;
    }
})()"""
)

internal fun deleteAt(
    root: JsAny,
    files: JsAny,
    path: String,
): Promise<JsAny?> = js(
    """(async () => {
    const names = path.split("/").slice(2);
    const name = names.pop();
    let folder = root;
    for (const each of names) {
        folder = await folder.getDirectoryHandle(each);
    }
    await folder.removeEntry(name);
    files.delete(path);
})()"""
)

/**
 * How many folders in [root] hold no file, also through empty folders inside; deleted when [remove].
 */
internal fun countEmptyFolders(
    root: JsAny,
    remove: Boolean,
): Promise<JsNumber> = js(
    """(async () => {
    let count = 0;
    const isEmptied = async (folder) => {
        let empty = true;
        const entries = [];
        for await (const entry of folder.values()) entries.push(entry);
        for (const entry of entries) {
            if (entry.kind === "file" || !(await isEmptied(entry))) {
                empty = false;
                continue;
            }
            if (remove) {
                try {
                    await folder.removeEntry(entry.name);
                } catch (error) {
                    empty = false;
                    continue;
                }
            }
            count++;
        }
        return empty;
    };
    await isEmptied(root);
    return count;
})()"""
)

/**
 * Keeps [handle], or the login of one on a server, for the next visit, null for none; settings hold only text, so it has a small database of its own.
 */
internal fun keepHandle(handle: JsAny?): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
    const opening = indexedDB.open("kristine", 1);
    opening.onupgradeneeded = () => opening.result.createObjectStore("folder");
    opening.onerror = () => reject(opening.error);
    opening.onsuccess = () => {
        const change = opening.result.transaction("folder", "readwrite");
        change.objectStore("folder").put(handle?.login ?? handle, "music");
        change.oncomplete = () => {
            opening.result.close();
            resolve(null);
        };
        change.onerror = () => reject(change.error);
    };
})"""
)

internal fun keptHandle(): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
    const opening = indexedDB.open("kristine", 1);
    opening.onupgradeneeded = () => opening.result.createObjectStore("folder");
    opening.onerror = () => reject(opening.error);
    opening.onsuccess = () => {
        const reading = opening.result.transaction("folder").objectStore("folder").get("music");
        reading.onsuccess = () => {
            opening.result.close();
            resolve(reading.result ?? null);
        };
        reading.onerror = () => reject(reading.error);
    };
})"""
)

/**
 * Whether any of the first [files] can still be read: picked files stay listed after their folder is gone.
 */
internal fun isAnyReadable(files: JsAny): Promise<JsBoolean> = js(
    """Promise.any([...files.values()].slice(0, 5).map((file) => file.slice(0, 1).arrayBuffer()))
    .then(() => true, () => false)"""
)

internal fun streamOf(file: File): JsAny = js("file.stream()")

internal fun sizeOf(file: File): Double = js("file.size")
