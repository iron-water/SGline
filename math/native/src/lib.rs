use ratex_layout::{
    layout_with_fallback_provider, to_display_list_with_sources, validate_layout,
    FallbackGlyphMetrics, LayoutOptions,
};
use ratex_parser::parse_with_sources;
use ratex_types::color::Color;

#[cfg(target_os = "android")]
mod android;
mod source_boxes;
mod wire;

pub const MAX_LATEX_BYTES: usize = 65_536;

// Distinct from all valid LaTeX colors. Android supplies the current ink color.
const CURRENT_INK: Color = Color::new(-1.0, 0.0, 0.0, 1.0);

/// Layout in em once, then encode the drawing and its source boxes for the host.
pub fn encode_formula(
    latex: &str,
    measure: impl FnMut(char) -> Option<FallbackGlyphMetrics>,
) -> Result<Vec<u8>, String> {
    if latex.len() > MAX_LATEX_BYTES {
        return Err("Formula exceeds the input size limit".into());
    }
    let parsed = parse_with_sources(latex).map_err(|error| error.to_string())?;
    let options = LayoutOptions::default().with_color(CURRENT_INK);
    let tree = layout_with_fallback_provider(&parsed.nodes, &options, measure);
    validate_layout(&tree)?;
    let (display, regions) = to_display_list_with_sources(&tree);
    let parts = source_boxes::collect(&parsed.names, &regions)?;
    wire::encode(&display, &parts, latex, parsed.input_offset)
}
