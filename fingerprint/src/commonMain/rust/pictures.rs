//! Compares covers. Deezer encodes a cover again now and then, so the one saved earlier has other bytes.

use zune_jpeg::JpegDecoder;

/// Encoding a picture again changes a value by up to 5 of 255 on average; another picture differs by more than 16.
const MAX_MEAN_DIFFERENCE: u64 = 5;

/// Whether `a` and `b` are the same picture in the same size. Only for JPEG, as Deezer sends it.
#[uniffi::export]
pub fn is_same_picture(a: Vec<u8>, b: Vec<u8>) -> bool {
    if a == b {
        return true;
    }
    let (Some(a), Some(b)) = (pixels(&a), pixels(&b)) else {
        return false;
    };
    // Gray pictures have one value per pixel
    if a.0 != b.0 || a.1.len() != b.1.len() {
        return false;
    }
    let difference: u64 = a.1.iter().zip(&b.1).map(|(x, y)| x.abs_diff(*y) as u64).sum();
    difference <= MAX_MEAN_DIFFERENCE * a.1.len() as u64
}

/// The size of the picture and its colors.
fn pixels(jpeg: &[u8]) -> Option<((usize, usize), Vec<u8>)> {
    let mut decoder = JpegDecoder::new(std::io::Cursor::new(jpeg));
    let pixels = decoder.decode().ok()?;
    Some((decoder.dimensions()?, pixels))
}
