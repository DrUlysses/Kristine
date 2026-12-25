//! Better beats than those of [crate::rhythm], and the bars: Beat This! (Foscarin, Schlüter, Widmer, "Beat This!
//! Accurate Beat Tracking Without DBN Postprocessing", 2024), its small model run by the `beat-this` crate. That takes
//! seconds and about 200 MB, so it runs on two threads that let all others go first, and can be stopped on the way.

use crate::{mix_down, Decoding};
use anyhow::{anyhow, ensure, Result};
use beat_this::{BeatThis, Model, Tensor};
use rten::{RunOptions, ThreadPool, ValueView};
use rten_tensor::Layout;
use std::collections::HashMap;
use std::path::Path;
use std::sync::Arc;
use symphonia::core::audio::SampleBuffer;

// From github.com/danigb/beat-this-rs, folder models
static MEL_MODEL: &[u8] = include_bytes!("models/mel_spectrogram.onnx");
static BEAT_MODEL: &[u8] = include_bytes!("models/beat_this_small.onnx");

const THREADS: usize = 2;

/// Longer files are mixes, whose spectrum alone would fill the memory
const MAX_SECONDS: usize = 15 * 60;

/// How many frames (50 per second) the model hears at once. The crate gives it 30 s, for which it needs 500 MB; with
/// 15 s it finds the beats as well
const WINDOW: usize = 750;

/// The frames at the ends of a window, where the model misses what comes before or after
const CONTEXT: usize = 125;

/// The beats of the audio file at `path` and the first ones of the bars, in seconds. Gives up when `is_stopped`.
pub fn beats(path: &Path, is_stopped: &(dyn Fn() -> bool + Sync)) -> Result<(Vec<f32>, Vec<f32>)> {
    std::thread::scope(|scope| {
        let analysis = scope.spawn(|| {
            step_back();
            analyze(path, is_stopped)
        });
        analysis.join().map_err(|_| anyhow!("the model crashed"))?
    })
}

/// Lets all other threads go before this one and those it starts, above all the player's.
fn step_back() {
    // For Linux a thread is a process here; 0 is this one
    #[cfg(any(target_os = "linux", target_os = "android"))]
    unsafe {
        libc::setpriority(libc::PRIO_PROCESS, 0, 10);
    }
}

fn analyze(path: &Path, is_stopped: &(dyn Fn() -> bool + Sync)) -> Result<(Vec<f32>, Vec<f32>)> {
    let threads = Arc::new(ThreadPool::with_num_threads(THREADS));
    let load = |bytes| -> Result<Network> {
        Ok(Network { model: rten::Model::load_static_slice(bytes)?, threads: threads.clone(), is_stopped })
    };
    let mut tracker = BeatThis::from_models(load(MEL_MODEL)?, load(BEAT_MODEL)?);
    let mut decoding = Decoding::open(path, true)?;
    let mut buffer: Option<SampleBuffer<f32>> = None;
    let mut stream = None;
    let mut mono: Vec<f32> = Vec::new();
    let mut frames = 0;
    while let Some((count, spec)) = decoding.next(&mut buffer) {
        frames += count;
        ensure!(frames <= MAX_SECONDS * spec.rate as usize, "too long");
        let channels = spec.channels.count();
        if stream.is_none() {
            stream = Some(tracker.stream(spec.rate)?);
        }
        if let (Some(stream), Some(samples)) = (&mut stream, &buffer) {
            mono.clear();
            mix_down(&samples.samples()[..count * channels], channels, &mut mono);
            stream.push(&mono)?;
        }
    }
    let found = stream.ok_or_else(|| anyhow!("no audio"))?.finish()?;
    Ok((found.beats, found.downbeats))
}

/// One of the two models: the first turns the sound into a spectrum, the second finds the beats in that.
struct Network<'a> {
    model: rten::Model,
    threads: Arc<ThreadPool>,
    is_stopped: &'a (dyn Fn() -> bool + Sync),
}

impl Network<'_> {
    fn pass(&self, shape: &[usize], data: &[f32]) -> Result<HashMap<String, Tensor>> {
        ensure!(!(self.is_stopped)(), "stopped");
        let input = ValueView::from_shape(shape, data)?;
        let mut options = RunOptions::default();
        options.thread_pool = Some(self.threads.clone());
        let ids = self.model.output_ids();
        let outputs = self.model.run(vec![(self.model.input_ids()[0], input.into())], ids, Some(options))?;
        ids.iter()
            .zip(outputs)
            .map(|(id, output)| {
                let info = self.model.node_info(*id);
                let name = info.as_ref().and_then(|it| it.name()).ok_or_else(|| anyhow!("output without a name"))?;
                let output = output.into_tensor::<f32>().ok_or_else(|| anyhow!("{name} is not f32"))?;
                Ok((name.to_string(), Tensor { shape: output.shape().to_vec(), data: output.into_data() }))
            })
            .collect()
    }
}

impl Model for Network<'_> {
    /// Hears a long spectrum in windows that overlap by twice the [CONTEXT].
    fn run(&mut self, inputs: &[(&str, &Tensor)]) -> Result<HashMap<String, Tensor>> {
        let [(name, input)] = inputs else {
            return Err(anyhow!("{} inputs", inputs.len()));
        };
        let frames = input.shape[1];
        if *name != "spectrogram" || frames <= WINDOW {
            return self.pass(&input.shape, &input.data);
        }
        let bins = input.shape[2];
        let mut whole: HashMap<String, Tensor> = HashMap::new();
        for wanted in (0..frames - 2 * CONTEXT).step_by(WINDOW - 2 * CONTEXT) {
            let start = wanted.min(frames - WINDOW);
            let window = &input.data[start * bins..(start + WINDOW) * bins];
            for (name, part) in self.pass(&[1, WINDOW, bins], window)? {
                let whole = whole
                    .entry(name)
                    .or_insert_with(|| Tensor { shape: vec![1, frames], data: vec![0.0; frames] });
                let from = if start == 0 { 0 } else { wanted + CONTEXT };
                whole.data[from..start + WINDOW].copy_from_slice(&part.data[from - start..]);
            }
        }
        Ok(whole)
    }
}
