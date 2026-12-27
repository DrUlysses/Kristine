//! Chromaprint fingerprints of audio files, computed like `fpcalc` does by default: the first 120 seconds, the
//! TEST2 algorithm, and the compressed form base64-encoded (URL-safe, no padding) as AcoustID expects it.
//! Also the 16 kHz mono samples the audio tagger listens to, the rhythm for the hidden game, and the tags of Opus files.

// The web app reads files and decodes Opus and WMA itself, so much of this is unused there
#![cfg_attr(target_arch = "wasm32", allow(unused))]

#[cfg(target_pointer_width = "64")]
mod beats;
mod opus_tags;
#[cfg(not(target_arch = "wasm32"))]
mod pictures;
mod rhythm;
#[cfg(target_arch = "wasm32")]
mod web;

use base64::prelude::{Engine, BASE64_URL_SAFE_NO_PAD};
use rubato::audioadapter_buffers::direct::InterleavedSlice;
use rubato::{Fft, FixedSync, Resampler};
use rusty_chromaprint::{Configuration, FingerprintCompressor, Fingerprinter};
use symphonia::core::audio::{SampleBuffer, SignalSpec};
use symphonia::core::codecs::{CodecRegistry, Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::conv::ConvertibleSample;
use symphonia::core::errors::Error;
use symphonia::core::formats::{FormatOptions, FormatReader};
use symphonia::core::io::{MediaSource, MediaSourceStream, ReadOnlySource};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::sample::Sample;
#[cfg(not(target_arch = "wasm32"))]
use symphonia_adapter_libopus::OpusDecoder;
use std::fs::File;
use std::io::Read;
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::sync::OnceLock;

/// Like fpcalc's default; stored prints from fpcalc stay comparable
const MAX_SECONDS: u64 = 120;

/// The audio tagger's sample rate
const TAGGER_RATE: u32 = 16000;

/// What a WMA file (ASF) starts with, whatever its name says
const ASF_START: [u8; 8] = [0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11];

/// Symphonia's decoders, and libopus; the web app decodes Opus itself
fn codecs() -> &'static CodecRegistry {
    static CODECS: OnceLock<CodecRegistry> = OnceLock::new();
    CODECS.get_or_init(|| {
        let mut codecs = CodecRegistry::new();
        symphonia::default::register_enabled_codecs(&mut codecs);
        #[cfg(not(target_arch = "wasm32"))]
        codecs.register_all::<OpusDecoder>();
        codecs
    })
}

/// The ffmpeg program decoding a file to its output, as WAV. Stopped when dropped: a song is often not read to its end.
struct Ffmpeg(Child);

impl Ffmpeg {
    fn start(path: &Path) -> std::io::Result<Ffmpeg> {
        let mut command = Command::new("ffmpeg");
        command
            .args(["-v", "quiet", "-nostdin"])
            // Only ever WMA's container: others, like playlists, can make ffmpeg open more files or addresses
            .args(["-f", "asf", "-i"])
            .arg(path)
            // The sound only, not the cover
            .args(["-map", "0:a:0", "-c:a", "pcm_s16le", "-f", "wav", "pipe:1"])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            // CREATE_NO_WINDOW: no console window pops up
            std::os::windows::process::CommandExt::creation_flags(&mut command, 0x0800_0000);
        }
        command.spawn().map(Ffmpeg)
    }
}

