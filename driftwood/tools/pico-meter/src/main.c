// Pico meter: an RP2040-Zero as a 4-channel 0-3.3 V voltmeter and a continuity tester, read over
// USB serial (115200). Made for checking the Nova Light's J4 debug pads without a multimeter.
//
//   GND   <- the board's ground (always connect this first)
//   GP26  A  GP27  B  GP28  C  GP29  D     voltage inputs, 0 to 3.3 V ONLY (never 5 V or 12 V)
//   GP14 + GP15                            continuity leads: touching both ends of a wire = "CONNECTED"
//                                          (unpowered board only)
//
// Each input is read three ways: with no pull, with the RP2040's ~50k pull-up and with its pull-down.
// If the pulls swing the reading by more than 1 V, the input is touching nothing (or only something
// unpowered and floating): it says FLOATING. A real 3.3 V rail, or a pin with a strong pull such as
// the nRF's SWDIO pull-up / SWDCLK pull-down, stays put.
// LED: blue = continuity leads connected, dim white blink = running.

#include <stdio.h>

#include "hardware/adc.h"
#include "hardware/clocks.h"
#include "hardware/gpio.h"
#include "hardware/pio.h"
#include "pico/stdlib.h"
#include "ws2812.pio.h"

static void led_init(void) {
    uint off = pio_add_program(pio0, &ws2812_program);
    pio_gpio_init(pio0, 16);
    pio_sm_set_consecutive_pindirs(pio0, 0, 16, 1, true);
    pio_sm_config c = ws2812_program_get_default_config(off);
    sm_config_set_sideset_pins(&c, 16);
    sm_config_set_out_shift(&c, false, true, 24);
    sm_config_set_fifo_join(&c, PIO_FIFO_JOIN_TX);
    sm_config_set_clkdiv(&c, (float)clock_get_hz(clk_sys) / (800000.0f * (ws2812_T1 + ws2812_T2 + ws2812_T3)));
    pio_sm_init(pio0, 0, off, &c);
    pio_sm_set_enabled(pio0, 0, true);
}
static void led(uint32_t grb) { pio_sm_put_blocking(pio0, 0, grb << 8u); }

static float read_v(uint ch) {
    adc_select_input(ch);
    sleep_us(200);
    uint32_t sum = 0;
    for (int i = 0; i < 64; i++) sum += adc_read();
    return (float)sum / 64.0f * 3.3f / 4095.0f;
}

static float read_with(uint pin, int pull) {          /* pull: 0 none, 1 up, -1 down */
    gpio_set_pulls(pin, pull > 0, pull < 0);
    sleep_ms(3);
    return read_v(pin - 26);
}

int main(void) {
    stdio_init_all();
    led_init();
    adc_init();
    for (uint p = 26; p <= 29; p++) adc_gpio_init(p);
    gpio_init(14); gpio_set_dir(14, GPIO_OUT); gpio_put(14, 0);
    gpio_init(15); gpio_set_dir(15, GPIO_IN); gpio_pull_up(15);

    static const char *const name[4] = {"A (GP26)", "B (GP27)", "C (GP28)", "D (GP29)"};
    for (uint32_t n = 0;; n++) {
        bool cont = !gpio_get(15);
        printf("\r\n--- reading %lu ---\r\n", (unsigned long)n);
        for (uint p = 26; p <= 29; p++) {
            float v = read_with(p, 0), up = read_with(p, 1), dn = read_with(p, -1);
            gpio_set_pulls(p, false, false);
            const char *what;
            if (up - dn > 1.0f) what = "FLOATING: touching nothing (or a dead/unpowered pin)";
            else if (v > 2.9f) what = "HIGH (about 3.3 V)";
            else if (v < 0.3f) what = "LOW (about 0 V)";
            else what = "in between";
            printf("%s  %.2f V   %s\r\n", name[p - 26], v, what);
        }
        printf("Continuity GP14-GP15: %s\r\n", cont ? "CONNECTED" : "open");
        led(cont ? 0x000030u : (n % 2 ? 0x060606u : 0));
        sleep_ms(1000);
    }
}
