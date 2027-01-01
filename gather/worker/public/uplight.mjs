export function part(tag, text, cls) {
  const item = document.createElement(tag);
  if (text) item.textContent = text;
  if (cls) item.className = cls;
  return item;
}

export function themeControl(button) {
  const root = document.documentElement;
  let light;
  function paint() {
    root.dataset.theme = light ? 'light' : 'dark';
    button.textContent = light ? 'Dark' : 'Light';
    button.setAttribute('aria-label', 'Switch to ' + button.textContent.toLowerCase() + ' theme');
  }
  let saved;
  try {
    saved = localStorage.getItem('gather.theme');
  } catch {}
  light = saved === 'light';
  paint();
  button.onclick = () => {
    light = !light;
    paint();
    try {
      localStorage.setItem('gather.theme', root.dataset.theme);
    } catch {}
  };
  // A room is always dark. This brings the chosen theme back.
  return paint;
}

// A scaled stack of three planes. All text is from the current check or frame.
// Angles and distances are presentation only, never measurements in a report.
const poses = new Map([
  ['front', ['Front', -5, -24, 0]],
  ['edge', ['Edge', -14, -61, 0]],
  ['back', ['Back', -6, 156, 0]],
  ['layers', ['What we know', 56, 0, -40]],
]);
export function stage(host, frame, screen) {
  const root = part('div', '', 'device-view');
  const box = part('div', '', 'stage');
  const lamp = part('div', '', 'lamp');
  const space = part('div', '', 'space');
  const body = part('div', '', 'dev');
  const buttons = part('div', '', 'seg');
  const caption = part('p', '', 'cap');
  buttons.role = 'group';
  buttons.setAttribute('aria-label', 'View device');
  space.setAttribute('aria-hidden', 'true');
  space.append(body);
  const under = part('div', '', 'under');
  under.append(buttons, caption);
  box.append(part('div', '', 'hair'), lamp, space, under);
  root.append(box);
  host.replaceChildren(root);

  const model = frame.model;
  const shape = model?.body ?? frame.body ?? frame.display;
  const ratio = shape ? Math.max(0.32, Math.min(3, shape.width / shape.height)) : 1.55;
  const sized = model?.body ?? frame.body;
  const bezel = model?.bezel ?? frame.body?.bezel;
  const percent = (mm, total, otherwise) => (Number.isFinite(mm) && total ? (mm * 100) / total + '%' : otherwise);
  body.style.aspectRatio = String(ratio);
  body.style.setProperty('--size', String(ratio));
  body.style.setProperty(
    '--r',
    percent(sized?.radius, sized?.width, '4%') + ' / ' + percent(sized?.radius, sized?.height, '6%'),
  );
  body.style.setProperty('--side', model?.dark?.sides?.dark ?? '#191d23');
  body.style.setProperty('--sidehi', model?.dark?.sides?.light ?? '#495360');
  body.style.setProperty('--facec', model?.dark?.face ?? model?.face ?? 'linear-gradient(160deg,#17191e,#0b0c10 55%)');
  const depth = sized ? Math.max(6, Math.min(28, (300 * sized.depth) / sized.width)) : 13;
  body.style.setProperty('--zb', -depth / 2 - 0.6 + 'px');
  if (model?.finish === 'mirror') body.classList.add('mir');
  const layers = ['back', 'mid', 'front'].map((name) => {
    const group = part('div', '', 'grp3 ' + name);
    const label = part('div', '', 'lbl');
    box.append(label);
    body.append(group);
    return { group, label };
  });
  const [back, , front] = layers;
  for (let n = 0; n <= 20; n++) {
    const slice = part('div', '', n === 0 || n === 20 ? 'sl rim' : 'sl');
    slice.style.transform = 'translateZ(' + (n / 20 - 0.5) * depth + 'px)';
    (n < 16 ? back : front).group.append(slice);
  }
  const rear = part('div', '', 'face rear');
  const label = part('div', frame.name, 'label3d');
  label.append(part('i'));
  rear.append(label);
  back.group.append(rear);
  const face = part('div', '', 'face');
  face.style.transform = 'translateZ(' + (depth / 2 + 0.6) + 'px)';
  const display = part('div', '', 'scr');
  const panel = model?.screen;
  display.style.inset = percent(bezel, sized?.height, '6%') + ' ' + percent(bezel, sized?.width, '4%');
  if (panel?.width && panel.height) {
    display.style.width = percent(panel.width, sized.width);
    display.style.height = percent(panel.height, sized.height);
    display.style.left = percent(panel.left ?? (sized.width - panel.width) / 2, sized.width);
    display.style.top = percent(panel.top ?? (sized.height - panel.height) / 2, sized.height);
  }
  const img = part('img');
  img.alt = '';
  img.onerror = () => img.remove();
  img.src = screen || '/energy.svg';
  display.append(img);
  face.append(display, part('div', '', 'sheen'));
  for (const key of model?.parts ?? []) {
    if (key.kind !== 'button') continue;
    const rocker = part('div', '', 'rocker');
    Object.assign(rocker.style, {
      left: percent(key.x, sized.width),
      top: percent(key.y, sized.height),
      width: percent(key.width, sized.width),
      height: percent(key.height, sized.height),
    });
    face.append(rocker);
  }
  front.group.append(face);
  for (const layer of layers) {
    const plate = part('div', '', 'plate');
    if (layer !== layers[1]) plate.style.transform = 'translateZ(' + (depth / 2 + 1) + 'px)';
    layer.group.append(plate);
  }
  let rx, ry, drag;
  function turn(x, y, z = 0) {
    rx = x;
    ry = y;
    for (const [key, value] of [
      ['--rx', x],
      ['--ry', y],
      ['--rz', z],
    ])
      body.style.setProperty(key, value + 'deg');
    body.style.setProperty('--sh', Math.max(0, Math.min(100, 50 + y)) + '%');
  }
  function pose(id) {
    drag = null;
    body.classList.remove('drag');
    const exploded = id === 'layers';
    const [, x, y, z] = poses.get(id);
    box.classList.toggle('x', exploded);
    body.classList.toggle('x', exploded);
    body.classList.toggle('edgeglow', id === 'edge');
    turn(x, y, exploded && ratio < 0.9 ? -52 : z);
    for (const b of buttons.children) b.setAttribute('aria-pressed', String(b.dataset.pose === id));
    caption.textContent = exploded
      ? 'Lit layers have evidence. Outlines are still open.'
      : id === 'back'
        ? 'Illustration only. Leave out serial numbers.'
        : id === 'edge'
          ? 'Illustration only. Port positions vary.'
          : 'Drag to turn the illustration.';
  }
  for (const [id, [name]] of poses) {
    const button = part('button', name);
    button.type = 'button';
    button.dataset.pose = id;
    button.onclick = () => pose(id);
    buttons.append(button);
  }
  space.onpointerdown = (e) => {
    if (box.classList.contains('x') || !e.isPrimary) return;
    space.setPointerCapture(e.pointerId);
    drag = { x: e.clientX, y: e.clientY, rx, ry };
    body.classList.add('drag');
  };
  space.onpointermove = (e) => {
    if (!drag) return;
    turn(Math.max(-55, Math.min(55, drag.rx - (e.clientY - drag.y) * 0.35)), drag.ry + (e.clientX - drag.x) * 0.55);
    for (const b of buttons.children) b.setAttribute('aria-pressed', 'false');
  };
  space.onlostpointercapture = () => {
    drag = null;
    body.classList.remove('drag');
  };
  pose('front');
  return (facts, position, progress = facts.filter(([known]) => known).length / facts.length) => {
    lamp.style.setProperty('--h', String(0.12 + 0.88 * progress));
    facts.forEach(([known, title, text], i) => {
      const { group, label } = layers[i];
      group.classList.toggle('lit', known);
      group.classList.toggle('open', !known);
      label.replaceChildren(part('b', title), part('span', text));
    });
    if (position) pose(position);
  };
}
