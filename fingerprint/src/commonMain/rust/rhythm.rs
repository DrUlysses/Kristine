//! What the hidden game needs to know about a song. The beats: how much new sound starts every 10 ms, the tempo that
//! repeats best in it, and the row of beats that fits both (after Ellis, "Beat Tracking by Dynamic Programming",
//! 2007). Then, at those beats: how strong the sounds are, how much is going on, and where the song changes.

use crate::{mix_down, Decoding};
use realfft::RealFftPlanner;
use std::path::Path;
use std::sync::atomic::{AtomicU32, Ordering};
use symphonia::core::audio::SampleBuffer;
use symphonia::core::errors::Error;

const FRAMES_PER_SECOND: usize = 100;

const BANDS: usize = 32;
const LOWEST_HZ: f32 = 40.0;
const HIGHEST_HZ: f32 = 10000.0;

const SLOWEST_BPM: f32 = 60.0;
const FASTEST_BPM: f32 = 200.0;

/// How much an uneven beat costs, compared to one that misses a sound
const TIGHTNESS: f32 = 100.0;

const QUARTERS: usize = 4;

/// How many beats before and after are compared to find where the song changes
const SECTION_BEATS: usize = 16;

/// How many beats before and after a gap tell how long a beat is there
const NEAR_BEATS: usize = 8;

#[derive(uniffi::Record)]
pub struct Rhythm {
    /// The times of the beats in milliseconds; empty for silence
    pub beats: Vec<i32>,
    /// How strong the sound is that starts there, 0 to 100: four for each beat, on it and on the quarters after it
    pub accents: Vec<i32>,
    /// How loud and busy the song is around each beat, 0 to 100, compared to the rest of it
    pub energies: Vec<i32>,
    /// The beats where the song changes, e.g. from a verse to the chorus
    pub sections: Vec<i32>,
    /// The beats a bar starts with; only [better_rhythm] knows them
    pub bars: Vec<i32>,
}

/// The rhythm of the audio file at `path`, or None when it can't be read or decoded (WMA without ffmpeg).
#[uniffi::export]
pub fn rhythm(path: String) -> Option<Rhythm> {
    let sound = listen(Path::new(&path)).ok()?;
    let onsets = normalized(&sound.rises);
    let beats = track(&onsets);
    Some(describe(&sound, &onsets, &beats, vec![]))
}

/// The last call of [better_rhythm] that was stopped
static STOPPED: AtomicU32 = AtomicU32::new(0);

/// As [rhythm], but with the beats and bars that a neural network hears, which takes seconds instead of a moment.
/// Without any beats when it isn't sure of them; None when the file can't be read, it is too long, the device can't run
/// the network, or [stop_better_rhythm] was called with the same or a later `call`.
#[uniffi::export]
pub fn better_rhythm(path: String, call: u32) -> Option<Rhythm> {
    let (heard, downbeats) = network_beats(Path::new(&path), &|| STOPPED.load(Ordering::Relaxed) >= call)?;
    let sound = listen(Path::new(&path)).ok()?;
    let onsets = normalized(&sound.rises);
    let late = delay(&heard, &onsets);
    let on_time = |it: Vec<f32>| -> Vec<f32> { it.iter().map(|it| (it - late).max(0.0)).collect() };
    let beats = filled(&on_time(heard), sound.bands.len());
    let bars = bars(&on_time(downbeats), &beats);
    // Without bars it was guessing
    Some(describe(&sound, &onsets, if bars.is_empty() { &[] } else { &beats }, bars))
}

/// Makes the calls of [better_rhythm] up to `call` give up, also one that is only about to start.
#[uniffi::export]
pub fn stop_better_rhythm(call: u32) {
    STOPPED.fetch_max(call, Ordering::Relaxed);
}

#[cfg(target_pointer_width = "64")]
fn network_beats(path: &Path, is_stopped: &(dyn Fn() -> bool + Sync)) -> Option<(Vec<f32>, Vec<f32>)> {
    crate::beats::beats(path, is_stopped).ok()
}

