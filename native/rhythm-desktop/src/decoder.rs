//! File decoder: symphonia at the file's native sample rate, interleaved f32 output.

use std::fs::File;
use std::path::Path;

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{Decoder as SymDecoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::TimeBase;

pub struct Decoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn SymDecoder>,
    track_id: u32,
    pub sample_rate: u32,
    pub channels: usize,
    pub total_frames: u64,
    pub bits_per_sample: u32,
    time_base: Option<TimeBase>,
    /// decoded samples not yet handed out (interleaved)
    pending: Vec<f32>,
    pending_pos: usize,
    /// frames to drop after an inexact seek
    skip_frames: u64,
    sbuf: Option<SampleBuffer<f32>>,
    eof: bool,
}

impl Decoder {
    pub fn open(path: &Path) -> Result<Decoder, String> {
        let file = File::open(path).map_err(|e| format!("open {}: {e}", path.display()))?;
        let mss = MediaSourceStream::new(Box::new(file), Default::default());
        let mut hint = Hint::new();
        if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
            hint.with_extension(ext);
        }
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &FormatOptions { enable_gapless: true, ..Default::default() }, &MetadataOptions::default())
            .map_err(|e| format!("unsupported file: {e}"))?;
        let format = probed.format;
        let track = format
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or("no audio track")?
            .clone();
        let p = &track.codec_params;
        let sample_rate = p.sample_rate.ok_or("unknown sample rate")?;
        let channels = p.channels.map(|c| c.count()).unwrap_or(2).max(1);
        let decoder = symphonia::default::get_codecs()
            .make(p, &DecoderOptions::default())
            .map_err(|e| format!("no decoder: {e}"))?;
        Ok(Decoder {
            format,
            decoder,
            track_id: track.id,
            sample_rate,
            channels,
            total_frames: p.n_frames.unwrap_or(0),
            bits_per_sample: p.bits_per_sample.unwrap_or(0),
            time_base: p.time_base,
            pending: Vec::new(),
            pending_pos: 0,
            skip_frames: 0,
            sbuf: None,
            eof: false,
        })
    }

    /// Fill `out` with interleaved samples. Returns the number of samples written
    /// (a multiple of `channels`), or `None` at end of stream.
    pub fn read(&mut self, out: &mut [f32]) -> Option<usize> {
        let want = out.len() - out.len() % self.channels;
        let mut n = 0;
        while n < want {
            if self.pending_pos < self.pending.len() {
                let take = (self.pending.len() - self.pending_pos).min(want - n);
                out[n..n + take].copy_from_slice(&self.pending[self.pending_pos..self.pending_pos + take]);
                self.pending_pos += take;
                n += take;
                continue;
            }
            if self.eof || !self.decode_next() {
                self.eof = true;
                break;
            }
        }
        if n == 0 && self.eof {
            None
        } else {
            Some(n)
        }
    }

    fn decode_next(&mut self) -> bool {
        loop {
            let packet = match self.format.next_packet() {
                Ok(p) => p,
                Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => return false,
                Err(SymError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(e) => {
                    crate::set_error(format!("read: {e}"));
                    return false;
                }
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            match self.decoder.decode(&packet) {
                Ok(buf) => {
                    let spec = *buf.spec();
                    let frames = buf.frames();
                    if frames == 0 {
                        continue;
                    }
                    let sb = match &mut self.sbuf {
                        Some(sb) if sb.capacity() >= frames * spec.channels.count() => sb,
                        _ => {
                            self.sbuf = Some(SampleBuffer::new(buf.capacity() as u64, spec));
                            self.sbuf.as_mut().unwrap()
                        }
                    };
                    sb.copy_interleaved_ref(buf);
                    let s = sb.samples();
                    let ch = self.channels;
                    let skip = (self.skip_frames as usize).min(s.len() / ch);
                    self.skip_frames -= skip as u64;
                    self.pending.clear();
                    self.pending.extend_from_slice(&s[skip * ch..]);
                    self.pending_pos = 0;
                    if self.pending.is_empty() {
                        continue;
                    }
                    return true;
                }
                Err(SymError::DecodeError(e)) => {
                    // a damaged frame: skip it, keep playing
                    crate::set_error(format!("decode: {e}"));
                    continue;
                }
                Err(e) => {
                    crate::set_error(format!("decode: {e}"));
                    return false;
                }
            }
        }
    }

    /// Seek to an exact frame (sample-accurate: overshoot from the container is skipped).
    pub fn seek(&mut self, frame: u64) -> bool {
        let to = SeekTo::TimeStamp { ts: self.frame_to_ts(frame), track_id: self.track_id };
        match self.format.seek(SeekMode::Accurate, to) {
            Ok(seeked) => {
                self.decoder.reset();
                self.pending.clear();
                self.pending_pos = 0;
                self.eof = false;
                let actual = self.ts_to_frame(seeked.actual_ts);
                self.skip_frames = frame.saturating_sub(actual);
                true
            }
            Err(e) => {
                crate::set_error(format!("seek: {e}"));
                false
            }
        }
    }

    fn frame_to_ts(&self, frame: u64) -> u64 {
        match self.time_base {
            Some(tb) if tb.denom != self.sample_rate || tb.numer != 1 => {
                // ts = seconds / (numer/denom)
                let secs = frame as f64 / self.sample_rate as f64;
                (secs * tb.denom as f64 / tb.numer as f64).round() as u64
            }
            _ => frame,
        }
    }

    fn ts_to_frame(&self, ts: u64) -> u64 {
        match self.time_base {
            Some(tb) if tb.denom != self.sample_rate || tb.numer != 1 => {
                let secs = ts as f64 * tb.numer as f64 / tb.denom as f64;
                (secs * self.sample_rate as f64).round() as u64
            }
            _ => ts,
        }
    }
}
