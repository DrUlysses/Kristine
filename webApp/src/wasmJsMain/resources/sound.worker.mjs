// Decodes one song, off the page's thread: its fingerprint, its rhythm, or a WAV of a format no browser plays.
// sound.wasm is the Rust library of :fingerprint, decoder.wasm the part of FFmpeg from webApp/decoder

const ASF_START = [0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11];
const OPUS_START = [..."OpusHead"].map((it) => it.charCodeAt(0));
const PART_BYTES = 4 * 1024 * 1024;

async function load(url, file, imports = {}) {
    const reader = new FileReaderSync();
    let memory;
    const {instance} = await WebAssembly.instantiateStreaming(fetch(url), {
        env: {
            read: (position, to, size) => {
                const bytes = new Uint8Array(reader.readAsArrayBuffer(file.slice(position, position + size)));
                new Uint8Array(memory.buffer).set(bytes, to);
                return bytes.length;
            },
            ...Object.fromEntries(Object.entries(imports).map(([name, take]) =>
                [name, (at, count) => take(memory.buffer, at, count)])),
            size: () => file.size,
            emscripten_notify_memory_growth: () => {
            },
        },
        // FFmpeg's C library asks for a clock, a console and the like, which decoding doesn't need
        wasi_snapshot_preview1: new Proxy({}, {get: () => () => 0}),
    });
    memory = instance.exports.memory;
    instance.exports._initialize?.();
    return instance.exports;
}

/** Whether only decoder.wasm can decode it. */
async function needsDecoder(file) {
    const start = new Uint8Array(await file.slice(0, 64).arrayBuffer());
    const has = (bytes, at) => bytes.every((it, i) => start[at + i] === it);
    // The first Ogg page's head is 28 bytes long
    return has(ASF_START, 0) || has(OPUS_START, 28);
}

/** The first `maxSeconds` of the song as WAV, and how long it says it is in all. */
async function decode(file, maxSeconds = Infinity) {
    const decoder = await load(new URL("./decoder.wasm", import.meta.url), file);
    if (!decoder.start(file.size)) throw new Error("Not a song that can be decoded");
    const rate = decoder.rate(), frameBytes = decoder.channels() * 2;
    // A blob lies outside this thread's memory, which long mixes would fill
    let wav = new Blob(), part = new Uint8Array(PART_BYTES), used = 0, size = 0;
    // The size in a WAV's head has 32 bits
    const limit = Math.min(maxSeconds * rate * frameBytes, 0xFFFFF000);
    for (let count; size < limit && (count = decoder.next()) > 0;) {
        if (used + count > part.length) {
            wav = new Blob([wav, part.subarray(0, used)]);
            used = 0;
            if (count > part.length) part = new Uint8Array(count);
        }
        part.set(new Uint8Array(decoder.memory.buffer, decoder.samples(), count), used);
        used += count;
        size += count;
    }
    if (!size) throw new Error("No sound");
    const head = new DataView(new ArrayBuffer(44));
    const text = (at, it) => [...it].forEach((letter, i) => head.setUint8(at + i, letter.charCodeAt(0)));
    text(0, "RIFF");
    head.setUint32(4, 36 + size, true);
    text(8, "WAVEfmt ");
    head.setUint32(16, 16, true);
    head.setUint16(20, 1, true);
    head.setUint16(22, frameBytes / 2, true);
    head.setUint32(24, rate, true);
    head.setUint32(28, rate * frameBytes, true);
    head.setUint16(32, frameBytes, true);
    head.setUint16(34, 16, true);
    text(36, "data");
    head.setUint32(40, size, true);
    return {
        wav: new Blob([head, wav, part.subarray(0, used)], {type: "audio/wav"}),
        seconds: decoder.seconds() || size / rate / frameBytes,
    };
}

/** What the Rust library's `name` gives for the song: its lists of numbers and texts; none when it can't decode it. */
async function listen(name, file) {
    const results = [];
    const library = await load(new URL("./sound.wasm", import.meta.url), file, {
        give: (memory, at, count) => results.push(new Int32Array(memory.slice(at, at + count * 4))),
        give_text: (memory, at, size) => results.push(new TextDecoder().decode(new Uint8Array(memory, at, size))),
    });
    library[name]();
    return results;
}

const ACTIONS = {
    wav: async (file) => (await decode(file)).wav,
    fingerprint: async (file) => {
        if (!await needsDecoder(file)) return listen("web_fingerprint", file);
        // As much as a fingerprint is made of
        const {wav, seconds} = await decode(file, 120);
        const [, ...print] = await listen("web_fingerprint", wav);
        return print.length ? [Int32Array.of(seconds), ...print] : [];
    },
    rhythm: async (file) => listen("web_rhythm", await needsDecoder(file) ? (await decode(file)).wav : file),
};

self.onmessage = async ({data: {action, file}}) => {
    try {
        postMessage({result: await ACTIONS[action](file)});
    } catch (error) {
        postMessage({error: String(error)});
    }
};
