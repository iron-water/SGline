//! Host-side time for parsing, layout and binary encoding of one three-line derivation.
//! No JNI, Android drawing or row reuse is included.
use sg_math::encode_formula;
use std::hint::black_box;
use std::time::Instant;

const LINES: [&str; 3] = [
    r"I_n=\int_0^1 x^n\,dx",
    r"I_n=\left[\frac{x^{n+1}}{n+1}\right]_0^1=\frac{1}{n+1}",
    r"\lim_{n\to\infty} I_n=0",
];

fn derivation() -> usize {
    LINES
        .iter()
        .map(|line| {
            let result = encode_formula(black_box(line), |_| None).expect("valid formula");
            assert!(result.starts_with(b"SGM1"));
            black_box(result).len()
        })
        .sum()
}

fn main() {
    let bytes = derivation();
    for _ in 0..49 {
        assert_eq!(derivation(), bytes);
    }
    let mut samples = Vec::with_capacity(1_000);
    for _ in 0..1_000 {
        let start = Instant::now();
        let size = derivation();
        samples.push(start.elapsed().as_nanos());
        assert_eq!(size, bytes);
    }
    samples.sort_unstable();
    println!(
        "host={} {} debug_assertions={} rows=3 bytes={} warmup=50 samples={} p50_ns={} p95_ns={}",
        std::env::consts::OS,
        std::env::consts::ARCH,
        cfg!(debug_assertions),
        bytes,
        samples.len(),
        samples[499],
        samples[949],
    );
}
