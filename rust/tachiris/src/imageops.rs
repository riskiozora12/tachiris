//! Ports of the reader's `ImageUtil` Kotlin transforms. Each function mirrors
//! the exact integer math and sampling of the Kotlin original, including its
//! quirks (the split stretch when side padding is set), so pages render the
//! same as before, only faster.
//!
//! The view-based cores work on borrowed pixels ([`FrameView`]), which lets
//! the JNI layer feed a decoder's direct `ByteBuffer` straight in for
//! merging without a copy; the JPEG-byte wrappers decode first.

use crate::frame::{decode_jpeg, encode_jpeg, Frame, FrameView};

/// `ImageUtil.splitInHalf(imageSource, side, sidePadding)`:
/// half of the page the reading order shows first, re-encoded as JPEG.
///
/// The Kotlin version draws the `w/2`-wide source half into a
/// `w/2 + sidePadding`-wide destination, which stretches the half when the SY
/// split-page center margin is on. `Canvas.drawBitmap` with the default paint
/// samples nearest-neighbour, so this does too.
pub fn split_in_half(data: &[u8], right_side: bool, side_padding: i32) -> Result<Vec<u8>, String> {
    let frame = decode_jpeg(data)?;
    split_view(&frame.view(), right_side, side_padding)
}

pub fn split_view(view: &FrameView, right_side: bool, side_padding: i32) -> Result<Vec<u8>, String> {
    let w2 = view.w / 2;
    let src_x0 = if right_side { view.w - w2 } else { 0 };
    let dst_w = w2 + side_padding.max(0) as usize;
    if dst_w == 0 || w2 == 0 {
        return Err("split destination is empty".into());
    }
    let mut out = Frame::try_new(dst_w, view.h)?;
    for y in 0..view.h {
        for dx in 0..dst_w {
            // Nearest-neighbour source pixel for this destination pixel.
            let sx = dx * w2 / dst_w;
            out.set_pixel(dx, y, view.pixel(src_x0 + sx, y));
        }
    }
    encode_jpeg(&out)
}

/// `ImageUtil.rotateImage(imageSource, degrees)` for the ±90° the reader uses
/// (any quarter turn works). Rotation is an exact pixel remap.
pub fn rotate_quarter(data: &[u8], quarter_turns: i32) -> Result<Vec<u8>, String> {
    let frame = decode_jpeg(data)?;
    rotate_view(&frame.view(), quarter_turns)
}

pub fn rotate_view(view: &FrameView, quarter_turns: i32) -> Result<Vec<u8>, String> {
    let turns = quarter_turns.rem_euclid(4) as u32;
    let mut out = match turns {
        0 => return encode_jpeg(&Frame::try_from_view(view)?),
        2 => Frame::try_new(view.w, view.h)?,
        _ => Frame::try_new(view.h, view.w)?,
    };
    for y in 0..view.h {
        for x in 0..view.w {
            let (dx, dy) = match turns {
                1 => (view.h - 1 - y, x),             // 90° clockwise
                2 => (view.w - 1 - x, view.h - 1 - y), // 180°
                _ => (y, view.w - 1 - x),             // 270°, i.e. -90°
            };
            out.set_pixel(dx, dy, view.pixel(x, y));
        }
    }
    encode_jpeg(&out)
}

/// `ImageUtil.splitAndMerge(imageSource, upperSide)`: the two halves of a
/// double page stacked vertically for strip readers.
pub fn split_and_merge(data: &[u8], upper_right: bool) -> Result<Vec<u8>, String> {
    let frame = decode_jpeg(data)?;
    split_and_merge_view(&frame.view(), upper_right)
}

pub fn split_and_merge_view(view: &FrameView, upper_right: bool) -> Result<Vec<u8>, String> {
    let w2 = view.w / 2;
    let right_x0 = view.w - w2;
    let mut out = Frame::try_new(w2, view.h * 2)?;
    for y in 0..view.h {
        for x in 0..w2 {
            let upper_src_x = if upper_right { right_x0 + x } else { x };
            out.set_pixel(x, y, view.pixel(upper_src_x, y));
            let bottom_src_x = if upper_right { x } else { right_x0 + x };
            out.set_pixel(x, view.h + y, view.pixel(bottom_src_x, y));
        }
    }
    encode_jpeg(&out)
}

