import { createRoot } from 'react-dom/client';
import { useState } from 'react';
import { DeviceModel } from '@glassworks/frame-card';

// A research-only frame may only know the display resolution. Give it a
// proportional illustration without recording guessed measurements as specs.
function illustration({ display, body }) {
  const ratio = display ? Math.max(0.35, Math.min(3, display.width / display.height)) : 1.6;
  return {
    body: body
      ? { shape: 'rect', width: body.width, height: body.height, depth: body.depth, radius: body.radius }
      : { shape: 'rect', width: ratio * 120 + 14, height: 134, depth: 10, radius: 7 },
    bezel: body?.bezel ?? 7,
    screen: { radius: 2 },
    sides: { dark: '#202832', light: '#657687' },
    finish: 'glass',
    mount: 'wall',
  };
}

function Model({ frame, slot, screen }) {
  const [failed, setFailed] = useState(false);
  return (
    <div onError={() => setFailed(true)}>
      <DeviceModel
        id={slot + '-' + frame.id}
        model={frame.model ?? illustration(frame)}
        label={frame.name + (frame.model ? '' : ' · illustrative model')}
        aspect={slot === 'detail' ? 1.45 : 1.2}
        priority={slot === 'detail'}
        screen={failed ? undefined : screen}
      />
    </div>
  );
}

class FrameModel extends HTMLElement {
  connectedCallback() {
    this.root = createRoot(this);
    this.root.render(<Model {...this.design} />);
  }
  disconnectedCallback() {
    this.root.unmount();
  }
}
customElements.define('gather-model', FrameModel);
