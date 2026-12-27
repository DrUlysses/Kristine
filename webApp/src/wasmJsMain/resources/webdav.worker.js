// Gives the page's audio element songs from a WebDAV server ("webdav-song?url=...&size=..."), part by part as it asks
// for them: it can't send the login itself. Everything else goes past this worker.
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (event) => event.waitUntil(self.clients.claim()));
self.addEventListener("fetch", (event) => {
    const address = new URL(event.request.url);
    if (address.origin === self.location.origin && address.pathname.endsWith("/webdav-song")) {
        event.respondWith(song(event.request, address.searchParams));
    }
});

// The login the page keeps (keepHandle in FolderAccess.kt)
const keptLogin = () => new Promise((resolve, reject) => {
    const opening = indexedDB.open("kristine", 1);
    opening.onupgradeneeded = () => opening.result.createObjectStore("folder");
    opening.onerror = () => reject(opening.error);
    opening.onsuccess = () => {
        const reading = opening.result.transaction("folder").objectStore("folder").get("music");
        reading.onsuccess = () => {
            opening.result.close();
            resolve(reading.result);
        };
        reading.onerror = () => reject(reading.error);
    };
});

async function song(request, parameters) {
    const url = parameters.get("url");
    const size = Number(parameters.get("size"));
    const login = await keptLogin();
    // The password goes nowhere but to its server
    if (!login?.authorization || !url.startsWith(login.url)) return new Response(null, {status: 404});
    const range = request.headers.get("Range");
    const answer = await fetch(url, {
        credentials: "omit",
        cache: "no-store",
        signal: request.signal,
        headers: {Authorization: login.authorization, ...(range && {Range: range})},
    });
    if (answer.status !== 206) return answer;
    // Servers don't show the page which part this is, and without it there is no seeking
    const [, from, to] = /^bytes=(\d+)-(\d*)/.exec(range) ?? [];
    if (from === undefined || !size) return answer;
    const end = Math.min(to ? Number(to) : size - 1, size - 1);
    return new Response(answer.body, {
        status: 206,
        headers: {
            "Accept-Ranges": "bytes",
            "Content-Length": end - from + 1,
            "Content-Range": `bytes ${from}-${end}/${size}`,
            "Content-Type": answer.headers.get("Content-Type") ?? "application/octet-stream",
        },
    });
}