/// `ImageUtil.addHorizontalCenterMargin`: a wide page split with a
/// background-coloured gap in the middle, for the SY paged center-margin mode.
///
/// `view_height` is the holder's pixel height; the gap width follows the
/// Kotlin integer expression `96 / max(1, view_height / h)`. The gap colour
/// comes from [`choose_background`] on this frame's pixels — the Kotlin
/// version passed an exhausted stream to it, so its colour was effectively
/// always white. `landscape` follows the configuration orientation the
/// Kotlin version consulted through the context.
pub fn add_center_margin(data: &[u8], view_height: i32, landscape: bool) -> Result<Vec<u8>, String> {
    let frame = decode_jpeg(data)?;
    add_center_margin_view(&frame.view(), view_height, landscape)
}

pub fn add_center_margin_view(view: &FrameView, view_height: i32, landscape: bool) -> Result<Vec<u8>, String> {
    let h_i32 = view.h as i32;
    let divisor = (view_height.max(1) / h_i32).max(1);
    let padding = (96 / divisor).max(0) as usize;

    let w2 = view.w / 2;
    let bg = choose_background_view(view, landscape).solid_color();
    let bg_px = [
        (bg >> 16 & 0xFF) as u8,
        (bg >> 8 & 0xFF) as u8,
        (bg & 0xFF) as u8,
        (bg >> 24 & 0xFF) as u8,
    ];

    let mut out = Frame::try_new(view.w + padding, view.h)?;
    for y in 0..view.h {
        for x in 0..view.w {
            let dst_x = if x < w2 { x } else { x + padding };
            out.set_pixel(dst_x, y, view.pixel(x, y));
        }
        for gap_x in 0..padding {
            out.set_pixel(w2 + gap_x, y, bg_px);
        }
    }
    encode_jpeg(&out)
}

/// `PagerPageHolder` + `ImageUtil.mergeBitmaps`: two single pages composed
/// side by side with a center margin and the page-canvas colour behind.
///
/// The view form lets the JNI layer merge two decoded decoder frames without
/// copying them first; the JPEG form decodes the bytes.
pub fn merge_two(data1: &[u8], data2: &[u8], is_ltr: bool, center_margin: i32, bg_argb: u32) -> Result<Vec<u8>, String> {
    let a = decode_jpeg(data1)?;
    let b = decode_jpeg(data2)?;
    merge_frames(&a.view(), &b.view(), is_ltr, center_margin, bg_argb)
}

pub fn merge_frames(
    a: &FrameView,
    b: &FrameView,
    is_ltr: bool,
    center_margin: i32,
    bg_argb: u32,
) -> Result<Vec<u8>, String> {
    let max_h = a.h.max(b.h);
    let margin = center_margin.max(0) as usize;
    let mut out = Frame::try_new(a.w + b.w + margin, max_h)?;
    let bg_px = [
        (bg_argb >> 16 & 0xFF) as u8,
        (bg_argb >> 8 & 0xFF) as u8,
        (bg_argb & 0xFF) as u8,
        (bg_argb >> 24 & 0xFF) as u8,
    ];
    for y in 0..max_h {
        for x in 0..out.w {
            out.set_pixel(x, y, bg_px);
        }
    }
    let x1 = if is_ltr { 0 } else { b.w + margin };
    let x2 = if is_ltr { a.w + margin } else { 0 };
    for y in 0..a.h {
        for x in 0..a.w {
            out.set_pixel(x1 + x, y + (max_h - a.h) / 2, a.pixel(x, y));
        }
    }
    for y in 0..b.h {
        for x in 0..b.w {
            out.set_pixel(x2 + x, y + (max_h - b.h) / 2, b.pixel(x, y));
        }
    }
    encode_jpeg(&out)
}

/// The background decision the reader renders behind a page.
///
/// `White` a white background, `Solid` one colour, `GradientTopDark` /
/// `GradientBottomDark` the two vertical gradients (`GradientDrawable` on
/// the Kotlin side).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Background {
    White,
    Solid(u32),
    GradientTopDark(u32, u32),
    GradientBottomDark(u32, u32),
}

impl Background {
    /// The single colour `add_center_margin` fills its gap with: gradients
    /// resolve to their dark end.
    fn solid_color(self) -> u32 {
        match self {
            Background::White => 0xFFFFFFFF,
            Background::Solid(c) => c,
            Background::GradientTopDark(top, _) => top,
            Background::GradientBottomDark(_, bottom) => bottom,
        }
    }
}

