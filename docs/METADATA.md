# File metadata (8.1.8, 2026-10-26)

The user asked for one local sanitizer that removes what a file says about its author before it reaches a model or leaves
FlaK: fail closed, on copies, safe for memory, checked again by an independent reader, and honest about every limit.
Settings → Конфіденційність → Метадані файлів.

## Owner

`domain/privacy` is the one owner of «what does this file say about its author, and take it out».

| Piece | Role |
|---|---|
| `MetadataSanitizer` | Detects the format from the bytes (the name only separates text and Office packages). Cleans a copy and verifies it. `cleanBytes` works in memory up to 64 MB. `cleanFile` copies MP4/MOV/HEIF/WebM to the target and cleans it there in place, so a long video never sits in memory. |
| `MetadataVerifier` | An independent reader per format. A cleaned file with residue is `VERIFY_FAILED`, never handed on. |
| `MetadataNotRemoved` | The only failure. Reasons: `UNSUPPORTED`, `MALFORMED`, `SIGNED`, `ENCRYPTED`, `TOO_LARGE`, `VERIFY_FAILED`. On failure the target copy is overwritten with zeros and deleted. |
| `MetadataPolicy` | The six switches. Read on every file, synced from Preferences in `LumaApplication`. Until they are read, everything is cleaned. |
| `ExportGate` | Every share and «Зберегти як…» goes through it. A file that cannot be cleaned is asked about (`MetadataExportHost`); only «Поділитися без очищення» sends the original. |

## Channels

| Channel | What happens |
|---|---|
| Photo to a model (`ImageInput.prepare`, attachments and character references) | JPEG, PNG and WebP within limits go as cleaned bytes with their pixels untouched. Anything else, or anything that cannot be cleaned, is re-encoded, which writes no metadata. The EXIF turn is applied to the pixels (before 8.1.8 a re-encoded portrait photo lost its rotation). |
| Video to a model (`VideoInput.dataUrl`) | Cleaned bytes. A video that cannot be cleaned is not sent: `ErrorKind.MetadataNotRemoved` → `FailureCategory.METADATA_NOT_REMOVED`, which is LOCAL and tells the user which switch sends it as it is. Frames for a model without video input are re-encoded JPEGs. |
| Document to a model | Only its extracted text goes (`OfficeDocumentParser`: body parts, never `docProps`). Nothing to clean. |
| Share sheet (`shareFile`, `shareImageFile`) | A cleaned copy in `cache/exports/clean/<uuid>/<name>`. Copies left by an earlier process are wiped at start. |
| «Зберегти як…» (generated files, chat export) | Cleaned bytes are written. If the user declines to save a file that cannot be cleaned, the empty document the picker made is deleted. |
| Not covered on purpose | A backup ZIP (it must restore exactly), a gallery save of a generated photo (it is stored and saved exactly as the provider sent it), FlaK's own files and the user's originals (never changed). |

## Formats

