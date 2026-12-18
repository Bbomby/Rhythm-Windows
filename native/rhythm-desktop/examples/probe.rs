//! Decode check without sound: `cargo run --release --example probe -- FILE...`
//! Prints format, decodes everything, seeks to the middle, and opens a muted shared-mode output.
use std::path::Path;
use std::time::Instant;

fn main() {
    for p in std::env::args().skip(1) {
        let t0 = Instant::now();
        let mut d = match rhythm_desktop::Decoder::open(Path::new(&p)) {
            Ok(d) => d,
            Err(e) => { println!("{p}: {e}"); continue; }
        };
        let mut buf = vec![0f32; 4096 * d.channels];
        let mut frames = 0u64;
        let mut peak = 0f32;
        while let Some(n) = d.read(&mut buf) {
            frames += (n / d.channels) as u64;
            for x in &buf[..n] { peak = peak.max(x.abs()); }
        }
        let secs = frames as f64 / d.sample_rate as f64;
        let mid = frames / 2;
        let ok = d.seek(mid);
        let after = d.read(&mut buf).unwrap_or(0);
        println!("{}: {} Hz, {} ch, {}-bit, {} frames ({:.1} s, header says {}), peak {:.3}, decoded in {:.2} s ({:.0}x), seek mid ok={ok} read={after}",
            Path::new(&p).file_name().unwrap().to_string_lossy(), d.sample_rate, d.channels, d.bits_per_sample, frames, secs, d.total_frames, peak,
            t0.elapsed().as_secs_f64(), secs / t0.elapsed().as_secs_f64());
    }
    // output check, silent: shared mode, volume 0
    match rhythm_desktop::Output::open(48000, 2, false, 300) {
        Ok(o) => {
            o.set_volume(0.0);
            let z = vec![0f32; 48000 * 2];
            let n = o.write(&z, 2000);
            std::thread::sleep(std::time::Duration::from_millis(600));
            println!("output: {} | queued {n} samples, played {} frames, underruns {}", o.desc, o.played_frames(), o.underruns());
        }
        Err(e) => println!("output open failed: {e}"),
    }
}
