//! The tags of Opus files (`.opus`, or Opus in `.ogg`): jaudiotagger, which does all other formats, can't read them.

use lofty::config::{ParseOptions, WriteOptions};
use lofty::file::AudioFile;
use lofty::ogg::tag::VorbisComments;
use lofty::ogg::{OggPictureStorage, OpusFile};
use lofty::picture::{Picture, PictureInformation, PictureType};
use lofty::tag::TagExt;
use ogg_pager::Page;
use std::error::Error;
use std::fs::File;
use std::io::BufReader;
use std::path::Path;

const DAMAGED: &str = "The file is damaged, its tags can't be changed safely";

#[derive(uniffi::Record)]
pub struct OpusTags {
    /// Empty when the file doesn't have it, like the others
    pub title: String,
    pub artist: String,
    pub album: String,
    pub lyrics: String,
    pub duration_seconds: u32,
}

/// The tags of the file at `path`, or None when it isn't Opus or can't be read.
#[uniffi::export]
pub fn opus_tags(path: String) -> Option<OpusTags> {
    let file = read(Path::new(&path), ParseOptions::new().read_cover_art(false))?;
    let tags = file.vorbis_comments();
    let value = |key: &str| tags.get(key).unwrap_or_default().to_string();
    Some(OpusTags {
        title: value("TITLE"),
        artist: value("ARTIST"),
        album: value("ALBUM"),
        lyrics: value("LYRICS"),
        duration_seconds: file.properties().duration().as_secs() as u32,
    })
}

/// The first picture in the Opus file at `path`, as it was put in.
#[uniffi::export]
pub fn opus_artwork(path: String) -> Option<Vec<u8>> {
    let file = read(Path::new(&path), ParseOptions::new().read_properties(false))?;
    let picture = file.vorbis_comments().pictures().first()?;
    Some(picture.0.data().to_vec())
}

/// Writes the tags into the Opus file at `path` and keeps its other ones; `artwork` replaces its pictures, an empty one
/// takes them out. Gives what went wrong, or None; the file is then as it was.
#[uniffi::export]
pub fn save_opus_tags(path: String, title: String, artist: String, album: String, artwork: Option<Vec<u8>>) -> Option<String> {
    save(Path::new(&path), [("TITLE", title), ("ARTIST", artist), ("ALBUM", album)], artwork)
        .err()
        .map(|it| it.to_string())
}

fn read(path: &Path, options: ParseOptions) -> Option<OpusFile> {
    OpusFile::read_from(&mut BufReader::new(File::open(path).ok()?), options).ok()
}

fn save(path: &Path, values: [(&str, String); 3], artwork: Option<Vec<u8>>) -> Result<(), Box<dyn Error>> {
    let mut file = read(path, ParseOptions::new().read_properties(false)).ok_or("Not a readable Opus file")?;
    let tags: &mut VorbisComments = file.vorbis_comments_mut();
    for (key, value) in values {
        tags.insert(key.to_string(), value);
    }
    if artwork.is_some() {
        tags.remove_pictures();
    }
    if let Some(artwork) = artwork.filter(|it| !it.is_empty()) {
        // A kind lofty doesn't know, like WebP, is written without its type and size
        let mut picture = Picture::from_reader(&mut &artwork[..]).unwrap_or_else(|_| Picture::unchecked(artwork).build());
        picture.set_pic_type(PictureType::CoverFront);
        let information = PictureInformation::from_picture(&picture).unwrap_or_default();
        tags.insert_picture(picture, Some(information))?;
    }
    // Written aside: broken off halfway, the song is still whole. The scan leaves out "Name.part.opus"
    let part = path.with_extension(format!("part.{}", path.extension().unwrap_or_default().to_string_lossy()));
    let result = write(path, &part, tags);
    if result.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    result
}

fn write(path: &Path, part: &Path, tags: &VorbisComments) -> Result<(), Box<dyn Error>> {
    check_whole(path)?;
    std::fs::copy(path, part)?;
    tags.save_to_path(part, WriteOptions::new().preferred_padding(0))?;
    std::fs::rename(part, path)?;
    Ok(())
}

/// Fails for a damaged file: lofty would cut off what follows a broken page, and give damaged sound a right checksum,
/// so that players no longer skip it.
fn check_whole(path: &Path) -> Result<(), Box<dyn Error>> {
    let length = std::fs::metadata(path)?.len();
    let mut file = BufReader::new(File::open(path)?);
    let mut end = 0;
    while end < length {
        let mut page = Page::read(&mut file).map_err(|_| DAMAGED)?;
        let checksum = page.header().checksum();
        page.gen_crc();
        if page.header().checksum() != checksum {
            return Err(DAMAGED.into());
        }
        end = page.end;
    }
    Ok(())
}
