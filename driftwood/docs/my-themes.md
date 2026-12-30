# Your own themes

Settings, Theme, **Make your own theme** copies the look that is on and opens its page below the picker: colors by day and at
night, background artwork or a picture of your own, cards, corners, dock, light line, fonts and text size, and the climate bar
on the small screen under the big one (its fill, color, highlight, words, corners and a rim of light). Every change is saved as
you make it. Up to 12 themes are kept in the car; each driver has their own choice. OV Oops keeps the car's own climate bar.

Any color can be picked. Text is adjusted until it reads at 4.5:1 or better on whatever is behind it (`MyLookTest`), and the
theme's page is closed while the car is driving. While Settings, Theme, Font is anything but "Theme", that font is used in place
of the theme's own.

| What | Where |
| --- | --- |
| What a theme is, and its colors worked out | `android/app/src/main/java/org/oceanlive/nova/ui/MyLook.kt` |
| Where themes and the picture are kept | `.../ui/MyLooks.kt` |
| The page | `.../ui/MyLookEditor.kt` |
| The climate bar's colors | `.../icc/ClimateColours.kt` |

To add another font, background or option to choose from, add it to `MyFont`, `MyArt` or `MyLook` in `MyLook.kt`.
