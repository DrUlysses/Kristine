package dr.ulysses.entities

import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlin.io.encoding.Base64
import kotlin.js.Promise

// A folder on a WebDAV server, e.g. Nextcloud, for [MusicFolder]. Browsers let the page talk to it only if the server
// allows the page's address (CORS); Nextcloud does with its app WebAppPassword.

/**
 * Looks for [folder] at [address], as the user typed them; throws when it can't be opened. "https://cloud.example.com"
 * is enough for a Nextcloud, other servers need the address of their WebDAV.
 */
internal suspend fun connectToWebDav(
    address: String,
    user: String,
    password: String,
    folder: String,
): JsAny {
    // Also takes what the browser shows while Nextcloud is open
    val base = (if ("://" in address) address else "https://$address")
        .substringBefore('?')
        .substringBefore('#')
        .replace(Regex("/(index\\.php|apps|login)(/.*)?$"), "")
        .trimEnd('/')
    val names = folder.split('/').filter {
        it.isNotBlank()
    }
    val inside = names.joinToString("") {
        "/${encodeUri(it)}"
    } + "/"
    // An address that is the WebDAV already needs no guessing
    val roots = listOf("$base/remote.php/webdav", base).filter {
        it == base || "/remote.php" !in base
    }
    var failure: Throwable? = null
    for (root in roots) {
        val found = webDavFolder(
            webDavLogin(
                url = root + inside,
                name = names.lastOrNull() ?: base.substringAfter("://").substringBefore('/'),
                authorization = "Basic ${Base64.encode("$user:$password".encodeToByteArray())}",
                address = address,
                user = user,
                folder = folder
            )
        )
        val error = runCatching {
            openWebDav(found).await()
        }.exceptionOrNull() ?: return found
        // An answer says more than none, which any address without WebDAV gives
        if (failure == null || "HTTP" !in failure.toString()) {
            failure = error
        }
        // Another try with a wrong password would count against the user
        if ("HTTP 401" in error.toString()) {
            break
        }
    }
    throw checkNotNull(failure)
}

/**
 * Why a WebDAV folder can't be used, for the user.
 */
internal fun webDavProblem(
    error: Throwable,
    address: String,
): String {
    val host = address.substringAfter("://").substringBefore('/')
    val message = error.toString()
    return when {
        "HTTP 401" in message -> "$host refused the user name or app password."
        "HTTP 403" in message -> "$host doesn't let you use this folder."
        "HTTP 404" in message -> "$host has no such folder."
        "HTTP 429" in message -> "$host got too many wrong passwords. Try again in a few minutes."
        "HTTP" in message -> "$host answered with an error. Try again later."
        else -> "$host can't be reached, or it doesn't allow ${window.location.origin}."
    }
}

private fun encodeUri(name: String): String = js("encodeURIComponent(name)")

/**
 * What the browser keeps for the next visit; webdav.worker.js reads it too.
 */
private fun webDavLogin(
    url: String,
    name: String,
    authorization: String,
    address: String,
    user: String,
    folder: String,
): JsAny = js("({ url, name, authorization, address, user, folder })")

/**
 * The login of the WebDAV folder [handle]; null for a folder on the computer.
 */
internal fun webDavLoginOf(handle: JsAny): WebDavLogin? = js("handle.login")

external interface WebDavLogin : JsAny {
    val url: String
    val address: String
    val user: String
    val folder: String
}

/**
 * Whether [kept] is a login and not the handle of a folder on the computer.
 */
internal fun isWebDavLogin(kept: JsAny): Boolean = js("'authorization' in kept")

/**
 * Throws when [folder] isn't there or not a folder.
 */
private fun openWebDav(folder: JsAny): Promise<JsAny?> = js("folder.open()")

/**
 * The folder of [login] with what [MusicFolder] uses of the browser's own folder handles, and "files" and "move",
 * which one request each does here. Unlike there, a listing fails as a whole if a folder can't be read: songs would
 * look deleted.
 */
