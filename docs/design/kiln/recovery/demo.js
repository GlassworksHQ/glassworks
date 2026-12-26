// Kiln renders step labels in React. The prototypes use plain HTML.
function mountRecovery(svg, labels, frame) {
  labels.replaceChildren(...frame.steps.map((step, i) => {
    const chip = document.createElement('span');
    chip.textContent = `${i + 1} · ${frame.labels?.[step] || KilnRecovery.LABELS[step] || step}`;
    return chip;
  }));
  return KilnRecovery.mount(svg, frame);
}