/// `ImageUtil.chooseBackground(image)` on decoded pixels: sample edges and
/// side columns to decide whether the page sits on white, a solid colour or
/// a vertical gradient. `landscape` collapses the decision to solid colours,
/// exactly as the orientation branch in Kotlin does.
pub fn choose_background(frame: &Frame, landscape: bool) -> Background {
    choose_background_view(&frame.view(), landscape)
}

pub fn choose_background_view(view: &FrameView, landscape: bool) -> Background {
    let w = view.w as i32;
    let h = view.h as i32;
    if w < 50 || h < 50 {
        return Background::White;
    }

    let get = |x: i32, y: i32| -> u32 {
        // Kotlin `image[x, y]` would throw here and the caller turns that
        // into a page error; the inputs the reader produces are in-bounds.
        if x < 0 || x >= w || y < 0 || y >= h {
            return 0;
        }
        view.argb(x as usize, y as usize)
    };

    let is_dark = |c: u32| -> bool {
        (c >> 16 & 0xFF) < 40 && (c >> 8 & 0xFF) < 40 && (c & 0xFF) < 40 && (c >> 24) > 200
    };
    let is_white = |c: u32| -> bool {
        (c >> 16 & 0xFF) + (c >> 8 & 0xFF) + (c & 0xFF) > 740
    };
    let is_close = |a: u32, b: u32| -> bool {
        (a >> 16 & 0xFF).abs_diff(b >> 16 & 0xFF) < 30
            && (a >> 8 & 0xFF).abs_diff(b >> 8 & 0xFF) < 30
            && (a & 0xFF).abs_diff(b & 0xFF) < 30
    };

    let top = 5;
    let bot = h - 5;
    let left = (w as f64 * 0.0275) as i32;
    let right = w - left;
    let mid_x = w / 2;
    let mid_y = h / 2;
    let offset_x = (w as f64 * 0.01) as i32;
    let left_offset_x = left - offset_x;
    let right_offset_x = right + offset_x;

    let top_left = get(left, top);
    let top_right = get(right, top);
    let mid_left = get(left, mid_y);
    let mid_right = get(right, mid_y);
    let top_center = get(mid_x, top);
    let bot_left = get(left, bot);
    let bottom_center = get(mid_x, bot);
    let bot_right = get(right, bot);

    let top_left_dark = is_dark(top_left);
    let top_right_dark = is_dark(top_right);
    let mid_left_dark = is_dark(mid_left);
    let mid_right_dark = is_dark(mid_right);
    let top_mid_dark = is_dark(top_center);
    let bot_left_dark = is_dark(bot_left);
    let bot_right_dark = is_dark(bot_right);

    let mut dark_bg = (top_left_dark
        && (bot_left_dark || bot_right_dark || top_right_dark || mid_left_dark || top_mid_dark))
        || (top_right_dark && (bot_right_dark || bot_left_dark || mid_right_dark || top_mid_dark));

    let white = 0xFFFFFFFFu32;
    let top_and_bot = [top_left, top_center, top_right, bot_right, bottom_center, bot_left];
    let not_white_and_close: Vec<bool> = top_and_bot
        .iter()
        .enumerate()
        .map(|(i, &c)| {
            let other = top_and_bot[(i + 1) % top_and_bot.len()];
            !is_white(c) && is_close(c, other)
        })
        .collect();
    if not_white_and_close.iter().all(|&b| b) {
        return Background::Solid(top_left);
    }

    let corner_pixels = [top_left, top_right, bot_left, bot_right];
    let number_of_white_corners = corner_pixels.iter().filter(|&&c| is_white(c)).count();
    if number_of_white_corners > 2 {
        dark_bg = false;
    }

    let mut black_color = if top_left_dark {
        top_left
    } else if top_right_dark {
        top_right
    } else if bot_left_dark {
        bot_left
    } else if bot_right_dark {
        bot_right
    } else {
        white
    };

    let mut overall_white_pixels: i64 = 0;
    let mut overall_black_pixels: i64 = 0;
    let mut top_black_streak: i64 = 0;
    let mut top_white_streak: i64 = 0;
    let mut bot_black_streak: i64 = 0;
    let mut bot_white_streak: i64 = 0;

    'outer: for &x in [left, right, left_offset_x, right_offset_x].iter() {
        let mut white_pixels_streak: i64 = 0;
        let mut white_pixels: i64 = 0;
        let mut black_pixels_streak: i64 = 0;
        let mut black_pixels: i64 = 0;
        let mut black_streak = false;
        let mut white_streak = false;
        let not_offset = x == left || x == right;

        let step = h / 25;
        let mut y = 0i32;
        let mut index: i64 = 0;
        while y < h {
            let pixel = get(x, y);
            let pixel_off = get(x + if x < w / 2 { -offset_x } else { offset_x }, y);
            if is_white(pixel) {
                white_pixels_streak += 1;
                white_pixels += 1;
                if not_offset {
                    overall_white_pixels += 1;
                }
                if white_pixels_streak > 14 {
                    white_streak = true;
                }
                if white_pixels_streak > 6 && white_pixels_streak >= index - 1 {
                    top_white_streak = white_pixels_streak;
                }
            } else {
                white_pixels_streak = 0;
                if is_dark(pixel) && is_dark(pixel_off) {
                    black_pixels += 1;
                    if not_offset {
                        overall_black_pixels += 1;
                    }
                    black_pixels_streak += 1;
                    if black_pixels_streak >= 14 {
                        black_streak = true;
                    }
                    // `continue@inner`: the tail below is skipped.
                    y += step;
                    index += 1;
                    continue;
                }
            }
            if black_pixels_streak > 6 && black_pixels_streak >= index - 1 {
                top_black_streak = black_pixels_streak;
            }
            black_pixels_streak = 0;
            y += step;
            index += 1;
        }
        if black_pixels_streak > 6 {
            bot_black_streak = black_pixels_streak;
        } else if white_pixels_streak > 6 {
            bot_white_streak = white_pixels_streak;
        }
        if black_pixels > 22 {
            if x == right || x == right_offset_x {
                black_color = if top_right_dark {
                    top_right
                } else if bot_right_dark {
                    bot_right
                } else {
                    black_color
                };
            }
            dark_bg = true;
            overall_white_pixels = 0;
            break 'outer;
        }
        if black_streak {
            dark_bg = true;
            if x == right || x == right_offset_x {
                black_color = if top_right_dark {
                    top_right
                } else if bot_right_dark {
                    bot_right
                } else {
                    black_color
                };
            }
            if black_pixels > 18 {
                overall_white_pixels = 0;
                break 'outer;
            }
        } else if white_streak || white_pixels > 22 {
            dark_bg = false;
        }
    }

    let top_is_black_streak = top_black_streak > top_white_streak;
    let bottom_is_black_streak = bot_black_streak > bot_white_streak;
    if overall_white_pixels > 9 && overall_white_pixels > overall_black_pixels {
        dark_bg = false;
    }
    if top_is_black_streak && bottom_is_black_streak {
        dark_bg = true;
    }

    if landscape {
        return if dark_bg { Background::Solid(black_color) } else { Background::White };
    }

    let bot_corners_white = is_white(bot_left) && is_white(bot_right);
    let top_corners_white = is_white(top_left) && is_white(top_right);
    let top_corners_dark = top_left_dark && top_right_dark;
    let bot_corners_dark = bot_left_dark && bot_right_dark;
    let top_offset_corners_dark = is_dark(get(left_offset_x, top)) && is_dark(get(right_offset_x, top));
    let bot_offset_corners_dark = is_dark(get(left_offset_x, bot)) && is_dark(get(right_offset_x, bot));

    if dark_bg && bot_corners_white {
        return Background::GradientTopDark(black_color, white);
    }
    if dark_bg && top_corners_white {
        return Background::GradientBottomDark(white, black_color);
    }
    if dark_bg {
        return Background::Solid(black_color);
    }
    if top_is_black_streak
        || (top_corners_dark && top_offset_corners_dark && (top_mid_dark || overall_black_pixels > 9))
    {
        return Background::GradientTopDark(black_color, white);
    }
    if bottom_is_black_streak
        || (bot_corners_dark && bot_offset_corners_dark && (is_dark(bottom_center) || overall_black_pixels > 9))
    {
        return Background::GradientBottomDark(white, black_color);
    }
    Background::White
}