impl Drop for Ffmpeg {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

/// The first audio track of a file, decoded packet by packet.
struct Decoding {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    /// The track's length in frames, when the container states it
    known_frames: Option<u64>,
    _ffmpeg: Option<Ffmpeg>,
}

impl Decoding {
    fn open(path: &Path, gapless: bool) -> Result<Decoding, Error> {
        let mut hint = Hint::new();
        let mut ffmpeg = None;
        #[cfg(target_arch = "wasm32")]
        let source: Box<dyn MediaSource> = Box::new(web::SongFile::open());
        #[cfg(not(target_arch = "wasm32"))]
        let source: Box<dyn MediaSource> = if is_asf(path)? {
            hint.with_extension("wav");
            let output = ffmpeg.insert(Ffmpeg::start(path)?).0.stdout.take();
            Box::new(ReadOnlySource::new(output.ok_or(Error::Unsupported("no output"))?))
        } else {
            if let Some(extension) = path.extension().and_then(|it| it.to_str()) {
                hint.with_extension(extension);
            }
            Box::new(File::open(path)?)
        };
        let stream = MediaSourceStream::new(source, Default::default());
        let format = symphonia::default::get_probe()
            .format(&hint, stream, &FormatOptions { enable_gapless: gapless, ..Default::default() }, &MetadataOptions::default())?
            .format;
        let track = format
            .tracks()
            .iter()
            .find(|it| it.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or(Error::Unsupported("no audio track"))?;
        let track_id = track.id;
        // ffmpeg can't know the length when it starts to write
        let known_frames = track.codec_params.n_frames.filter(|_| ffmpeg.is_none());
        let decoder = codecs().make(&track.codec_params, &DecoderOptions::default())?;
        Ok(Decoding { format, decoder, track_id, known_frames, _ffmpeg: ffmpeg })
    }

    /// Decodes the next packet into `buffer` (interleaved) and gives its frame count and format; None at the end of
    /// the file or when it can't be read further. Rate and channels come from the decoded audio: an MP4 track's
    /// header may not name its channels. A damaged packet is skipped, like fpcalc does.
    fn next<S: Sample + ConvertibleSample>(&mut self, buffer: &mut Option<SampleBuffer<S>>) -> Option<(usize, SignalSpec)> {
        loop {
            let packet = self.format.next_packet().ok()?;
            if packet.track_id() != self.track_id {
                continue;
            }
            let decoded = match self.decoder.decode(&packet) {
                Ok(decoded) => decoded,
                Err(Error::DecodeError(_)) => continue,
                Err(_) => return None,
            };
            let spec = *decoded.spec();
            let frames = decoded.frames();
            // Opus packets can get longer within a file
            if buffer.as_ref().is_some_and(|it| it.capacity() < frames * spec.channels.count()) {
                *buffer = None;
            }
            buffer
                .get_or_insert_with(|| SampleBuffer::new(decoded.capacity() as u64, spec))
                .copy_interleaved_ref(decoded);
            return Some((frames, spec));
        }
    }
}

/// Adds the mean of the `channels` of each frame in `samples` to `mono`.
fn mix_down(samples: &[f32], channels: usize, mono: &mut Vec<f32>) {
    mono.extend(samples.chunks_exact(channels).map(|frame| frame.iter().sum::<f32>() / channels as f32));
}

fn is_asf(path: &Path) -> std::io::Result<bool> {
    let mut start = Vec::new();
    File::open(path)?.take(ASF_START.len() as u64).read_to_end(&mut start)?;
    Ok(start == ASF_START)
}

#[derive(uniffi::Record)]
pub struct Fingerprint {
    /// The whole file's length
    pub duration_seconds: u32,
    /// One value per about 0.12 s of sound, for comparing two files
    pub raw: Vec<i32>,
    /// For AcoustID
    pub compressed: String,
}

/// The fingerprint of the audio file at `path`, or None when it can't be read or decoded (WMA without ffmpeg).
#[uniffi::export]
pub fn fingerprint(path: String) -> Option<Fingerprint> {
    compute(Path::new(&path)).ok()
}

fn compute(path: &Path) -> Result<Fingerprint, Error> {
    let mut decoding = Decoding::open(path, false)?;
    let config = Configuration::preset_test2();
    let mut printer = Fingerprinter::new(&config);
    let mut sample_rate: u32 = 0;
    let mut channels: usize = 0;
    let mut frames: u64 = 0;
    let mut buffer: Option<SampleBuffer<i16>> = None;
    while let Some((count, spec)) = decoding.next(&mut buffer) {
        if sample_rate == 0 {
            sample_rate = spec.rate;
            channels = spec.channels.count();
            printer
                .start(sample_rate, channels as u32)
                .map_err(|_| Error::Unsupported("sample rate or channels"))?;
        }
        let limit = MAX_SECONDS * u64::from(sample_rate);
        if frames < limit {
            if let Some(samples) = &buffer {
                let wanted = (count as u64).min(limit - frames) as usize;
                printer.consume(&samples.samples()[..wanted * channels]);
            }
        } else if decoding.known_frames.is_some() {
            // The container knows the length: the rest needn't be decoded
            break;
        }
        frames += count as u64;
    }
    let known_frames = decoding.known_frames;
    if sample_rate == 0 {
        return Err(Error::Unsupported("no audio"));
    }
    printer.finish();
    let raw: Vec<i32> = printer.fingerprint().iter().map(|it| *it as i32).collect();
    let compressed = BASE64_URL_SAFE_NO_PAD.encode(FingerprintCompressor::from(&config).compress(printer.fingerprint()));
    Ok(Fingerprint {
        duration_seconds: (known_frames.unwrap_or(frames) / u64::from(sample_rate)) as u32,
        raw,
        compressed,
    })
}

/// The audio file's first `max_seconds` as 16 kHz mono samples for the audio tagger: 32-bit floats, little-endian,
/// as bytes (a list of floats would box every sample on the Kotlin side). None when it can't be read or decoded
/// (WMA without ffmpeg).
#[uniffi::export]
pub fn samples_16k(path: String, max_seconds: u32) -> Option<Vec<u8>> {
    let samples = mono_16k(Path::new(&path), max_seconds).ok()?;
    Some(samples.iter().flat_map(|it| it.to_le_bytes()).collect())
}

fn mono_16k(path: &Path, max_seconds: u32) -> Result<Vec<f32>, Error> {
    let mut decoding = Decoding::open(path, false)?;
    let mut buffer: Option<SampleBuffer<f32>> = None;
    let mut mono: Vec<f32> = Vec::new();
    let mut rate: u32 = 0;
    while let Some((count, spec)) = decoding.next(&mut buffer) {
        rate = spec.rate;
        let channels = spec.channels.count();
        if let Some(samples) = &buffer {
            mix_down(&samples.samples()[..count * channels], channels, &mut mono);
        }
        if mono.len() as u64 >= u64::from(max_seconds) * u64::from(rate) {
            break;
        }
    }
    if rate == 0 {
        return Err(Error::Unsupported("no audio"));
    }
    mono.truncate(max_seconds as usize * rate as usize);
    if rate == TAGGER_RATE || mono.is_empty() {
        return Ok(mono);
    }
    let mut resampler = Fft::<f32>::new(rate as usize, TAGGER_RATE as usize, 1024, 1, FixedSync::Input)
        .map_err(|_| Error::Unsupported("sample rate"))?;
    let input = InterleavedSlice::new(&mono[..], 1, mono.len()).map_err(|_| Error::Unsupported("buffer size"))?;
    let resampled = resampler
        .process_all(&input, mono.len(), None)
        .map_err(|_| Error::Unsupported("resampling"))?;
    Ok(resampled.take_data())
}

uniffi::setup_scaffolding!();