internal fun webDavFolder(login: JsAny): JsAny = js(
    """{
    const request = async (method, url, headers, body) => {
        const response = await fetch(url, {
            method,
            body,
            credentials: "omit",
            cache: "no-store",
            headers: { Authorization: login.authorization, ...headers },
            signal: method === "PROPFIND" ? AbortSignal.timeout(60000) : undefined,
        });
        if (response.ok) return response;
        throw new DOMException(
            "HTTP " + response.status + " for " + method,
            response.status === 404 ? "NotFoundError" : "NetworkError",
        );
    };
    // The entries at url and below with the names that lead to them, none for url itself
    const list = async (url, depth) => {
        const response = await request("PROPFIND", url, { Depth: depth, "Content-Type": "application/xml" },
            '<propfind xmlns="DAV:"><prop><resourcetype/><getcontentlength/></prop></propfind>');
        const answer = new DOMParser().parseFromString(await response.text(), "application/xml");
        const all = (node, name) => [...node.getElementsByTagNameNS("DAV:", name)];
        const entries = all(answer, "response").map((node) => ({
            names: new URL(all(node, "href")[0].textContent.trim(), url).pathname.split("/").filter(Boolean)
                .map(decodeURIComponent),
            isFolder: all(node, "collection").length > 0,
            size: Number(all(node, "getcontentlength")[0]?.textContent) || 0,
        }));
        if (response.status !== 207 || !entries.length) throw new DOMException("HTTP without WebDAV", "NetworkError");
        // A proxy may show the server under another path than the server knows
        const own = Math.min(...entries.map((entry) => entry.names.length));
        return entries.map((entry) => ({ ...entry, names: entry.names.slice(own) }));
    };
    const fileOf = (url, name, size) => {
        const handle = {
            kind: "file",
            name,
            url,
            size,
            getFile: async () => new File([await (await request("GET", url)).blob()], name),
            // Stands in for the file where only its start and end are needed; "whole" allows to load all of it
            peek: () => {
                const file = new File([], name);
                const read = async (start, end) => {
                    const part = await request("GET", url, { Range: "bytes=" + start + "-" + (end - 1) });
                    const content = await part.arrayBuffer();
                    return part.status === 206 ? content : content.slice(start, end);
                };
                return Object.defineProperties(file, {
                    isPeek: { value: true },
                    whole: { value: false, writable: true },
                    size: { value: handle.size },
                    slice: { value: (start = 0, end = handle.size) => ({ arrayBuffer: () => read(start, end) }) },
                    arrayBuffer: { value: async () => {
                        if (!file.whole) {
                            file.isShort = true;
                            throw new Error("More of the file is needed");
                        }
                        return (await request("GET", url)).arrayBuffer();
                    } },
                });
            },
            createWritable: async () => {
                const parts = [];
                const write = async (part) => { parts.push(part); };
                return Object.assign(new WritableStream({
                    write,
                    close: async () => {
                        const content = new Blob(parts);
                        await request("PUT", url, {}, content);
                        handle.size = content.size;
                    },
                }), { write });
            },
        };
        return handle;
    };
    const folderOf = (url, name) => {
        const at = (name) => url + encodeURIComponent(name);
        return {
            kind: "directory",
            name,
            url,
            values: async function* () {
                for (const entry of await list(url, "1")) {
                    const [name] = entry.names;
                    if (name) yield entry.isFolder ? folderOf(at(name) + "/", name) : fileOf(at(name), name, entry.size);
                }
            },
            getDirectoryHandle: async (name, options) => {
                // Refused when it's there already; if it couldn't be made, writing into it fails
                if (options?.create) await request("MKCOL", at(name) + "/").catch(() => {});
                return folderOf(at(name) + "/", name);
            },
            getFileHandle: async (name, options) => {
                try {
                    return fileOf(at(name), name, (await list(at(name), "0"))[0].size);
                } catch (error) {
                    if (!options?.create || error.name !== "NotFoundError") throw error;
                    return fileOf(at(name), name);
                }
            },
            // WebDAV deletes a folder with all that's in it
            removeEntry: async (name) => {
                const found = await list(at(name), "1");
                if (found.length > 1) throw new DOMException(name + " isn't empty", "InvalidModificationError");
                await request("DELETE", at(name) + (found[0].isFolder ? "/" : ""));
            },
        };
    };
    const root = folderOf(login.url, login.name);
    return Object.assign(root, {
        login,
        queryPermission: async () => "granted",
        requestPermission: async () => "granted",
        open: async () => {
            if (!(await list(root.url, "0"))[0].isFolder) throw new DOMException("HTTP 404: a file", "NotFoundError");
        },
        // All files by path; servers that don't list everything at once are asked folder by folder
        files: async () => {
            const files = new Map();
            let folders = [];
            const add = (entries, names) => entries.forEach((entry) => {
                if (!entry.names.length) return;
                const path = [...names, ...entry.names];
                if (entry.isFolder) {
                    folders.push(path);
                } else {
                    const url = root.url + path.map(encodeURIComponent).join("/");
                    files.set("/" + [root.name, ...path].join("/"), fileOf(url, path.at(-1), entry.size));
                }
            });
            const everything = await list(root.url, "infinity").catch((error) => {
                if (!/HTTP (403|400|5)/.test(error.message)) throw error;
                return list(root.url, "1");
            });
            add(everything, []);
            if (everything.some((entry) => entry.names.length > 1)) return files;
            while (folders.length) {
                const next = folders.splice(0, 8);
                const found = await Promise.all(
                    next.map((names) => list(root.url + names.map(encodeURIComponent).join("/") + "/", "1")));
                found.forEach((entries, i) => add(entries, next[i]));
            }
            return files;
        },
        move: async (files, from, to) => {
            const names = to.split("/").slice(2);
            let folder = root;
            for (const name of names.slice(0, -1)) folder = await folder.getDirectoryHandle(name, { create: true });
            const { url, size } = files.get(from);
            const moved = fileOf(folder.url + encodeURIComponent(names.at(-1)), names.at(-1), size);
            await request("MOVE", url, { Destination: moved.url, Overwrite: "F" });
            files.delete(from);
            files.set(to, moved);
        },
    });
}"""
)

/**
 * Moves the file on the server, without loading it.
 */
internal fun moveOnWebDav(
    folder: JsAny,
    files: JsAny,
    from: String,
    to: String,
): Promise<JsAny?> = js("folder.move(files, from, to)")

/**
 * Starts webdav.worker.js, which lets the audio element play from the server: it can't sign in by itself.
 */
internal fun startWebDavWorker(): Unit = js(
    """{
    navigator.serviceWorker?.register("webdav.worker.js")
        .catch((error) => console.warn("Songs are loaded whole before they play", error));
}"""
)

/**
 * Where the audio element can play the file at [path] from while it loads; null when it has to be loaded first.
 */
internal fun streamAddress(
    files: JsAny,
    path: String,
): String? = js(
    """{
    const file = files.get(path);
    if (!file?.url || !navigator.serviceWorker?.controller) return null;
    // The time, as browsers keep what they have of an address, also after the file was changed
    return "webdav-song?" + new URLSearchParams({ url: file.url, size: file.size, time: Date.now() });
}"""
)
