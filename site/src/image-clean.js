// Removes the hidden data a photo can carry before a Nova report stores or emails it (src/report.js):
// the Exif block (with the GPS position where the photo was taken, the phone model, the time), XMP,
// comments, text chunks, embedded thumbnails and anything added after the picture's end (embedded extra
// images, or another file glued to the end of the picture). Only what's needed to show the picture is kept,
// from a list of known parts: anything this file doesn't know is dropped, not passed on.
//
//   JPEG: keeps SOI, the frame, table and scan segments (JPEG_KEEP), an APP2 ICC_PROFILE (colours), the
//         plain JFIF header (without its thumbnail), the plain APP14 (Adobe colour transform) and EOI. The
//         Exif block is replaced by one that holds only the picture's Orientation (which way up it is),
//         when it has one. Drops XMP, JFXX, other APPn segments, COM, reserved segments, and everything after EOI.
//   PNG:  keeps the four chunks every PNG is made of and a short list of ancillary ones that only describe
//         how to draw the picture (PNG_KEEP). Drops eXIf, tEXt, iTXt, zTXt, tIME and any other chunk, and
//         everything after IEND.
//   WebP: keeps the picture's own chunks (WEBP_KEEP, inside animation frames too). Drops EXIF, XMP (and
//         clears their flags in VP8X) and any other chunk, and anything after the RIFF.
//
// stripImage(bytes, type) returns new bytes, or null when the file isn't a well-formed picture of that
// type (the report then refuses it), or has far more parts than any real picture (MAX_JPEG_PARTS and so on:
// a file of nothing but empty parts would take many times its size in memory). Plain JS, no dependencies.
// Tested by tools/report.test.mjs.

const PNG_SIG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
// Every PNG's own chunks, and the ancillary ones kept: colour, transparency, pixel size, and APNG animation frames.
const PNG_KEEP = new Set(["IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs", "acTL", "fcTL", "fdAT"]);
const WEBP_KEEP = new Set(["VP8 ", "VP8L", "VP8X", "ALPH", "ANIM", "ANMF", "ICCP"]);
// SOF0 to SOF15 with DHT and DAC, SOS, DQT, DNL, DRI, DHP and EXP: what a decoder reads.
const JPEG_KEEP = (marker) => marker >= 0xc0 && marker <= 0xdf && marker !== 0xc8;

const MAX_JPEG_PARTS = 5000;
const MAX_WEBP_PARTS = 5000;
const MAX_PNG_PARTS = 20000;

const ascii = (b, from, to) => String.fromCharCode(...b.subarray(from, to));

function concat(parts) {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.byteLength, 0));
  let at = 0;
  for (const p of parts) { out.set(p, at); at += p.byteLength; }
  return out;
}

/** The Orientation (1 to 8) in an Exif APP1 segment's payload ("Exif\0\0" and a TIFF block), or 0. */
function exifOrientation(p) {
  if (p.length < 20 || ascii(p, 0, 6) !== "Exif\0\0") return 0;
  const t = p.subarray(6);
  const order = ascii(t, 0, 2);
  if (order !== "II" && order !== "MM") return 0;
  const view = new DataView(t.buffer, t.byteOffset, t.byteLength);
  const le = order === "II";
  if (view.getUint16(2, le) !== 42) return 0;
  const ifd = view.getUint32(4, le);
  if (ifd < 8 || ifd + 2 > t.length) return 0;
  const count = view.getUint16(ifd, le);
  for (let k = 0; k < count; k++) {
    const e = ifd + 2 + k * 12;
    if (e + 12 > t.length) return 0;
    if (view.getUint16(e, le) !== 0x0112) continue;
    const value = view.getUint16(e + 2, le) === 3 && view.getUint32(e + 4, le) === 1 ? view.getUint16(e + 8, le) : 0;
    return value >= 1 && value <= 8 ? value : 0;
  }
  return 0;
}

// An Exif segment with one tag, the Orientation, and nothing else.
const orientationSegment = (value) => new Uint8Array([
  0xff, 0xe1, 0, 34, 0x45, 0x78, 0x69, 0x66, 0, 0, // APP1, its length, "Exif\0\0"
  0x4d, 0x4d, 0, 42, 0, 0, 0, 8, // big-endian TIFF, IFD0 at 8
  0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, value, 0, 0, // one entry: Orientation, SHORT, one value
  0, 0, 0, 0, // no next IFD
]);

// What to keep of an APPn segment (seg is the whole segment, FF En included): new bytes, or null to drop it.
function cleanApp(marker, seg) {
  const p = seg.subarray(4);
  if (marker === 0xe0) {
    if (p.length < 14 || ascii(p, 0, 5) !== "JFIF\0") return null; // JFXX is a thumbnail
    const out = new Uint8Array(18);
    out.set([0xff, 0xe0, 0, 16]);
    out.set(p.subarray(0, 12), 4); // version and pixel density; the thumbnail's size stays 0 x 0
    return out;
  }
  if (marker === 0xe1) {
    const orientation = exifOrientation(p);
    return orientation > 1 ? orientationSegment(orientation) : null;
  }
  if (marker === 0xe2) return ascii(p, 0, 12) === "ICC_PROFILE\0" ? seg : null;
  if (marker === 0xee) {
    if (p.length < 12 || ascii(p, 0, 5) !== "Adobe") return null;
    const out = new Uint8Array(16);
    out.set([0xff, 0xee, 0, 14]);
    out.set(p.subarray(0, 12), 4);
    return out;
  }
  return null;
}

