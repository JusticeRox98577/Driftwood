# Your own themes

Settings, Theme has every theme in one place: one list with the ready-made ones, which stay as they are, and your own (up to 12).
**Make your own theme**, at the end of the list, starts from the ready-made theme that is on (or that yours started from), **Duplicate this theme** copies yours.
Every change is saved as you make it. Each driver has their own choice.

The theme that is on has one page:

| Setting | What it does |
| --- | --- |
| Theme name | |
| Accent color, Background color | Any color, or **Theme** for its own. What is filled has the very accent you picked; only words in it are moved until they read |
| Background picture | A photo of your own, dimmed as far as the words on it need |
| Cards, Round corners | Frosted, solid or outlined; square to round |
| Font | One for headings and text, or the one of the theme it started from |
| Bar design | The climate bar: Standard, Eclipse, Slate, Nocturne or Beam. What is on has the accent color. Only on the car's own screen |

Text is adjusted until it reads at 4.5:1 or better on whatever is behind it (`MyLookTest`), and the page is closed while the car is
driving. A theme saved with more than this (colors at night, artwork, the Ridge, Index and Journey designs and so on) keeps it.

**OV Oops** keeps its layout and takes your accent and background color (`MyColors.kt`); its climate bar follows.

| What | Where |
| --- | --- |
| What a theme is, and its colors worked out | `android/app/src/main/java/org/oceanlive/nova/ui/MyLook.kt` |
| Where themes and the picture are kept | `.../ui/MyLooks.kt` |
| The page | `.../ui/MyLookEditor.kt` |
| Your colors in OV Oops | `.../ui/MyColors.kt` |
| The climate bar's designs | `.../icc/StripDesigns.kt` |
| The climate bar's colors | `.../icc/ClimateColours.kt` |