/// Too slow there: the network's library has no vector instructions for 32-bit ARM.
#[cfg(not(target_pointer_width = "64"))]
fn network_beats(_path: &Path, _is_stopped: &(dyn Fn() -> bool + Sync)) -> Option<(Vec<f32>, Vec<f32>)> {
    None
}

/// How many seconds the beats in `heard` come after the sounds they belong to: the network hears them about 0.02 late.
fn delay(heard: &[f32], onsets: &[f32]) -> f32 {
    let strength = |frames: i32| -> f32 {
        heard
            .iter()
            .filter_map(|it| onsets.get(((it * FRAMES_PER_SECOND as f32).round() as i32 - frames) as usize))
            .sum()
    };
    let best = (-5..=5).max_by(|a, b| strength(*a).total_cmp(&strength(*b))).unwrap_or(0);
    best as f32 / FRAMES_PER_SECOND as f32
}

/// The frames of the beats at the seconds `heard`, and of those in between: the network leaves out what it isn't sure
/// of, e.g. in breaks. There, and up to both ends of the song, the tempo around goes on.
fn filled(heard: &[f32], frames: usize) -> Vec<usize> {
    if heard.len() <= NEAR_BEATS {
        return vec![];
    }
    let gaps: Vec<f32> = heard.windows(2).map(|it| it[1] - it[0]).collect();
    let usual = |gap: usize| percentile(&gaps[gap.saturating_sub(NEAR_BEATS)..(gap + NEAR_BEATS).min(gaps.len())], 0.5);
    let mut beats: Vec<f32> = std::iter::successors(Some(heard[0]), |it| Some(it - usual(0)))
        .take_while(|it| *it >= 0.0)
        .collect();
    beats.reverse();
    for i in 1..heard.len() {
        let last = beats[beats.len() - 1];
        let gap = heard[i] - last;
        let count = (gap / usual(i - 1)).round() as usize;
        beats.extend((1..=count).map(|it| last + gap * it as f32 / count as f32));
    }
    let end = frames as f32 / FRAMES_PER_SECOND as f32;
    let last = beats[beats.len() - 1];
    let rest = std::iter::successors(Some(last), |it| Some(it + usual(gaps.len()))).skip(1);
    beats.extend(rest.take_while(|it| *it < end));
    beats.iter().map(|it| (it * FRAMES_PER_SECOND as f32).round() as usize).filter(|it| *it < frames).collect()
}

/// The beats nearest to the seconds `heard`, and those in between that a bar must start with, as the others are as
/// long as usual; none when too few were heard.
fn bars(heard: &[f32], beats: &[usize]) -> Vec<i32> {
    let mut starts: Vec<usize> = heard
        .iter()
        .filter_map(|it| {
            let frame = it * FRAMES_PER_SECOND as f32;
            (0..beats.len()).min_by_key(|beat| (beats[*beat] as f32 - frame).abs() as usize)
        })
        .collect();
    starts.dedup();
    if starts.len() < NEAR_BEATS {
        return vec![];
    }
    let mut lengths: Vec<usize> = starts.windows(2).map(|it| it[1] - it[0]).collect();
    lengths.sort();
    let usual = lengths[lengths.len() / 2].max(2);
    let mut bars = vec![starts[0] % usual];
    for start in starts.into_iter().chain([beats.len()]) {
        while start > bars[bars.len() - 1] + usual * 3 / 2 {
            bars.push(bars[bars.len() - 1] + usual);
        }
        if start < beats.len() && start > bars[bars.len() - 1] + usual / 2 {
            bars.push(start);
        }
    }
    // Two beats are too few for the game: then every other bar
    let step = if usual < 3 { 2 } else { 1 };
    bars.into_iter().step_by(step).map(|it| it as i32).collect()
}

