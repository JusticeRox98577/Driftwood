# Inside SuperNova (public preview page)

`inside-supernova.html` is an interactive 3D look at the Nova Core and the video card, with the real
part models from the KiCad boards. It holds back the home screen, the case and the install on purpose.

The page loads six files that are not in the repo (they are built from the boards, about 11 MB):
`core.glb.txt`, `card.glb.txt` (the boards as binary glTF, base64) and `core-top.jpg`, `core-bot.jpg`,
`card-top.jpg`, `card-bot.jpg` (copper, pads and printing for each board side).

To build them again (needs kicad-cli 10, Python with Pillow and numpy, Node with Playwright), in an
empty work folder:

1. `python3 patch.py`: copies both boards and swaps the few parts whose model is not in the KiCad
   library for the closest library model.
2. `kicad-cli pcb export glb --subst-models -o nova-core.glb nova-core.kicad_pcb` (same for
   `video-card`), then `base64 -w0 nova-core.glb > core.glb.txt` and `card.glb.txt`.
3. For each board and each of `F.Cu F.Mask F.SilkS B.Cu B.Mask B.SilkS Edge.Cuts`:
   `kicad-cli pcb export svg --layers <layer> --black-and-white --exclude-drawing-sheet --page-size-mode 2 -o <board>-<layer>.svg <board>.kicad_pcb`
4. `node rast.js` (SVG to PNG), `python3 tex.py` (PNG to the four JPEGs; rename to the names above).

Parts with no library model at all are drawn in the page from their datasheet sizes: the compute
module, the LTE card, the nRF9151, the SMARC, M.2, DF40, HSD and power connectors, SIM holders, fuse
and standoffs. If parts move on the boards, update the `P` table in the page (`info.py` prints the
positions).

The page is live at https://oceanlive.org/inside. Its files (`inside.html`, `inside.css`,
`js/inside.js` in `site/public/`) were first made from `inside-supernova.html` with `port.py`, and are
now edited there directly: running `port.py` again would undo those changes (drawing only when
something moves, the smaller models, the pictures for browsers without WebGL).

When the boards change, from `site/`: `node tools/build-boards.mjs <nova-core.glb> <video-card.glb>`
with KiCad's two exports of step 2. It joins and compresses them (7 MB to 1 MB, thousands of draw calls
to under a hundred) into `public/models/`; never copy KiCad's files there as they are. Copy the four
JPEGs to `public/img/inside/`. For stills, open `/inside?still`, wait for `window.__ready`, then use
`window.__show()` and `window.__view()`.
