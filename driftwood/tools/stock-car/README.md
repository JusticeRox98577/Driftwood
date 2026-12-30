# The car from above

`android/app/src/main/res/drawable-nodpi/car_top.webp`, `car_front.webp`, `car_rear.webp` and the `_paint.webp` beside each
are the Ocean from straight above, made here: closed, with both front doors and the trunk open, and with both rear doors
open. `ui/CarTop.kt` puts together what is open, `ui/CarPaint.kt` gives the body its paint. For a car without
the solar roof `ui/CarTop.kt` itself draws one dark pane over it; the pictures stay the same.

**These six pictures are not under this repository's MIT licence.** They are rendered from
[Fisker Ocean 3D](https://github.com/cariacou/fisker-ocean-3d) by CoastPlay, who licenses these six pictures under
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/): any use, with this credit. The 3D model itself stays under
[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/), and so do new pictures made from it. The model is adapted from the [fisker-ocean-3d-model](https://github.com/jdebardi/fisker-ocean-3d-model) project by
jdebardi and contributors, based on ["Fisker Ocean (low-poly)"](https://skfb.ly/oR7xy) by LagzDesign, both
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changed by us: rendered to pictures, without its badges and
names; the solar roof's lines and the front lamps are drawn here. Nothing in them is taken from the car's own launcher.

To make them again (Node with Playwright, Python 3 with Pillow, and `fisker-ocean.glb` from the model's page):

    mkdir /tmp/stock-car
    node car.js fisker-ocean.glb /tmp/stock-car
    python3 comp.py /tmp/stock-car
    cp /tmp/stock-car/car_*.webp ../../android/app/src/main/res/drawable-nodpi/

`ui/StockCar.kt` draws the car 110 x 246 pixels big on the car's screen, `ui/StockSensors.kt` the arcs round it.