fn describe(sound: &Sound, onsets: &[f32], beats: &[usize], bars: Vec<i32>) -> Rhythm {
    let mut sections = sections(sound, beats);
    // A new part starts with a bar
    for section in &mut sections {
        let near = bars.iter().min_by_key(|it| (*it - *section).abs());
        *section = near.copied().filter(|it| (it - *section).abs() <= 2).unwrap_or(*section);
    }
    Rhythm {
        beats: beats.iter().map(|it| (it * 1000 / FRAMES_PER_SECOND) as i32).collect(),
        accents: accents(onsets, beats),
        energies: energies(sound, beats),
        sections,
        bars,
    }
}

/// The song in hundredths of a second.
struct Sound {
    /// How much louder the bands of the spectrum got
    rises: Vec<f32>,
    /// How loud each band is, on a logarithmic scale
    bands: Vec<Vec<f32>>,
}

fn listen(path: &Path) -> Result<Sound, Error> {
    // Without the silence encoders add in front, which players leave out too
    let mut decoding = Decoding::open(path, true)?;
    let mut buffer: Option<SampleBuffer<f32>> = None;
    let mut spectrum: Option<Spectrum> = None;
    let mut mono: Vec<f32> = Vec::new();
    let mut sound = Sound { rises: vec![], bands: vec![] };
    while let Some((count, spec)) = decoding.next(&mut buffer) {
        let channels = spec.channels.count();
        let spectrum = spectrum.get_or_insert_with(|| {
            let spectrum = Spectrum::new(spec.rate);
            // The first window's middle is the song's start
            mono.resize(spectrum.window.len() / 2, 0.0);
            spectrum
        });
        if let Some(samples) = &buffer {
            mix_down(&samples.samples()[..count * channels], channels, &mut mono);
        }
        let mut start = 0;
        while start + spectrum.window.len() <= mono.len() {
            let bands = spectrum.bands(&mono[start..start + spectrum.window.len()]);
            let before = sound.bands.last().unwrap_or(&bands);
            sound.rises.push(bands.iter().zip(before).map(|(now, before)| (now - before).max(0.0)).sum());
            sound.bands.push(bands);
            start += spectrum.hop;
        }
        mono.drain(..start);
    }
    Ok(sound)
}

struct Spectrum {
    fft: std::sync::Arc<dyn realfft::RealToComplex<f32>>,
    window: Vec<f32>,
    hop: usize,
    /// The first bin of each band, and the end of the last one
    edges: Vec<usize>,
}

impl Spectrum {
    fn new(rate: u32) -> Spectrum {
        let hop = rate as usize / FRAMES_PER_SECOND;
        let size = hop * 4;
        let hz_per_bin = rate as f32 / size as f32;
        let edges = (0..=BANDS)
            .map(|it| LOWEST_HZ * (HIGHEST_HZ / LOWEST_HZ).powf(it as f32 / BANDS as f32))
            .map(|hz| ((hz / hz_per_bin) as usize).min(size / 2))
            .collect();
        let window = (0..size)
            .map(|it| 0.5 - 0.5 * (std::f32::consts::TAU * it as f32 / size as f32).cos())
            .collect();
        Spectrum { fft: RealFftPlanner::new().plan_fft_forward(size), window, hop, edges }
    }

    fn bands(&self, samples: &[f32]) -> Vec<f32> {
        let mut input: Vec<f32> = samples.iter().zip(&self.window).map(|(sample, weight)| sample * weight).collect();
        let mut output = self.fft.make_output_vec();
        if self.fft.process(&mut input, &mut output).is_err() {
            return vec![0.0; BANDS];
        }
        self.edges
            .windows(2)
            .map(|edge| {
                let energy: f32 = output[edge[0]..edge[1].max(edge[0] + 1)].iter().map(|it| it.norm_sqr()).sum();
                energy.sqrt().ln_1p()
            })
            .collect()
    }
}