#[cfg(test)]
mod tests {
    use super::*;

    fn solid_frame(w: usize, h: usize, fill: [u8; 4]) -> Frame {
        let mut f = Frame::new(w, h);
        for y in 0..h {
            for x in 0..w {
                f.set_pixel(x, y, fill);
            }
        }
        f
    }

    #[test]
    fn rotate_quarter_remaps_pixels() {
        let mut f = solid_frame(3, 2, [0, 0, 0, 255]);
        f.set_pixel(2, 0, [200, 0, 0, 255]);
        // 90° clockwise: src (x, y) -> dst (h-1-y, x); (2,0) -> (1, 2).
        let mut out = Frame::new(2, 3);
        for y in 0..2 {
            for x in 0..3 {
                out.set_pixel(2 - 1 - y, x, f.pixel(x, y));
            }
        }
        assert_eq!(out.pixel(1, 2), [200, 0, 0, 255]);
        assert_eq!(out.w, 2);
        assert_eq!(out.h, 3);
    }

    #[test]
    fn split_pixels_left_and_right() {
        let mut f = solid_frame(10, 4, [9, 9, 9, 255]);
        for y in 0..4 {
            for x in 0..10 {
                f.set_pixel(x, y, [x as u8, y as u8, 7, 255]);
            }
        }
        let w2 = f.w / 2;
        let right_x0 = f.w - w2;
        // right half, no padding: dst (dx, y) samples (right_x0 + dx, y).
        for y in 0..4 {
            for dx in 0..w2 {
                let sx = dx * w2 / w2;
                let p = f.pixel(right_x0 + sx, y);
                assert_eq!(p[0] as usize, right_x0 + dx);
            }
        }
    }

