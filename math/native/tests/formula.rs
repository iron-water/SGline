use std::collections::HashMap;
use std::io::{Cursor, Read};

use ratex_layout::FallbackGlyphMetrics;
use sg_math::encode_formula;

#[derive(Debug)]
struct Part {
    range: (usize, usize),
    rect: [f32; 4],
}

impl Part {
    fn text(&self, source: &str) -> String {
        let utf16: Vec<_> = source.encode_utf16().collect();
        String::from_utf16(&utf16[self.range.0..self.range.1]).unwrap()
    }
}

struct Layout {
    width: f32,
    height: f32,
    drawing: Vec<u8>,
    parts: HashMap<String, Part>,
}

fn layout(source: &str) -> Layout {
    let bytes = encode_formula(source, |_| {
        Some(FallbackGlyphMetrics {
            width: 1.0,
            height: 0.8,
            depth: 0.2,
        })
    })
    .unwrap();
    assert_eq!(&bytes[..4], b"SGM1");
    let mut data = Cursor::new(bytes.as_slice());
    data.set_position(4);
    let width = f32::from_bits(u32(&mut data));
    let height = f32::from_bits(u32(&mut data));
    let commands = u32(&mut data);
    let part_count = u32(&mut data);
    for _ in 0..commands {
        let kind = u8(&mut data);
        skip(&mut data, 5);
        match kind {
            1 => skip(&mut data, 17),
            2 | 3 => skip(&mut data, 16),
            4 => {
                skip(&mut data, 8);
                for _ in 0..u32(&mut data) {
                    let verb = u8(&mut data);
                    skip(
                        &mut data,
                        match verb {
                            1 | 2 => 8,
                            3 => 16,
                            4 => 24,
                            5 => 0,
                            _ => panic!("unknown path verb {verb}"),
                        },
                    );
                }
            }
            _ => panic!("unknown command {kind}"),
        }
    }
    let drawing = bytes[20..data.position() as usize].to_vec();
    let mut parts = HashMap::new();
    for _ in 0..part_count {
        let mut name = vec![0; u8(&mut data) as usize];
        data.read_exact(&mut name).unwrap();
        let range = (u32(&mut data) as usize, u32(&mut data) as usize);
        let rect = std::array::from_fn(|_| f32::from_bits(u32(&mut data)));
        assert!(parts
            .insert(String::from_utf8(name).unwrap(), Part { range, rect })
            .is_none());
    }
    assert_eq!(data.position(), bytes.len() as u64);
    Layout {
        width,
        height,
        drawing,
        parts,
    }
}

fn u8(data: &mut Cursor<&[u8]>) -> u8 {
    let mut value = [0];
    data.read_exact(&mut value).unwrap();
    value[0]
}

fn u32(data: &mut Cursor<&[u8]>) -> u32 {
    let mut value = [0; 4];
    data.read_exact(&mut value).unwrap();
    u32::from_le_bytes(value)
}

fn skip(data: &mut Cursor<&[u8]>, len: u64) {
    data.set_position(data.position() + len);
}

#[test]
fn nested_parts_use_original_utf16_offsets_and_display_positions() {
    let source = r"  $$ \text{𠮷}+\frac{x^{2}}{\sqrt[3]{z}} $$  ";
    let f = layout(source);
    let num = &f.parts["num"];
    let den = &f.parts["den"];
    let radicand = &f.parts["radicand"];
    assert_eq!(num.text(source), "{x^{2}}");
    assert_eq!(den.text(source), r"{\sqrt[3]{z}}");
    assert_eq!(f.parts["sup"].text(source), "{2}");
    assert_eq!(radicand.text(source), "{z}");
    assert_eq!(f.parts["index"].text(source), "[3]");
    assert!(f.parts.values().any(|part| part.text(source) == "𠮷"));
    assert!(num.rect[3] < den.rect[1]);
    assert!(den.rect[0] < radicand.rect[0]);
    assert!(radicand.rect[2] <= den.rect[2] + 1e-5);
    assert!(den.rect[3] <= f.height + 1e-5);
}

#[test]
fn named_ranges_preserve_outer_spacing_and_script_attachment() {
    let plain = layout("a+b=c^2");
    let source = r"a\htmlId{middle}{+b=}\htmlId{end}{c}^2";
    let marked = layout(source);
    assert_eq!(marked.width, plain.width);
    assert_eq!(marked.height, plain.height);
    assert_eq!(marked.drawing, plain.drawing);
    assert_eq!(marked.parts["middle"].text(source), "{+b=}");
    assert_eq!(marked.parts["end"].text(source), "{c}");
    assert!(marked.parts["middle"].rect[2] <= marked.parts["end"].rect[0]);
    assert_eq!(marked.parts["sup"].text(source), "2");
}

#[test]
fn limits_cells_and_duplicate_denominators_have_deterministic_keys() {
    let source = r"\int_{0}^{1}\frac{a}{b}+\frac{c}{d}\begin{pmatrix}p&q\\r&s\end{pmatrix}";
    let f = layout(source);
    assert_eq!(f.parts["upper"].text(source), "{1}");
    assert_eq!(f.parts["lower"].text(source), "{0}");
    assert_eq!(f.parts["den"].text(source), "{b}");
    assert_eq!(f.parts["den2"].text(source), "{d}");
    assert_eq!(f.parts["r1c2"].text(source), "q");
    assert_eq!(f.parts["r2c1"].text(source), "r");
    assert!(f.parts["r1c2"].rect[0] > f.parts["r1c1"].rect[0]);
    assert!(f.parts["r2c1"].rect[1] > f.parts["r1c1"].rect[1]);
    assert_eq!(
        encode_formula(source, |_| None).unwrap(),
        encode_formula(source, |_| None).unwrap()
    );
}

#[test]
fn macro_literals_point_to_the_call_and_arguments_retain_their_range() {
    let source = r"\def\ratio#1{\frac{1}{#1}}\ratio{abc}";
    let f = layout(source);
    assert_eq!(f.parts["num"].text(source), r"\ratio{abc}");
    assert!(f.parts.values().any(|part| part.text(source) == "a"));
}

#[test]
fn wide_math_letters_use_the_bundled_font_cmap_slot() {
    let formula = layout("𝐀");
    let mut glyph = Cursor::new(formula.drawing.as_slice());
    assert_eq!(u8(&mut glyph), 1);
    skip(&mut glyph, 5);
    assert_eq!(u8(&mut glyph), 4); // Main-Bold
    assert_eq!(u32(&mut glyph), u32::from('A'));
}

#[test]
fn invalid_or_oversized_input_returns_an_error() {
    for source in [r"\frac{x}{", r"\htmlId{bad/key}{x}", r"\ce{H2O}"] {
        assert!(encode_formula(source, |_| None).is_err(), "{source}");
    }
    assert!(encode_formula(&"x".repeat(sg_math::MAX_LATEX_BYTES + 1), |_| None).is_err());
}