/// The strongest onset near each quarter of each beat; the last beat is as long as the one before.
fn accents(onsets: &[f32], beats: &[usize]) -> Vec<i32> {
    let strengths: Vec<f32> = (0..beats.len())
        .flat_map(|it| {
            let start = beats[it];
            let length = match it {
                _ if it + 1 < beats.len() => beats[it + 1] - start,
                0 => 0,
                _ => start - beats[it - 1],
            };
            (0..QUARTERS).map(move |quarter| start + length * quarter / QUARTERS)
        })
        .map(|frame| {
            let near = frame.saturating_sub(2).min(onsets.len())..(frame + 3).min(onsets.len());
            onsets[near].iter().copied().fold(0.0, f32::max)
        })
        .collect();
    let strong = percentile(&strengths, 0.95).max(f32::MIN_POSITIVE);
    strengths.iter().map(|it| (it / strong * 100.0).min(100.0) as i32).collect()
}

/// Half how loud, half how much starts, over the four beats before and after.
fn energies(sound: &Sound, beats: &[usize]) -> Vec<i32> {
    let scaled = |values: Vec<f32>, least: f32| -> Vec<f32> {
        let smooth: Vec<f32> = (0..values.len())
            .map(|it| mean(&values[it.saturating_sub(4)..(it + 4).min(values.len())]))
            .collect();
        let high = percentile(&smooth, 0.95);
        // A song that stays the same has no quiet parts, however little they differ
        let range = (high - percentile(&smooth, 0.05)).max(least * high).max(f32::MIN_POSITIVE);
        smooth.iter().map(|it| (1.0 - (high - it) / range).clamp(0.0, 1.0)).collect()
    };
    let loudness: Vec<f32> = (0..beats.len())
        .map(|it| mean(&sound.bands[between(beats, it, sound.bands.len())].iter().map(|it| mean(it)).collect::<Vec<_>>()))
        .collect();
    let rises = (0..beats.len()).map(|it| mean(&sound.rises[between(beats, it, sound.rises.len())])).collect();
    scaled(loudness, 0.25)
        .iter()
        .zip(scaled(rises, 0.5))
        .map(|(loud, busy)| ((loud + busy) * 50.0) as i32)
        .collect()
}

/// The beats whose [SECTION_BEATS] after sound most unlike those before.
fn sections(sound: &Sound, beats: &[usize]) -> Vec<i32> {
    // The mean spectrum of each beat, then its sums from the start, for quick means of many
    let mut sums = vec![vec![0.0f32; BANDS]];
    for it in 0..beats.len() {
        let frames = &sound.bands[between(beats, it, sound.bands.len())];
        let before = &sums[it];
        let sum = (0..BANDS)
            .map(|band| before[band] + frames.iter().map(|it| it[band]).sum::<f32>() / frames.len().max(1) as f32)
            .collect();
        sums.push(sum);
    }
    let changes: Vec<f32> = (0..beats.len())
        .map(|it| {
            if it < SECTION_BEATS || it + SECTION_BEATS > beats.len() {
                return 0.0;
            }
            (0..BANDS)
                .map(|band| sums[it + SECTION_BEATS][band] + sums[it - SECTION_BEATS][band] - 2.0 * sums[it][band])
                .map(|it| (it / SECTION_BEATS as f32).powi(2))
                .sum::<f32>()
                .sqrt()
        })
        .collect();
    let least = 1.3 * mean(&changes);
    (0..beats.len())
        .filter(|it| {
            let near = it.saturating_sub(SECTION_BEATS / 2)..(it + SECTION_BEATS / 2).min(beats.len());
            changes[*it] > least && changes[near].iter().all(|other| *other <= changes[*it])
        })
        .map(|it| it as i32)
        .collect()
}

/// The frames of the beat at `index`, up to the next one.
fn between(beats: &[usize], index: usize, end: usize) -> std::ops::Range<usize> {
    beats[index]..beats.get(index + 1).copied().unwrap_or(end)
}