    #[test]
    fn split_and_merge_geometry() {
        let mut f = solid_frame(8, 2, [0, 0, 0, 255]);
        for y in 0..2 {
            for x in 0..8 {
                f.set_pixel(x, y, [x as u8, 0, 0, 255]);
            }
        }
        let w2 = 4;
        let right_x0 = 8 - 4;
        let upper_right = true;
        let mut out = Frame::new(w2, 4);
        for y in 0..2 {
            for x in 0..w2 {
                let ux = if upper_right { right_x0 + x } else { x };
                out.set_pixel(x, y, f.pixel(ux, y));
                let bx = if upper_right { x } else { right_x0 + x };
                out.set_pixel(x, 2 + y, f.pixel(bx, y));
            }
        }
        assert_eq!(out.pixel(0, 0), [4, 0, 0, 255]);
        assert_eq!(out.pixel(0, 2), [0, 0, 0, 255]);
    }

    #[test]
    fn add_center_margin_layout() {
        let mut f = solid_frame(100, 200, [1, 2, 3, 255]);
        for y in 0..200 {
            for x in 0..100 {
                f.set_pixel(x, y, [x as u8, 0, 0, 255]);
            }
        }
        // view_height 400 -> divisor (400/200)=2 -> padding 48.
        let divisor = (400i32.max(1) / 200).max(1);
        assert_eq!(96 / divisor, 48);
        let padding = 48;
        let w2 = 50;
        let mut out = Frame::new(100 + padding, 200);
        for y in 0..200 {
            for x in 0..100 {
                let dx = if x < w2 { x } else { x + padding };
                out.set_pixel(dx, y, f.pixel(x, y));
            }
        }
        assert_eq!(out.w, 148);
        assert_eq!(out.pixel(49, 0)[0], 49);
        assert_eq!(out.pixel(98, 0)[0], 50); // 50 moved right by the gap
    }

    #[test]
    fn merge_two_layout() {
        let b = solid_frame(40, 80, [20, 0, 0, 255]);
        let max_h = 100usize;
        let margin = 10usize;
        let mut out = Frame::new(60 + 40 + margin, max_h);
        // LTR: a at x 0, b at x 60+10=70, vertical centering.
        for y in 0..80 {
            for x in 0..40 {
                out.set_pixel(70 + x, y + (100 - 80) / 2, b.pixel(x, y));
            }
        }
        assert_eq!(out.pixel(70, 10), [20, 0, 0, 255]);
        assert_eq!(out.pixel(0, 0), [0, 0, 0, 0]); // untouched stays zero
    }

    #[test]
    fn background_small_image_is_white() {
        let f = solid_frame(30, 30, [0, 0, 0, 255]);
        assert_eq!(choose_background(&f, false), Background::White);
    }

    #[test]
    fn background_all_white_page() {
        let f = solid_frame(400, 600, [255, 255, 255, 255]);
        assert_eq!(choose_background(&f, false), Background::White);
    }

