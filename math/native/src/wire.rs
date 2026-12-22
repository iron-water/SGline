use ratex_types::color::Color;
use ratex_types::display_item::{DisplayItem, DisplayList};
use ratex_types::path_command::PathCommand;

use crate::{source_boxes::Part, CURRENT_INK};

const MAX_PACKET_BYTES: usize = 16 * 1024 * 1024;
// The index is the wire ID. Keep this in sync with Android's FormulaFonts table.
const FONT_NAMES: &[&str] = &[
    "AMS-Regular",
    "Caligraphic-Regular",
    "Fraktur-Bold",
    "Fraktur-Regular",
    "Main-Bold",
    "Main-BoldItalic",
    "Main-Italic",
    "Main-Regular",
    "Math-BoldItalic",
    "Math-Italic",
    "SansSerif-Bold",
    "SansSerif-Italic",
    "SansSerif-Regular",
    "Script-Regular",
    "Size1-Regular",
    "Size2-Regular",
    "Size3-Regular",
    "Size4-Regular",
    "Typewriter-Regular",
    "CJK-Regular",
    "CJK-Fallback",
    "Emoji-Fallback",
];

pub(crate) fn encode(
    display: &DisplayList,
    parts: &[Part<'_>],
    input: &str,
    input_offset: usize,
) -> Result<Vec<u8>, String> {
    let mut bytes = Vec::with_capacity(20 + display.items.len() * 23 + parts.len() * 32);
    bytes.extend_from_slice(b"SGM1");
    floats(
        &mut bytes,
        [display.width.max(0.0), display.total_height().max(0.0)],
    )?;
    u32_le(&mut bytes, display.items.len() as u32);
    u32_le(&mut bytes, parts.len() as u32);
    for item in &display.items {
        match item {
            DisplayItem::GlyphPath {
                x,
                y,
                scale,
                font,
                char_code,
                color,
            } => {
                let font_id = FONT_NAMES
                    .iter()
                    .position(|name| *name == font.as_str())
                    .ok_or_else(|| format!("Unknown RaTeX font {font}"))?;
                let face = ratex_font::FontId::parse(font)
                    .ok_or_else(|| format!("Unknown RaTeX font {font}"))?;
                let glyph = ratex_font::katex_ttf_glyph_char(face, *char_code);
                command(&mut bytes, 1, false, *color);
                bytes.push(font_id as u8);
                u32_le(&mut bytes, glyph as u32);
                floats(&mut bytes, [*x, *y, *scale])?;
            }
            DisplayItem::Line {
                x,
                y,
                width,
                thickness,
                dashed,
                color,
            } => {
                command(&mut bytes, 2, *dashed, *color);
                floats(&mut bytes, [*x, *y, *width, *thickness])?;
            }
            DisplayItem::Rect {
                x,
                y,
                width,
                height,
                color,
            } => {
                command(&mut bytes, 3, false, *color);
                floats(&mut bytes, [*x, *y, *width, *height])?;
            }
            DisplayItem::Path {
                x,
                y,
                commands,
                fill,
                color,
            } => {
                if commands.len() > (MAX_PACKET_BYTES.saturating_sub(bytes.len())) / 25 {
                    return Err("Formula path exceeds the drawing size limit".into());
                }
                command(&mut bytes, 4, *fill, *color);
                floats(&mut bytes, [*x, *y])?;
                u32_le(&mut bytes, commands.len() as u32);
                for path in commands {
                    match *path {
                        PathCommand::MoveTo { x, y } => {
                            bytes.push(1);
                            floats(&mut bytes, [x, y])?;
                        }
                        PathCommand::LineTo { x, y } => {
                            bytes.push(2);
                            floats(&mut bytes, [x, y])?;
                        }
                        PathCommand::QuadTo { x1, y1, x, y } => {
                            bytes.push(3);
                            floats(&mut bytes, [x1, y1, x, y])?;
                        }
                        PathCommand::CubicTo {
                            x1,
                            y1,
                            x2,
                            y2,
                            x,
                            y,
                        } => {
                            bytes.push(4);
                            floats(&mut bytes, [x1, y1, x2, y2, x, y])?;
                        }
                        PathCommand::Close => bytes.push(5),
                    }
                }
            }
        }
        if bytes.len() > MAX_PACKET_BYTES {
            return Err("Formula exceeds the drawing size limit".into());
        }
    }
    let offsets = utf16_offsets(input);
    for part in parts {
        let start = part.span.start + input_offset;
        let end = part.span.end + input_offset;
        if start > end
            || end > input.len()
            || !input.is_char_boundary(start)
            || !input.is_char_boundary(end)
        {
            return Err("Invalid formula source location".into());
        }
        bytes.push(part.name.len() as u8);
        bytes.extend_from_slice(part.name.as_bytes());
        u32_le(&mut bytes, offsets[start]);
        u32_le(&mut bytes, offsets[end]);
        floats(&mut bytes, part.bounds)?;
        if bytes.len() > MAX_PACKET_BYTES {
            return Err("Formula exceeds the drawing size limit".into());
        }
    }
    Ok(bytes)
}

fn command(bytes: &mut Vec<u8>, kind: u8, flag: bool, color: Color) {
    bytes.push(kind);
    bytes.push(u8::from(color == CURRENT_INK) | (u8::from(flag) << 1));
    let channel = |value: f32| (value.clamp(0.0, 1.0) * 255.0).round() as u32;
    let argb =
        channel(color.a) << 24 | channel(color.r) << 16 | channel(color.g) << 8 | channel(color.b);
    u32_le(bytes, argb);
}

fn u32_le(bytes: &mut Vec<u8>, value: u32) {
    bytes.extend_from_slice(&value.to_le_bytes());
}

fn floats<const N: usize>(bytes: &mut Vec<u8>, values: [f64; N]) -> Result<(), String> {
    for value in values {
        let value = value as f32;
        if !value.is_finite() {
            return Err("Formula layout has a non-finite coordinate".into());
        }
        bytes.extend_from_slice(&value.to_le_bytes());
    }
    Ok(())
}

fn utf16_offsets(input: &str) -> Vec<u32> {
    let mut offsets = vec![0; input.len() + 1];
    let mut count = 0;
    for (byte, ch) in input.char_indices() {
        offsets[byte] = count;
        count += ch.len_utf16() as u32;
    }
    offsets[input.len()] = count;
    offsets
}