fn mean(values: &[f32]) -> f32 {
    values.iter().sum::<f32>() / values.len().max(1) as f32
}

fn percentile(values: &[f32], part: f32) -> f32 {
    let mut sorted = values.to_vec();
    sorted.sort_by(f32::total_cmp);
    sorted.get((sorted.len() as f32 * part) as usize).or(sorted.last()).copied().unwrap_or(0.0)
}

/// The frames with a beat.
fn track(onsets: &[f32]) -> Vec<usize> {
    let Some(period) = period(onsets) else {
        return vec![];
    };
    // For each frame, the best row of beats that ends there, and the beat before it
    let mut scores = onsets.to_vec();
    let mut previous: Vec<Option<usize>> = vec![None; onsets.len()];
    let costs: Vec<f32> = (0..=2 * period)
        .map(|it| TIGHTNESS * (it.max(1) as f32 / period as f32).ln().powi(2))
        .collect();
    for frame in 0..onsets.len() {
        let best = (period / 2..=2 * period)
            .take_while(|gap| *gap <= frame)
            .map(|gap| (frame - gap, scores[frame - gap] - costs[gap]))
            .max_by(|a, b| a.1.total_cmp(&b.1));
        if let Some((before, score)) = best {
            if score > 0.0 {
                scores[frame] += score;
                previous[frame] = Some(before);
            }
        }
    }
    let end = scores.len().saturating_sub(period);
    let last = (end..scores.len()).max_by(|a, b| scores[*a].total_cmp(&scores[*b]));
    let mut beats: Vec<usize> = std::iter::successors(last, |it| previous[*it]).collect();
    beats.reverse();
    beats
}

/// [onsets] less what is usual around them, so quiet parts count as much as loud ones.
fn normalized(onsets: &[f32]) -> Vec<f32> {
    let reach = FRAMES_PER_SECOND / 2;
    let mut sums = vec![0.0f64];
    for onset in onsets {
        sums.push(sums[sums.len() - 1] + f64::from(*onset));
    }
    let mut result: Vec<f32> = (0..onsets.len())
        .map(|it| {
            let from = it.saturating_sub(reach);
            let to = (it + reach).min(onsets.len());
            (onsets[it] - ((sums[to] - sums[from]) / (to - from) as f64) as f32).max(0.0)
        })
        .collect();
    let deviation = (result.iter().map(|it| it * it).sum::<f32>() / result.len().max(1) as f32).sqrt();
    if deviation > 0.0 {
        result.iter_mut().for_each(|it| *it /= deviation);
    }
    result
}

/// The frames from one beat to the next, or None for silence.
fn period(onsets: &[f32]) -> Option<usize> {
    let shortest = (60.0 * FRAMES_PER_SECOND as f32 / FASTEST_BPM) as usize;
    let longest = (60.0 * FRAMES_PER_SECOND as f32 / SLOWEST_BPM) as usize;
    let likeness = |lag: usize| -> f32 { onsets.iter().zip(onsets.iter().skip(lag)).map(|(a, b)| a * b).sum() };
    let likenesses: Vec<f32> = (0..=longest * 2 + 1).map(likeness).collect();
    let score = |lag: usize| {
        // A beat also repeats after two; and of a tempo and its double, people tap the one nearer to 120
        let double = likenesses[lag * 2 - 1..=lag * 2 + 1].iter().copied().fold(0.0, f32::max);
        let bpm = 60.0 * FRAMES_PER_SECOND as f32 / lag as f32;
        (likenesses[lag] + 0.5 * double) * (-0.5 * (bpm / 120.0).log2().powi(2)).exp()
    };
    (shortest..=longest)
        .map(|lag| (lag, score(lag)))
        .filter(|it| it.1 > 0.0)
        .max_by(|a, b| a.1.total_cmp(&b.1))
        .map(|it| it.0)
}