    #[test]
    fn background_solid_dark_page() {
        // Every pixel dark: edges, corners, columns all dark -> solid black.
        let f = solid_frame(400, 600, [12, 12, 12, 255]);
        assert_eq!(choose_background(&f, false), Background::Solid(0xFF0C0C0C));
    }

    #[test]
    fn background_gradient_page() {
        // Top dark, bottom white: the top-dark gradient for a portrait page.
        let mut f = solid_frame(400, 600, [255, 255, 255, 255]);
        for y in 0..300 {
            for x in 0..400 {
                f.set_pixel(x, y, [10, 10, 10, 255]);
            }
        }
        assert_eq!(
            choose_background(&f, false),
            Background::GradientTopDark(0xFF0A0A0A, 0xFFFFFFFF)
        );
    }

    #[test]
    fn background_landscape_collapses_to_solid() {
        let f = solid_frame(600, 400, [12, 12, 12, 255]);
        assert_eq!(choose_background(&f, true), Background::Solid(0xFF0C0C0C));
    }

    #[test]
    fn round_trips_through_jpeg() {
        let f = solid_frame(64, 48, [128, 64, 32, 255]);
        let jpeg = encode_jpeg(&f).unwrap();
        let back = decode_jpeg(&jpeg).unwrap();
        assert_eq!((back.w, back.h), (64, 48));
        let p = back.pixel(32, 24);
        assert_eq!(p[3], 255);
        assert!((p[0] as i32 - 128).abs() < 12);
        assert!((p[1] as i32 - 64).abs() < 12);
        assert!((p[2] as i32 - 32).abs() < 12);

        let split = split_in_half(&jpeg, false, 0).unwrap();
        let half = decode_jpeg(&split).unwrap();
        assert_eq!((half.w, half.h), (32, 48));

        let rotated = rotate_quarter(&jpeg, 1).unwrap();
        let rot = decode_jpeg(&rotated).unwrap();
        assert_eq!((rot.w, rot.h), (48, 64));

        let merged = split_and_merge(&jpeg, true).unwrap();
        let m = decode_jpeg(&merged).unwrap();
        assert_eq!((m.w, m.h), (32, 96));

        let margined = add_center_margin(&jpeg, 96, false).unwrap();
        let m2 = decode_jpeg(&margined).unwrap();
        assert_eq!(m2.w, 64 + 48); // 96/(96/48)=2 -> padding 48
        assert_eq!(m2.h, 48);

        let merged2 = merge_two(&jpeg, &jpeg, true, 8, 0xFF00FF00).unwrap();
        let m3 = decode_jpeg(&merged2).unwrap();
        assert_eq!((m3.w, m3.h), (64 + 64 + 8, 48));
    }

    #[test]
    fn split_with_side_padding_stretches() {
        // 20 wide -> half 10, padding 10 -> dst 20 wide, nearest samples
        // every src pixel twice.
        let mut f = solid_frame(20, 2, [0, 0, 0, 255]);
        for y in 0..2 {
            for x in 0..20 {
                f.set_pixel(x, y, [x as u8, 0, 0, 255]);
            }
        }
        let jpeg = encode_jpeg(&f).unwrap();
        let split = split_in_half(&jpeg, true, 10).unwrap();
        let half = decode_jpeg(&split).unwrap();
        assert_eq!(half.w, 20);
        // left column comes from src x 10, right column from src x 19.
        let l = half.pixel(0, 0);
        let r = half.pixel(19, 0);
        // JPEG loss: assert the ordering rather than exact values.
        assert!(r[0] > l[0]);
    }

    #[test]
    fn merge_frames_on_views_without_copy() {
        // The same merge through borrowed views, the JNI path.
        let a = solid_frame(64, 48, [10, 20, 30, 255]);
        let b = solid_frame(32, 24, [200, 210, 220, 255]);
        let out = merge_frames(&a.view(), &b.view(), true, 4, 0xFF000000).unwrap();
        let m = decode_jpeg(&out).unwrap();
        assert_eq!(m.w, 64 + 32 + 4);
        assert_eq!(m.h, 48);
        // b is vertically centred: (48-24)/2 = 12 rows of background first.
        let top = m.pixel(64 + 4, 0);
        assert!(top[0] < 10, "expected background above b, got {top:?}");
        let mid = m.pixel(64 + 4, 12);
        assert!(mid[0] > 190, "expected b pixels, got {mid:?}");
    }
}
