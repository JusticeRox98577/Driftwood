# The car from above

`android/app/src/main/res/drawable-nodpi/car_top.webp`, `car_front.webp`, `car_rear.webp`, the `_paint.webp` beside each
and `car_roof.webp` are the Ocean from straight above, made here: closed, with both front doors and the trunk open, and with both rear doors
open; and what is seen under the sunroof's panel. `ui/CarTop.kt` puts together what is open and slides that panel back,
`ui/CarPaint.kt` gives the body its paint (red in a `_paint` picture: how much of the paint's colour a pixel has; green: 1
where the open part changed it). For a car without
the solar roof `ui/CarTop.kt` itself draws one dark pane over it; the pictures stay the same.

**These seven pictures are not under this repository's MIT licence.** They are rendered from
[Fisker Ocean 3D](https://github.com/cariacou/fisker-ocean-3d) by CoastPlay, who licenses these seven pictures under
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/): any use, with this credit. The 3D model itself stays under
[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/), and so do new pictures made from it. The model is adapted from the [fisker-ocean-3d-model](https://github.com/jdebardi/fisker-ocean-3d-model) project by
jdebardi and contributors, based on ["Fisker Ocean (low-poly)"](https://skfb.ly/oR7xy) by LagzDesign, both
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changed by us: rendered to
pictures, the roof made solid. Nothing in them is taken from the car's own launcher. The Fisker names and badges on the car are
their owners' marks; no licence here covers them.

`ui/StockCar.kt` draws the car 110 x 246 pixels big on the car's screen, `ui/StockSensors.kt` the arcs round it.
