//! Chromaprint fingerprints of audio files, computed like `fpcalc` does by default: the first 120 seconds, the
//! TEST2 algorithm, and the compressed form base64-encoded (URL-safe, no padding) as AcoustID expects it.
//! Also the 16 kHz mono samples the audio tagger listens to.

use base64::prelude::{Engine, BASE64_URL_SAFE_NO_PAD};
use rubato::audioadapter_buffers::direct::InterleavedSlice;
use rubato::{Fft, FixedSync, Resampler};
use rusty_chromaprint::{Configuration, FingerprintCompressor, Fingerprinter};
use symphonia::core::audio::{SampleBuffer, SignalSpec};
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::conv::ConvertibleSample;
use symphonia::core::errors::Error;
use symphonia::core::formats::{FormatOptions, FormatReader};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::sample::Sample;
use std::path::Path;

/// Like fpcalc's default; stored prints from fpcalc stay comparable
const MAX_SECONDS: u64 = 120;

/// The audio tagger's sample rate
const TAGGER_RATE: u32 = 16000;

/// The first audio track of a file, decoded packet by packet.
struct Decoding {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    /// The track's length in frames, when the container states it
    known_frames: Option<u64>,
}

impl Decoding {
    fn open(path: &Path) -> Result<Decoding, Error> {
        let file = std::fs::File::open(path)?;
        let stream = MediaSourceStream::new(Box::new(file), Default::default());
        let mut hint = Hint::new();
        if let Some(extension) = path.extension().and_then(|it| it.to_str()) {
            hint.with_extension(extension);
        }
        let format = symphonia::default::get_probe()
            .format(&hint, stream, &FormatOptions::default(), &MetadataOptions::default())?
            .format;
        let track = format
            .tracks()
            .iter()
            .find(|it| it.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or(Error::Unsupported("no audio track"))?;
        let track_id = track.id;
        let known_frames = track.codec_params.n_frames;
        let decoder = symphonia::default::get_codecs().make(&track.codec_params, &DecoderOptions::default())?;
        Ok(Decoding { format, decoder, track_id, known_frames })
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
            buffer
                .get_or_insert_with(|| SampleBuffer::new(decoded.capacity() as u64, spec))
                .copy_interleaved_ref(decoded);
            return Some((frames, spec));
        }
    }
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

/// The fingerprint of the audio file at `path`, or None when it can't be read or decoded (WMA, Opus).
#[uniffi::export]
pub fn fingerprint(path: String) -> Option<Fingerprint> {
    compute(Path::new(&path)).ok()
}

fn compute(path: &Path) -> Result<Fingerprint, Error> {
    let mut decoding = Decoding::open(path)?;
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
/// (WMA, Opus).
#[uniffi::export]
pub fn samples_16k(path: String, max_seconds: u32) -> Option<Vec<u8>> {
    let samples = mono_16k(Path::new(&path), max_seconds).ok()?;
    Some(samples.iter().flat_map(|it| it.to_le_bytes()).collect())
}

fn mono_16k(path: &Path, max_seconds: u32) -> Result<Vec<f32>, Error> {
    let mut decoding = Decoding::open(path)?;
    let mut buffer: Option<SampleBuffer<f32>> = None;
    let mut mono: Vec<f32> = Vec::new();
    let mut rate: u32 = 0;
    while let Some((count, spec)) = decoding.next(&mut buffer) {
        rate = spec.rate;
        let channels = spec.channels.count();
        if let Some(samples) = &buffer {
            mono.extend(
                samples.samples()[..count * channels]
                    .chunks_exact(channels)
                    .map(|frame| frame.iter().sum::<f32>() / channels as f32),
            );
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
