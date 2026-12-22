# Stream test (Nova Box)

Measures whether the ICC can show a box's screen fast enough: a computer sends H.264 video, the ICC
decodes it with its own hardware decoder, and every tap is timed from the finger to the changed picture.
Over Wi-Fi here; a Nova Box would use USB, which is faster.

1. On the Mac (stop the ADB relay first if it is using port 80):

       brew install ffmpeg
       sudo python3 stream_server.py          # test picture, taps timed
       sudo python3 stream_server.py --screen --allow 192.0.2.20 # the Mac's screen, for the feel

   `--screen` needs `--allow` with the car's address, so nobody else on the network can watch your screen. The test
   picture prints the car's address when it connects.

2. In Nova on the car: Settings, ADB on this car, Stream test: the Mac's address and port 80
   (for example 192.0.2.10:80), Start stream test.
3. Tap the picture 10-20 times (a white square answers each tap), then Stop and upload.

The overlay shows the decoder (an `OMX.google` / `c2.android` name means software decoding, which would be
too slow), frames shown per second, decode time, and tap -> picture times. The screen's own refresh adds
up to ~16 ms on top.
