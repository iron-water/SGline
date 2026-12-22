use std::collections::{HashMap, HashSet};

use ratex_layout::{layout_box::SourceRole, SourceBox};
use ratex_parser::{NamedSource, SourceLocation};

const MAX_PARTS: usize = 131_072;

pub(crate) struct Part<'a> {
    pub name: String,
    pub span: &'a SourceLocation,
    pub bounds: [f64; 4],
}

pub(crate) fn collect<'a>(
    names: &'a [NamedSource],
    regions: &'a [SourceBox],
) -> Result<Vec<Part<'a>>, String> {
    if regions.len() > MAX_PARTS {
        return Err("Too many formula source regions".into());
    }
    let mut used = HashSet::new();
    let mut suffixes = HashMap::new();
    let mut parts = Vec::with_capacity(regions.len());

    if !names.is_empty() {
        let mut by_start: Vec<_> = regions.iter().collect();
        by_start.sort_unstable_by_key(|part| part.source.span.start);
        for marker in names {
            let first = by_start.partition_point(|part| part.source.span.start < marker.span.start);
            let matching = by_start[first..]
                .iter()
                .take_while(|part| part.source.span.start < marker.span.end)
                .filter(|part| part.source.span.end <= marker.span.end)
                .map(|part| part.bounds)
                .reduce(union);
            if let Some(bounds) = matching {
                if used.insert(marker.name.clone()) {
                    parts.push(Part {
                        name: marker.name.clone(),
                        span: &marker.span,
                        bounds,
                    });
                }
            }
        }
    }

    for (index, region) in regions.iter().enumerate() {
        let mut add = |base: String| {
            let name = if used.insert(base.clone()) {
                base
            } else {
                let count = suffixes.entry(base.clone()).or_insert(1_u32);
                loop {
                    *count += 1;
                    let separator = if base.ends_with(|ch: char| ch.is_ascii_digit()) {
                        "_"
                    } else {
                        ""
                    };
                    let candidate = format!("{base}{separator}{count}");
                    if used.insert(candidate.clone()) {
                        break candidate;
                    }
                }
            };
            parts.push(Part {
                name,
                span: &region.source.span,
                bounds: region.bounds,
            });
        };
        add(format!("n{}", index + 1));
        match region.source.role {
            Some(SourceRole::Numerator) => add("num".into()),
            Some(SourceRole::Denominator) => add("den".into()),
            Some(SourceRole::Superscript { limit }) => {
                add("sup".into());
                if limit {
                    add("upper".into());
                }
            }
            Some(SourceRole::Subscript { limit }) => {
                add("sub".into());
                if limit {
                    add("lower".into());
                }
            }
            Some(SourceRole::Radicand) => add("radicand".into()),
            Some(SourceRole::RootIndex) => add("index".into()),
            Some(SourceRole::Cell { row, column }) => add(format!("r{row}c{column}")),
            None => (),
        }
    }
    if parts.len() > MAX_PARTS {
        return Err("Too many formula source regions".into());
    }
    Ok(parts)
}

fn union(a: [f64; 4], b: [f64; 4]) -> [f64; 4] {
    [
        a[0].min(b[0]),
        a[1].min(b[1]),
        a[2].max(b[2]),
        a[3].max(b[3]),
    ]
}
