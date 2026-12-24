# Scanner

Hold a barcode or a QR code up to the panel, and Home Assistant gets what it says. For Glassworks on Android 8 and later, on a panel with a camera.

It's also the reference for a **camera** shard: [`ScannerShard`](src/main/kotlin/dev/glassworks/shard/scanner/ScannerShard.kt) takes the panel's shared camera, reads its frames and lets it go.

## What Home Assistant gets

| Entity | |
|---|---|
| **Scan a code** (button) | Opens the scan card on the panel. Put it on a dashboard, or press it from an automation |
| **Last code** (sensor) | What the code said, up to 255 characters |
| **Code scanned** (event) | `product` for a barcode on a package, `qr`, `other`, or `nothing` when the card was closed or a minute went by |

To put a scanned product on the shopping list (`a1b2c3` stands for your panel):

```yaml
triggers:
  - trigger: state
    entity_id: event.panel_a1b2c3_code_scanned
conditions:
  - condition: template
    value_template: "{{ trigger.to_state.attributes.event_type == 'product' }}"
actions:
  - action: todo.add_item
    target:
      entity_id: todo.shopping_list
    data:
      item: "{{ states('sensor.panel_a1b2c3_last_code') }}"
```

It reads EAN, UPC, QR, Data Matrix, Code 128 and Code 39. It doesn't look products up: Home Assistant can.

## Privacy

The camera is on only while the scan card shows, and the panel's camera indicator shows with it. No picture is kept or sent. What a code says becomes a Home Assistant state, so don't scan one that holds a password.
