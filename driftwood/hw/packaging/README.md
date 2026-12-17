# SuperNova shipping box

Custom printed tuck-lid mailer (roll-end tuck front), **inside 13 x 8 x 2 in**, 32 ECT E-flute.

Why this size: the SuperNova is about 236 x 170 x 39 mm (9.3 x 6.7 x 1.5 in) over the ears and heatsink,
and the ICC connector board is about 68 x 61 x 22 mm. A single-layer insert holds the unit in a
9.4 x 6.8 in pocket, with a side pocket about 3 in wide for the connector board, leads, cables and fuses.
None of the box maker's preset sizes fit (the widest is 6 in), so order "Custom Shipping Box".

## Files

`print/` has vector PDFs with 0.125 in bleed. Keep text inside 0.25 in of the trim.

| File | Panel | Size (trim) |
| --- | --- | --- |
| face-1-lid-top | Lid, outside | 13 x 8 |
| face-2-front | Front wall | 13 x 2 |
| face-3-left-side / face-4-right-side | Sides | 8 x 2 |
| face-5-back | Back wall | 13 x 2 |
| face-6-bottom | Bottom. The empty middle is for the shipping label | 13 x 8 |
| face-7-inside-lid | Inside of the lid (needs inside printing) | 13 x 8 |
| card-front / card-back | Quick-start card, 5 x 7 | 5 x 7 |
| flat-preview | Where each face goes on the flat, and which way up. **Not a die line** | |

Use the box maker's own die-line template. Place each face file on its panel. `flat-preview` shows
the orientation.

The colours are RGB (site navy #0B2545). Ask for a printed proof, because navy comes out darker on corrugated board.
Regenerate the files with `python3 make_box.py`. It needs `rsvg-convert`, Inter, and Space Grotesk instanced as "SG Bold" and "SG Medium".

The box doesn't claim the 3-year cover, because $599 reservations without the add-on ship in the same box.
Tick the cover on the card for each order instead.

## Simple version (what we're using for now)

A plain white or kraft 13 x 8 x 2 in mailer, with `print/sticker-3in.pdf` (a 3 x 3 in square logo sticker) on the lid
and the quick-start card inside. Any sticker printer takes the PDF as is.
