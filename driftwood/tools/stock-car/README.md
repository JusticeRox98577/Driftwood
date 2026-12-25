# The car at the top of the Stock look

`android/app/src/main/res/drawable-nodpi/car_top.webp` is the Ocean from straight above, made here. It is rendered from
the website's model (`site/public/models/ocean.glb`), "Fisker Ocean (low-poly)" by LagzDesign
(https://sketchfab.com/LagzDesign, https://skfb.ly/oR7xy), licensed under
[CC BY 4.0](http://creativecommons.org/licenses/by/4.0/), and changed by us: dark finish, the solar roof's lines, the
light bar and the rear lamps. Nothing in it is taken from the car's own launcher.

To make it again (Node with Playwright, Python 3 with Pillow):

    mkdir /tmp/stock-car
    node car.js /tmp/stock-car
    python3 comp.py /tmp/stock-car
    cp /tmp/stock-car/car_top.webp ../../android/app/src/main/res/drawable-nodpi/

`ui/StockCar.kt` draws it 110 x 246 pixels big on the car's screen, `ui/StockSensors.kt` the arcs round it.