export function stripJpeg(b) {
  if (b.length < 4 || b[0] !== 0xff || b[1] !== 0xd8) return null;
  const parts = [b.subarray(0, 2)];
  const seen = new Set(); // JFIF, Exif and Adobe: the first one only
  let i = 2;
  let scanned = false;
  let segments = 0;
  while (i < b.length) {
    if (++segments > MAX_JPEG_PARTS) return null;
    if (b[i] !== 0xff) return null;
    while (i < b.length && b[i] === 0xff) i++; // fill bytes
    if (i >= b.length) return null;
    const marker = b[i++];
    if (marker === 0xd9) {
      if (!scanned) return null;
      parts.push(new Uint8Array([0xff, 0xd9]));
      return concat(parts); // anything after the end of the picture is dropped
    }
    // TEM, a restart marker or a second SOI only make sense inside a scan's data (skipped below), never here.
    if (marker === 0x00 || marker === 0x01 || (marker >= 0xd0 && marker <= 0xd8)) return null;
    if (i + 2 > b.length) return null;
    const len = (b[i] << 8) | b[i + 1];
    if (len < 2 || i + len > b.length) return null;
    const seg = b.subarray(i - 2, i + len);
    if (marker >= 0xe0 && marker <= 0xef) {
      const kept = seen.has(marker) ? null : cleanApp(marker, seg);
      if (kept) {
        parts.push(kept);
        if (marker !== 0xe2) seen.add(marker); // a colour profile can take several APP2 segments
      }
    } else if (JPEG_KEEP(marker)) {
      parts.push(seg);
    }
    i += len;
    if (marker === 0xda) {
      // Entropy-coded data runs to the next marker (an FF not followed by 00, a restart marker or another FF).
      scanned = true;
      let j = i;
      while (j < b.length - 1 && !(b[j] === 0xff && b[j + 1] !== 0x00 && !(b[j + 1] >= 0xd0 && b[j + 1] <= 0xd7) && b[j + 1] !== 0xff)) j++;
      if (j >= b.length - 1) return null; // no EOI
      // FF fill bytes before the marker belong to the marker, not the data.
      let k = j;
      while (k > i && b[k - 1] === 0xff) k--;
      parts.push(b.subarray(i, k));
      i = k;
    }
  }
  return null;
}

export function stripPng(b) {
  if (b.length < 8 || !PNG_SIG.every((x, i) => b[i] === x)) return null;
  const parts = [b.subarray(0, 8)];
  let i = 8;
  let chunks = 0;
  while (i + 12 <= b.length) {
    if (++chunks > MAX_PNG_PARTS) return null;
    const len = ((b[i] << 24) >>> 0) + (b[i + 1] << 16) + (b[i + 2] << 8) + b[i + 3];
    const type = ascii(b, i + 4, i + 8);
    const end = i + 12 + len;
    if (!/^[A-Za-z]{4}$/.test(type) || end > b.length) return null;
    if (chunks === 1 && type !== "IHDR") return null;
    if (PNG_KEEP.has(type)) parts.push(b.subarray(i, end));
    i = end;
    if (type === "IEND") return concat(parts);
  }
  return null;
}

const u32le = (b, i) => (b[i] | (b[i + 1] << 8) | (b[i + 2] << 16) | (b[i + 3] << 24)) >>> 0;
const le32 = (n) => [n & 0xff, (n >> 8) & 0xff, (n >> 16) & 0xff, (n >>> 24) & 0xff];

// The kept chunks of b from `from` to `end`, or null when they aren't well formed. count: {n}, shared with the caller.
function webpChunks(b, from, end, count) {
  const chunks = [];
  let i = from;
  while (i + 8 <= end) {
    if (++count.n > MAX_WEBP_PARTS) return null;
    const type = ascii(b, i, i + 4);
    const size = u32le(b, i + 4);
    if (i + 8 + size > end) return null;
    if (type === "ANMF") {
      // An animation frame: 16 bytes about the frame, then the frame's own chunks.
      if (size < 16) return null;
      const inner = webpChunks(b, i + 24, i + 8 + size, count);
      if (!inner) return null;
      const body = concat([b.subarray(i + 8, i + 24), ...inner]);
      chunks.push(concat([b.subarray(i, i + 4), new Uint8Array(le32(body.byteLength)), body]));
    } else if (WEBP_KEEP.has(type)) {
      const chunk = new Uint8Array(8 + size + (size & 1)); // padded to an even length, as RIFF wants
      chunk.set(b.subarray(i, i + 8 + size));
      if (type === "VP8X" && size >= 1) chunk[8] &= ~(0x08 | 0x04); // no EXIF, no XMP
      chunks.push(chunk);
    }
    i += 8 + size + (size & 1);
  }
  return chunks;
}

export function stripWebp(b) {
  if (b.length < 20 || ascii(b, 0, 4) !== "RIFF" || ascii(b, 8, 12) !== "WEBP") return null;
  const riffEnd = 8 + u32le(b, 4);
  if (riffEnd > b.length || riffEnd < 20) return null;
  const chunks = webpChunks(b, 12, riffEnd, { n: 0 });
  if (!chunks || !chunks.length) return null;
  const body = concat(chunks);
  const head = b.slice(0, 12);
  head.set(le32(body.byteLength + 4), 4);
  return concat([head, body]);
}

/** The picture without its hidden data, or null when it isn't a well-formed picture of `type`. */
export function stripImage(bytes, type) {
  if (type === "image/jpeg") return stripJpeg(bytes);
  if (type === "image/png") return stripPng(bytes);
  if (type === "image/webp") return stripWebp(bytes);
  return null;
}