| Format | Removed | Kept |
|---|---|---|
| JPEG | APPn (EXIF, XMP, IPTC/Photoshop, maker blocks), COM, JFIF thumbnail, C2PA (APP11), data after EOI | ICC (APP2), Adobe APP14, orientation (a minimal EXIF holding only it), scan data byte for byte |
| PNG | tEXt/zTXt/iTXt, eXIf (rewritten with orientation only), tIME, unknown ancillary chunks | IHDR/PLTE/IDAT/IEND, iCCP, sRGB, gAMA, cHRM, pHYs, tRNS, animation. An unknown critical chunk is `UNSUPPORTED` |
| WebP | EXIF/XMP chunks (orientation EXIF kept), VP8X flags and RIFF size fixed | ICCP, ANIM/ANMF, picture chunks |
| GIF | comment and application extensions | NETSCAPE2.0/ANIMEXTS1.0 looping, ICC |
| HEIC/HEIF/AVIF | Exif and XMP items zeroed where `iloc` puts them, top-level `uuid`/`udta` | picture items, `irot`/`imir`, every offset |
| SVG | `<metadata>` (RDF), comments, `sodipodi:namedview`, Inkscape/Sodipodi file names, export paths and version | the drawing |
| MP4/MOV/M4A/3GP | `udta`/`meta`/`uuid` (location ©xyz, author, title, Apple keys), mvhd/tkhd/mdhd times, sample-entry vendor and compressor name, timed-metadata tracks (GPMF, CAMM, `mebx`, `rtmd`: samples zeroed in `mdat`), `free`/`skip` payloads, trailing data | every stream, every offset, timing. Metadata tracks in a fragmented file are `UNSUPPORTED` |
| WebM/MKV | Info (DateUTC, MuxingApp, WritingApp, Title, UIDs, file names), Tags, Attachments become Void elements of the same length | tracks, clusters, cues. A cluster of unknown size is `UNSUPPORTED` |
| MP3 | ID3v2, ID3v1, TAG+, Lyrics3, APEv2 | frames |
| WAV | LIST/INFO, bext, iXML, id3 and the rest | fmt, data, fact, cue, smpl, inst, plst. RF64 is `UNSUPPORTED` |
| DOCX/XLSX/PPTX (+ macro and template kinds) | core/app/custom properties (minimal versions), author and initials of comments, revisions and threaded comments («Author», «A»), person/userId/providerId, w:rsid*, docVars, docId, presenceInfo, absPath, attachedTemplate, local paths in `.rels` (only the base name stays), embedded pictures cleaned like any picture, entry times (1980-01-01) | text, comments, tracked changes, formatting, every part. OLE objects make the result partial |
| ODT/ODS/ODP | meta.xml and settings.xml (minimal), dc:creator/dc:date/initials in content, officeooo:rsid, embedded pictures | text, comments, `mimetype` first and stored |
| PDF | Info entries (blanked to spaces, including strings they reference), `/ID`, XMP streams (a minimal XMP; Flate streams deflated again in the same space), object streams, annotation authors and dates, PieceInfo, EXIF/XMP/IPTC/comments inside DCT pictures | every object at its offset (same length, the xref stays valid), page content. `/Encrypt` is `ENCRYPTED`. `/ByteRange` or DocTimeStamp is `SIGNED`. Embedded files make the result partial |
| RTF | `\info` group | text |
| Not cleaned (`UNSUPPORTED`, the user decides) | DOC/XLS/PPT (CFB; `ENCRYPTED` when encrypted), TIFF/RAW, AVI, a plain ZIP, RF64, anything unknown | — |

Signed documents get their own policy: they are never changed (`SIGNED`), because cleaning would break the signature.

## Limits

- An encoder's notes inside the media data stay: x264 options in an H.264 SEI, Lavc in an AAC fill element. Removing them means
  rewriting the stream.
- On flash storage, overwriting a temporary copy with zeros does not reach blocks the controller has already moved. FlaK
  removes the copy from the file system and from any later read; that is what an app can promise.
- Reports live only in memory: the last 20 of this process, shown in Settings. No file name outlives the process.

## Tests

- `MetadataSanitizerTest` runs on real files (`app/src/test/resources/fixtures/metadata/`, made with sips, ffmpeg and
  LibreOffice): Pixel 10 make/model, a serial, GPS for Kyiv, «Ivan Petrenko», «Olena Koval», dates and a custom field.
  - No private string is left in Latin-1, UTF-8 or UTF-16.
  - The same pixels: ImageIO, every 7th pixel.
  - The same `mdat` and the same xref.
  - The text stays.
  - Fail closed: signed, encrypted, truncated, TIFF, CFB and AVI.
  - The user's video is unchanged and no copy is left behind.
- `MetadataWiringTest` (Robolectric):
  - a photo and a video to a model, cleaned and as they are with the switch off;
  - the failure category;
  - the share copy;
  - the question for an uncleanable file (both answers);
  - the settings group, with screenshots in `app/build/screens/metadata_*.png`.
- External check (2026-10-26):
  - `ffprobe` shows no format or stream tags, and `ffmpeg -f null` decodes every cleaned video and audio without an error;
  - `sips` reads every picture at its size with sRGB;
  - LibreOffice converts every cleaned DOCX/XLSX/PPTX/ODT/ODS/ODP to PDF, with the text and comments in place;
  - a scan of every ZIP part and inflated PDF stream finds none of the private strings.
