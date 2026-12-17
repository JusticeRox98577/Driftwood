# VHAL values confirmed on the owner's car

Values read through the owner's VHAL bridge (127.0.0.1:8899). Only what was seen on the car goes here.

## Bridge command format (bridge started 2026-12-16 03:13)

| Command | Meaning | Seen |
|---|---|---|
| `GETI <id>` / `GETF <id>` | read a global property, no area | `GETI 557842752` -> `OK 1` |
| `SETI <id> <value>` | write a global property, no area | `SETI 557844372 0` -> `OK` |
| `GETG <type> <id>` / `SETG <type> <id> <value>` | typed form; the type letter is required | `GETG 557844999` -> index error (no type) |
| `LIST` | prints every property config to logcat, tag `VHALBRIDGE` | `OK listed 1950 to logcat` |

- `InvocationTargetException` wraps the car's own refusal. Command properties (for example `ICC_LEFRNTWINCTRL`) throw it on read: they are write-only.
- Bytes properties need `GETBY <id>` (not used by Driftwood yet).

## Climate

**Recipe (confirmed 2026-12-16, front defrost):** Fisker's climate buttons are sent as `ICC_ECCSYSSWTCMD = 1`
("climate request") immediately followed by the button property, once; pressing again sends the same pair (toggle).
Correction: the failed shell tests used `SETI <id> 0 <value>` (four words); the bridge reads the third word as the
value, so they all wrote 0. The right form is `SETI <id> <value>` (what Driftwood sends). With it, the shell works too:
front defrost toggles on and off immediately (owner, 2026-12-16). Earlier "nothing happened" results from the shell
(fan, bass, chime, ambient light, charge limit, mirrors, trunk, California mode, windows) need re-testing.

| Button | Sequence | Result |
|---|---|---|
| Front defrost (max) | `ICC_ECCSYSSWTCMD` (557843898) = 1, `ICC_MAXFRNTDEFRSTSET` (557843872) = 1 | toggles defrost (from Driftwood's Set) |
| A/C | marker, `ICC_ACSWTREQ` (557843868) = 1 | works (owner, shell, 3-word form) |
| Recirculation | marker, `ICC_ECCINTEXTCIRCREQ` (557843870) = 1 | works |
| Rear defrost | marker, `ICC_REDEFRSTOPENREQ` (557843809) = 1 | works |
| Steering wheel heat | marker, `ICC_SWH_REQ` (557843842) = 1 | works |
| Driver seat heat | marker, `ICC_DRVRSEATHEATGREQ` (557843836) = level | works |
| AUTO | marker, `ICC_ECCAUTOREQ` (557843866) = 1 | works |
| Fan speed | marker, `ICC_AIRVOLSET` (557843869) = level | works |
| Ambient light brightness | `ICC_SETATMLAMPBRI` (557843819) | untested: ambient light was off |
| Mute | `ICC_MUTECTRL` (557843778) = 1 mute, 0 unmute (no marker needed) | works |

Fisker also re-sends `DRVRTSET` / `REARTSETSYNC` / `AIRVOLSET` / `REARAIRVOLSETSYNC` around climate changes, which is
why a lone temperature or volume write is overwritten within a fraction of a second.

| Property | Values |
|---|---|
| `FISKER_BUS1_ICC_AIRVOLSET` (557843869) | Fan speed. Set works from Driftwood (owner confirmed: 5 = faster, 2 = Fisker's normal). Fisker's own app writes it the same way. |

## Tested, no effect yet

| Property | What was tried | Result |
|---|---|---|
| `FISKER_BUS1_ICC_MIRRCMD` (557843812) | 1 then 0 | accepted, mirrors don't move |
| `FISKER_BUS1_ICC_TRUNKLOCKCTRL` (557843805) | 1 then 0 | accepted, nothing happens |
| `FISKER_BUS1_ICC_REQCALIFMODHMIBTN` (557843827) | 1 then 0 (shell) | accepted; `TBOX_CALIFORNIA_MODE` (557846539) stays 0 |
| `FISKER_BUS1_ICC_*WINCTRL` (all four) | 0, 1, 2, 99 | accepted, windows never move; WATCH shows no window or ICC events |

Pattern: climate requests act (fan speed sticks; volume/temperature act then Fisker's app restores its value); body-module
requests (windows, mirrors, trunk, California mode) are accepted by the VHAL but ignored by the car.
| `FISKER_BUS1_ICC_MAIVOLSET`, `ICC_DRVRTSET` | volume / temperature | applies for ~0.25 s, then Fisker's app sends its own value back |

## Windows

- Setting `ICC_LEFRNTWINCTRL` to 0, 1, 2 or 99 is accepted (`OK`) but nothing moves, and Fisker's own window button logs
  no property write. Next step: the bridge's WATCH command, to see what Fisker sends.


| Property | Values |
|---|---|
| `FISKER_BUS1_BCM_LEFRNTWINSTS` (0x214001fd) | 0 = closed |
| `FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO` (0x21600360, float) | 0 = fully up ... 96.5 = fully down |

The other door windows (RIFRNT, LERE, RIRE) probably use the same scale; not yet checked.

Rear "dog" windows (the small rear quarter glass, California mode), confirmed by the owner:

| Property | Values |
|---|---|
| `FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO` (0x21600364, float) | 0 = fully down ... 127.5 = fully up (closed): reversed |
| `FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO` (0x21600365, float) | same scale |

`FISKER_BUS2_BCM_AP_RW_WINPOSNINFO` (0x21600366) is then probably the rear (tailgate) glass; not yet checked.
