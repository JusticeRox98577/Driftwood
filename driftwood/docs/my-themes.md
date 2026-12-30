# Your own themes

Settings, Theme has the ready-made themes, which stay as they are, and under them **Make your own theme**: only your own themes,
up to 12, and the page of the one that is on. **New theme** starts from the ready-made theme that is on (or that yours started
from), **Duplicate this theme** copies yours. Every change is saved as you make it. Each driver has their own choice.

The page first asks which screen you want to change:

* **Main display**: colors by day and at night, background artwork or a picture of your own, cards, corners, buttons and the dock,
  fonts and text size.
* **Climate bar**: its design (Standard, Eclipse, Ridge, Index, Journey, Slate, Nocturne or Beam), fill, color, highlight, icons, font, text color and size, corners and a rim of light. OV Oops keeps the car's own climate bar.

Any color can be picked. Text is adjusted until it reads at 4.5:1 or better on whatever is behind it (`MyLookTest`), and the
theme's page is closed while the car is driving. Fonts belong to a theme: Settings, Theme, Font is there in OV Oops only.

| What | Where |
| --- | --- |
| What a theme is, and its colors worked out | `android/app/src/main/java/org/oceanlive/nova/ui/MyLook.kt` |
| Where themes and the picture are kept | `.../ui/MyLooks.kt` |
| The page | `.../ui/MyLookEditor.kt` |
| The climate bar's designs | `.../icc/StripDesigns.kt` |
| The climate bar's colors | `.../icc/ClimateColours.kt` |

To add another font, background or option to choose from, add it to `MyFont`, `MyArt` or `MyLook` in `MyLook.kt`.
